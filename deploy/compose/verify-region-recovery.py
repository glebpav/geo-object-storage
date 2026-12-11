#!/usr/bin/env python3
"""On a named disposable demo, restore C to a fresh PostgreSQL database while retaining its S3 and original database."""

import argparse
import json
import runpy
import subprocess
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path

BASE = Path(__file__).resolve().parent
common = runpy.run_path(str(BASE / "verify-access.py"))
CENTER, REGIONS = common["CENTER"], common["REGIONS"]


def until(name, check, seconds=180):
    limit = time.monotonic() + seconds
    while time.monotonic() < limit:
        try:
            value = check()
            if value:
                return value
        except (urllib.error.URLError, TimeoutError, ConnectionError):
            pass
        time.sleep(0.35)
    raise RuntimeError("Timed out waiting for " + name)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--faults-project", required=True)
    parser.add_argument(
        "--overlay",
        action="append",
        default=[],
        type=Path,
        help="Additional Compose configuration used by this running demo (repeatable).",
    )
    args = parser.parse_args()
    compose = [
        "docker",
        "compose",
        "-p",
        args.faults_project,
        "-f",
        str(BASE / "compose.yaml"),
        "-f",
        str(BASE / "compose.demo.yaml"),
    ]
    for overlay in args.overlay:
        compose.extend(["-f", str(overlay.resolve())])

    def run(*args):
        result = subprocess.run(
            args,
            check=True,
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            timeout=90,
        )
        return result.stdout.strip()

    def cc(*args):
        return run(*compose, *args)

    assert cc("port", "control", "443") == "127.0.0.1:18443"
    original = cc("ps", "-q", "storage-c1")
    assert original and cc("ps", "-q", "regional-db-c"), (
        "The running demo must contain C"
    )
    suffix = uuid.uuid4().hex[:10]
    database = "recovered_" + suffix
    transient = args.faults_project + "-recovery-c-" + suffix

    def sql(db, statement):
        return cc(
            "exec",
            "-T",
            "regional-db-c",
            "psql",
            "-v",
            "ON_ERROR_STOP=1",
            "-U",
            "postgres",
            "-d",
            db,
            "-Atc",
            statement,
        )

    probe = common["Probe"]()
    owner = {"Authorization": "Bearer " + probe.login()}
    service = {"Authorization": "Bearer " + probe.service_token()}

    def api(url, method="GET", body=None, headers=owner, expect=(200,)):
        status, _, raw = probe.request(
            url, method=method, payload=body, headers=headers, expect=expect
        )
        return status, (json.loads(raw) if raw else {})

    _, bucket = api(
        CENTER + "/v1/buckets",
        "POST",
        {"requestId": str(uuid.uuid4()), "name": "recovery-" + suffix},
        expect=(200, 201),
    )
    bucket = bucket["id"]
    path = "/v1/buckets/" + bucket
    subject = common["SERVICE_SUBJECT"]
    api(CENTER + path + "/grants/" + subject + "/READER?requestId=" + str(uuid.uuid4()), "PUT")
    for region in REGIONS:
        until(
            "service role at " + region,
            lambda: probe.request(
                region + path + "/access?action=READ",
                headers=service,
                expect=(204, 403, 503),
            )[0]
            == 204,
        )

    def put(key, content):
        request = urllib.request.Request(
            REGIONS[2] + path + "/object?key=" + key,
            data=content,
            method="PUT",
            headers={
                **owner,
                "Content-Type": "application/octet-stream",
                "X-Operation-Id": str(uuid.uuid4()),
            },
        )
        with probe.client.open(request, timeout=20) as reply:
            return json.load(reply)["revisionId"]

    content = b"recovery acceptance " + suffix.encode() + b"\0"
    keep = put("keep.bin", content)
    remove = put("removed.bin", b"tombstone")
    _, klass = api(
        CENTER + "/v1/admin/storage-classes",
        "POST",
        {
            "name": "C-" + suffix,
            "minReplicas": 1,
            "maxReplicas": 1,
            "allowedRegions": ["C"],
            "demandProfile": {},
        },
        expect=(201,),
    )
    api(
        CENTER + path + "/storage-class?key=keep.bin",
        "PUT",
        {"expectedRevision": keep, "classId": klass["id"]},
        expect=(204,),
    )

    def inventory():
        _, p = api(CENTER + path + "/placement?key=keep.bin")
        return any(r["regionId"] == "C" for r in p["replicas"])

    until("C verified copy", inventory)
    until(
        "original catalog serving",
        lambda: sql("regional", "SELECT state FROM region_gate WHERE region_id='C'")
        == "SERVING",
    )

    def generation(db):
        return sql(
            db,
            "SELECT generation FROM region_gate WHERE region_id='C' AND state='SERVING'",
        )

    old_generation = generation("regional")
    cold_generation = None
    sql("postgres", "CREATE DATABASE " + database + " OWNER geo_app")
    stopped = False
    started = False
    try:
        cc("stop", "storage-c1")
        stopped = True
        first, _, _ = probe.request(
            REGIONS[2] + path + "/object?key=keep.bin",
            headers=owner,
            expect=(502, 503, 504),
        )
        assert first in (502, 503, 504)
        deletion = str(uuid.uuid4())
        revocation = str(uuid.uuid4())
        api(
            CENTER + path + "/object?key=removed.bin",
            "DELETE",
            headers={
                **owner,
                "X-Operation-Id": deletion,
                "X-Expected-Revision": remove,
            },
            expect=(200, 202),
        )
        api(
            CENTER + path + "/grants/" + subject + "/READER?requestId=" + revocation,
            "DELETE",
            expect=(200, 202),
        )
        for op in (deletion, revocation):
            _, state = api(CENTER + "/v1/admin/operations/" + op)
            assert "C" in state["awaitingRegions"]
        # The old database, object store, consumer group and original container are retained.
        cc(
            "run",
            "--detach",
            "--no-deps",
            "--use-aliases",
            "--name",
            transient,
            "-e",
            "SPRING_DATASOURCE_URL=jdbc:postgresql://regional-db-c:5432/" + database,
            "storage-c1",
        )
        started = True

        def safe_new_request():
            status, _, _ = probe.request(
                REGIONS[2] + path + "/object?key=keep.bin",
                headers=service,
                expect=(401, 403, 502, 503, 504),
            )
            return status == 403

        until("refused old grant after admission", safe_new_request)
        for op in (deletion, revocation):
            until(
                "coordinator acknowledged " + op,
                lambda: api(CENTER + "/v1/admin/operations/" + op)[1]["status"]
                == "SUCCEEDED",
            )
        assert (
            probe.request(
                REGIONS[2] + path + "/object?key=removed.bin",
                headers=owner,
                expect=(404,),
            )[0]
            == 404
        )
        assert (
            probe.request(REGIONS[2] + path + "/object?key=keep.bin", headers=owner)[2]
            == content
        )
        n = int(
            sql(
                database,
                "SELECT count(*) FROM catalog_offset WHERE topic IN ('catalog.events','bucket.permissions')",
            )
        )
        assert n >= 6, "Every partition requires its own recovery position"
        copies = int(
            sql(
                database,
                "SELECT count(*) FROM local_representation WHERE recovered_from_catalog AND bucket_id='"
                + bucket
                + "'",
            )
        )
        assert copies >= 1
        cold_generation = generation(database)
        assert cold_generation and cold_generation != old_generation
        print(
            "PASS: fresh C database verified S3 and served the original bytes; old grant denied, tombstone 404, both barriers acknowledged,",
            n,
            "partition offsets.",
        )
    finally:
        if started:
            run("docker", "rm", "--force", transient)
        if stopped:
            run("docker", "start", original)
        if stopped:
            until(
                "original C container caught up",
                lambda: probe.request(
                    REGIONS[2] + path + "/access?action=READ",
                    headers=owner,
                    expect=(204, 403, 502, 503, 504),
                )[0]
                == 204,
            )
        if cold_generation:
            returned_generation = generation("regional")
            assert returned_generation and returned_generation not in (
                old_generation,
                cold_generation,
            )
            assert (
                probe.request(
                    REGIONS[2] + path + "/object?key=keep.bin",
                    headers=service,
                    expect=(403,),
                )[0]
                == 403
            )
            assert (
                probe.request(
                    REGIONS[2] + path + "/object?key=removed.bin",
                    headers=owner,
                    expect=(404,),
                )[0]
                == 404
            )
            assert (
                probe.request(
                    REGIONS[2] + path + "/object?key=keep.bin", headers=owner
                )[2]
                == content
            )
            print(
                "PASS: returning original C was fenced by generation, took another snapshot and preserved the later revocation and tombstone."
            )
        # This uniquely named test database is the only one created by this execution.
        sql("postgres", "DROP DATABASE " + database)


if __name__ == "__main__":
    main()
