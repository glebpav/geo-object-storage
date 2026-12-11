#!/usr/bin/env python3
"""Kill only experiment workers after the catalog commits and before Kafka can receive ACK."""

import argparse
import copy
import hashlib
import json
from pathlib import Path
import runpy
import subprocess
import tempfile
import time
import urllib.request
import uuid

BASE = Path(__file__).resolve().parent
bench = runpy.run_path(str(BASE.parents[1] / "docs/experiments/measure-stack.py"))
PROJECT = bench["PROJECT"]
sql = bench["sql"]
wait = bench["wait"]


def cmd(*args):
    return subprocess.check_output(args, text=True).strip()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--report", type=Path, required=True)
    args = parser.parse_args()
    probe = bench["helpers"]["Probe"](bench["IDENTITY"])
    headers = {"Authorization": "Bearer " + probe.login()}

    def api(path, method="GET", body=None, codes=(200,)):
        raw = probe.request(
            bench["CENTER"] + path,
            method=method,
            payload=body,
            headers=headers,
            expect=codes,
        )[2]
        return json.loads(raw) if raw else None

    bucket = str(
        uuid.UUID(
            api(
                "/v1/buckets",
                "POST",
                {"name": "worker-" + uuid.uuid4().hex, "requestId": str(uuid.uuid4())},
            )["id"]
        )
    )
    path = "/v1/buckets/" + bucket
    wait(
        "new bucket rights",
        lambda: probe.request(
            bench["REGION"] + path + "/access?action=WRITE",
            headers=headers,
            expect=(204, 403, 503),
        )[0]
        == 204,
    )
    write = urllib.request.Request(
        bench["REGION"] + path + "/object?key=worker",
        data=b"geo-object-storage\n" * 16384,
        method="PUT",
        headers={
            **headers,
            "Content-Type": "application/octet-stream",
            "X-Operation-Id": str(uuid.uuid4()),
        },
    )
    with probe.client.open(write, timeout=20) as response:
        revision = str(uuid.UUID(json.load(response)["revisionId"]))
    wait(
        "first job",
        lambda: sql(
            f"SELECT count(*) FROM evaluation_job WHERE revision_id='{revision}' AND state='ACCEPTED'"
        )
        == "1",
    )
    original = cmd("docker", "inspect", PROJECT + "-policy-1")
    source = json.loads(original)[0]
    assert (
        source["State"]["Running"]
        and source["Config"]["Labels"]["com.docker.compose.project"] == PROJECT
    )
    original_id = source["Id"]
    image = source["Config"]["Image"]
    environment = dict(value.split("=", 1) for value in source["Config"]["Env"])
    assert environment["CONTROL_URL"].startswith(("http://control", "https://control"))
    prefix = "geo-policy-fault-" + uuid.uuid4().hex[:10]
    gate, first, second = (prefix + suffix for suffix in ("-gate", "-one", "-two"))
    config = api("/v1/policy/model")
    restored_version = None
    replaced = False
    created = []
    with tempfile.TemporaryDirectory(prefix="policy-reply-gate-") as temp:
        root = Path(temp)
        signals = root / "signals"
        signals.mkdir()
        # Only a public Java class and marker files are visible to the proxy.
        classes = root / "classes"
        classes.mkdir()
        cmd(
            "javac",
            "--release",
            "25",
            "-d",
            str(classes),
            str(BASE / "probes/PolicyReplyGate.java"),
        )
        cfg = root / "worker.env"
        cfg.touch(mode=0o600)
        cfg.write_text("".join(k + "=" + v + "\n" for k, v in environment.items()))

        def launch(worker, port):
            value = cmd(
                "docker",
                "run",
                "-d",
                "--name",
                worker,
                "--network",
                "container:" + gate,
                "--volumes-from",
                original_id + ":ro",
                "--env-file",
                str(cfg),
                "-e",
                "CONTROL_URL=http://127.0.0.1:" + str(port),
                "--entrypoint",
                "java",
                image,
                "-jar",
                "/app/service.jar",
            )
            created.append(worker)
            return value

        def steps(job):
            return sql(
                f"SELECT id FROM policy_step WHERE plan_id=(SELECT id FROM policy_plan WHERE job_id='{job}') ORDER BY id"
            ).splitlines()

        try:
            cmd("docker", "stop", "--timeout", "8", original_id)
            replaced = True
            java_options = environment.get("JAVA_TOOL_OPTIONS", "")
            cmd(
                "docker",
                "run",
                "-d",
                "--name",
                gate,
                "--network",
                PROJECT + "_default",
                "--volumes-from",
                original_id + ":ro",
                "-v",
                str(classes) + ":/probe/classes:ro",
                "-v",
                str(signals) + ":/probe/signals",
                "-e",
                "JAVA_TOOL_OPTIONS=" + java_options,
                "--entrypoint",
                "java",
                image,
                "-cp",
                "/probe/classes",
                "com.diploma.storage.probes.PolicyReplyGate",
                environment["CONTROL_URL"],
            )
            created.append(gate)
            model = copy.deepcopy(config["settings"])
            parameters = model["parameters"]
            for field in (
                "latencyWeight",
                "networkWeight",
                "syncWeight",
                "cpuWeight",
                "migrationWeight",
                "availabilityWeight",
                "budgetWeight",
            ):
                parameters[field] = 0
            parameters.update(
                storageWeight=25,
                compressionChangeThreshold=0,
                addReplicaThreshold=0,
                deleteReplicaThreshold=0,
            )
            restored_version = api(
                "/v1/policy/model",
                "PUT",
                dict(expectedVersion=config["version"], settings=model),
            )["version"]
            cls = api(
                "/v1/admin/storage-classes",
                "POST",
                dict(
                    name="worker-" + uuid.uuid4().hex,
                    minReplicas=1,
                    maxReplicas=1,
                    allowedRegions=["A"],
                    demandProfile={"A": 10},
                ),
                (200, 201),
            )
            api(
                path + "/storage-class?key=worker",
                "PUT",
                dict(classId=cls["id"], expectedRevision=revision),
                (204,),
            )
            manual = uuid.uuid4()
            # Same Java nameUUIDFromBytes computation used to register each revision of this manual request.
            job = str(
                uuid.UUID(
                    bytes=hashlib.md5(f"{manual}/{revision}".encode()).digest(),
                    version=3,
                )
            )
            (signals / "job-id").write_text(job)
            api(
                "/v1/evaluation-requests",
                "POST",
                dict(requestId=str(manual), revisionId=revision),
            )
            one = launch(first, 18080)
            wait(
                "first worker's successful result is held",
                lambda: (signals / "result-committed").exists(),
                140,
            )
            assert (
                sql(f"SELECT state FROM evaluation_job WHERE job_id='{job}'")
                == "ACCEPTED"
            )
            before = steps(job)
            assert before, "The accepted plan must perform actual placement work"
            assert (
                sql(
                    f"SELECT count(*) FROM outbox WHERE destination='model.jobs' AND partition_key='{job}'"
                )
                == "1"
            )
            fault_at = time.monotonic()
            cmd("docker", "kill", "--signal", "KILL", one)
            assert (
                cmd("docker", "inspect", "--format", "{{.State.ExitCode}}", one)
                == "137"
            )
            (signals / "release").touch()
            two = launch(second, 18081)
            wait(
                "redelivery of the same job to the second worker",
                lambda: "SECOND GET /internal/v1/evaluations/" + job + "/input 204"
                in (signals / "observations").read_text(),
                130,
            )
            delay = round(time.monotonic() - fault_at, 3)
            wait(
                "all plan steps DONE",
                lambda: sql(
                    f"SELECT count(*) FROM policy_step WHERE plan_id=(SELECT id FROM policy_plan WHERE job_id='{job}') AND state<>'DONE'"
                )
                == "0",
                90,
            )
            assert steps(job) == before
            assert sql(f"SELECT count(*) FROM policy_plan WHERE job_id='{job}'") == "1"
            assert (
                sql(
                    f"SELECT count(*) FROM outbox WHERE destination='model.jobs' AND partition_key='{job}'"
                )
                == "1"
            )
            events = (signals / "observations").read_text().splitlines()
            assert sum(line.startswith("FIRST POST") for line in events) == 1
            assert not any(line.startswith("SECOND POST") for line in events)
            report = dict(
                revisionId=revision,
                jobId=job,
                firstContainer=one[:12],
                secondContainer=two[:12],
                firstExitCode=137,
                secondsUntilRedelivery=delay,
                modelJobOutboxRows=1,
                plans=1,
                stepIds=before,
                observedRequests=events,
            )
            args.report.parent.mkdir(parents=True, exist_ok=True)
            args.report.write_text(json.dumps(report, indent=2) + "\n")
            print(
                f"PASS SIGKILL before ACK: Kafka redelivered after {delay}s, one plan, {len(before)} identical completed steps."
            )
        finally:
            (signals / "release").touch()
            for name in reversed(created):
                subprocess.run(
                    ["docker", "rm", "-f", name], stdout=subprocess.DEVNULL, check=False
                )
            if replaced:
                cmd("docker", "start", original_id)
            if restored_version is not None:
                api(
                    "/v1/policy/model",
                    "PUT",
                    dict(expectedVersion=restored_version, settings=config["settings"]),
                )


if __name__ == "__main__":
    main()
