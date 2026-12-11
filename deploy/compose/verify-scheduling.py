#!/usr/bin/env python3
"""Verify durable reevaluation, telemetry and confirmed sole-copy loss on a running demo project."""

import argparse
import json
from pathlib import Path
import runpy
import subprocess
import time
import urllib.parse
import urllib.request
import uuid

BASE = Path(__file__).resolve().parent
access = runpy.run_path(str(BASE / "verify-access.py"))


def wait_until(check, seconds=100):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        value = check()
        if value:
            return value
        time.sleep(0.35)
    raise TimeoutError(f"Timed out waiting for {check.__name__}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--solo",
        action="store_true",
        help="use the isolated one-region experiment on ports 28443–28447",
    )
    parser.add_argument(
        "--project", required=True, help="name of the running demo Compose project"
    )
    parser.add_argument(
        "--lose-test-copy",
        action="store_true",
        help="delete only the sole copy created by this invocation",
    )
    parser.add_argument("--report", type=Path, help="write JSON evidence from this run")
    args = parser.parse_args()
    if args.solo:
        if args.project != "geo-policy-experiment":
            raise ValueError("The 28xxx experiment has a fixed project name")
    probe = access["Probe"](
        "https://localhost:28447" if args.solo else access["IDENTITY"]
    )
    client = {"Authorization": "Bearer " + probe.login()}
    center = "https://localhost:28443" if args.solo else access["CENTER"]
    regions = ["https://localhost:28444"] if args.solo else access["REGIONS"]
    compose_file = BASE / (
        "compose.policy-experiment.yaml" if args.solo else "compose.demo.yaml"
    )

    def compose(*command, stdin=None):
        return subprocess.run(
            [
                "docker",
                "compose",
                "-p",
                args.project,
                "-f",
                str(BASE / "compose.yaml"),
                "-f",
                str(compose_file),
                *command,
            ],
            check=True,
            capture_output=True,
            text=True,
            input=stdin,
        ).stdout.strip()

    def sql(statement):
        return compose(
            "exec",
            "-T",
            "catalog-primary",
            "psql",
            "-U",
            "postgres",
            "-d",
            "catalog",
            "-Atc",
            statement,
        )

    def endpoint(url, method="GET", data=None):
        return json.loads(
            probe.request(url, headers=client, method=method, payload=data)[2]
        )

    bucket = str(
        uuid.UUID(
            endpoint(
                center + "/v1/buckets",
                "POST",
                {"name": "audit-" + uuid.uuid4().hex, "requestId": str(uuid.uuid4())},
            )["id"]
        )
    )
    key = "audit-" + uuid.uuid4().hex
    path = f"/v1/buckets/{bucket}/object?key={key}"

    def can_write():
        return (
            probe.request(
                regions[0] + f"/v1/buckets/{bucket}/access?action=WRITE",
                headers=client,
                expect=(204, 403, 502, 503),
            )[0]
            == 204
        )

    wait_until(can_write)
    write = urllib.request.Request(
        regions[0] + path,
        data=b"unique failure-recovery acceptance object",
        method="PUT",
        headers={
            **client,
            "Content-Type": "application/octet-stream",
            "X-Operation-Id": str(uuid.uuid4()),
        },
    )
    with probe.client.open(write, timeout=25) as result:
        receipt = json.load(result)
    revision = str(uuid.UUID(receipt["revisionId"]))

    def evaluated():
        return (
            sql(
                f"SELECT count(*) FROM evaluation_job WHERE revision_id='{revision}' AND state='ACCEPTED'"
            )
            == "1"
        )

    wait_until(evaluated)

    request_id = str(uuid.uuid4())
    command = {"requestId": request_id, "revisionId": revision}
    for _ in range(2):
        assert (
            endpoint(center + "/v1/evaluation-requests", "POST", command)["requestId"]
            == request_id
        )

    def manual():
        return (
            sql(
                f"SELECT count(*) FROM evaluation_job WHERE revision_id='{revision}' AND cause LIKE '%MANUAL%' AND state='ACCEPTED'"
            )
            == "1"
        )

    wait_until(manual)
    read_id = str(uuid.uuid4())
    origin = "A" if args.solo else "B"
    fields = {**client, "X-Read-Origin": origin, "X-Logical-Read-Id": read_id}
    _, headers, route = probe.request(
        regions[0 if args.solo else 1] + path + "&routeOnly=true", headers=fields
    )
    assert headers["X-Storage-Response"] == "route"
    assert json.loads(route)["revisionId"] == revision
    for _ in range(2):
        assert (
            probe.request(regions[0] + path, headers=fields)[2]
            == b"unique failure-recovery acceptance object"
        )

    def telemetry():
        return (
            sql(
                f"SELECT count(*) FROM demand_read WHERE revision_id='{revision}' AND logical_read_id='{read_id}' AND origin_region='{origin}' AND served_at IS NOT NULL"
            )
            == "1"
        )

    wait_until(telemetry)
    print(
        f"PASS single manual evaluation after replay and one {origin}-origin read across two deliveries from A."
    )

    report = dict(
        bucketId=bucket,
        revisionId=revision,
        operationId=receipt["operationId"],
        manualRequestId=request_id,
        logicalReadId=read_id,
        origin=origin,
        acceptedManualJobs=1,
        servedReadsAfterTwoDeliveries=1,
    )

    def save():
        if args.report is not None:
            args.report.parent.mkdir(parents=True, exist_ok=True)
            args.report.write_text(json.dumps(report, indent=2) + "\n")

    if not args.lose_test_copy:
        save()
        return
    # All three catalog identifiers come from the freshly created fixture, never from arbitrary user input.
    records = sql(f"""SELECT p.region_id||'|'||p.physical_key FROM object_representation p JOIN object_revision r ON r.id=p.revision_id
                     WHERE r.id='{revision}' AND r.bucket_id='{bucket}' AND r.object_key='{key}' AND p.state='READY'""").splitlines()
    if len(records) != 1 or not records[0].startswith("A|"):
        raise RuntimeError(
            "Fixture no longer has exactly one ready representation in A"
        )
    physical = records[0][2:]
    s3_settings = json.loads((BASE / ".local" / "a-s3.json").read_text())
    credential = next(
        x for x in s3_settings["identities"] if x["name"] == "regional-store"
    )["credentials"][0]
    url = "http://127.0.0.1:8333/physical-objects/" + urllib.parse.quote(
        physical, safe="/"
    )
    # Feed the disposable fixture credential on stdin without exposing it in process arguments or output.
    options = "\n".join(
        [
            "silent",
            "show-error",
            "fail",
            'aws-sigv4 = "aws:amz:us-east-1:s3"',
            'request = "DELETE"',
            "url = " + json.dumps(url),
            "user = "
            + json.dumps(credential["accessKey"] + ":" + credential["secretKey"]),
        ]
    )
    fault_at = time.monotonic()
    compose("exec", "-T", "s3-a", "curl", "--config", "-", stdin=options)
    assert probe.request(regions[0] + path, headers=client, expect=(409, 503))[0] in (
        409,
        503,
    )

    def failed():
        return (
            sql(
                f"SELECT count(*) FROM policy_plan WHERE revision_id='{revision}' AND reason='NO_READY_SOURCE' AND remaining_deficit=1"
            )
            == "1"
        )

    wait_until(failed, 135)
    meta = endpoint(center + f"/v1/buckets/{bucket}/metadata?key={key}")
    assert meta["revisionId"] == revision
    assert (
        probe.request(
            regions[0] + path + "&refresh=true", headers=client, expect=(503,)
        )[0]
        == 503
    )
    assert (
        sql(
            f"SELECT count(*) FROM replica_loss_evidence WHERE revision_id='{revision}'"
        )
        == "1"
    )
    report.update(
        secondsUntilConfirmedDeficit=round(time.monotonic() - fault_at, 3),
        freshGetStatus=503,
        statRevision=meta["revisionId"],
        confirmedLossRows=1,
        modelReason="NO_READY_SOURCE",
        remainingDeficit=1,
    )
    save()
    print(
        "PASS confirmed sole-copy loss: one evidence row, immutable stat, GET 503, model deficit 1 and NO_READY_SOURCE."
    )


if __name__ == "__main__":
    main()
