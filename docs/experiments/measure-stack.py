#!/usr/bin/env python3
"""Exercise the isolated one-region deployment in compose.policy-experiment.yaml."""

import copy
import gzip
import hashlib
import json
import math
from pathlib import Path
import random
import runpy
import subprocess
import sys
import time
import urllib.parse
import urllib.request
import uuid

ROOT = Path(__file__).resolve().parents[2]
DEPLOY = ROOT / "deploy/compose"
PROJECT = "geo-policy-experiment"
CENTER = "https://localhost:28443"
REGION = "https://localhost:28444"
IDENTITY = "https://localhost:28447"
helpers = runpy.run_path(str(DEPLOY / "verify-access.py"))
N = 20


def wait(label, fn, seconds=120):
    until = time.monotonic() + seconds
    while time.monotonic() < until:
        value = fn()
        if value:
            return value
        time.sleep(0.3)
    raise TimeoutError(label)


def sql(query):
    return subprocess.check_output(
        [
            "docker",
            "compose",
            "-p",
            PROJECT,
            "-f",
            str(DEPLOY / "compose.yaml"),
            "-f",
            str(DEPLOY / "compose.policy-experiment.yaml"),
            "exec",
            "-T",
            "catalog-primary",
            "psql",
            "-U",
            "postgres",
            "-d",
            "catalog",
            "-Atc",
            query,
        ],
        text=True,
    ).strip()


def main():
    client = helpers["Probe"](IDENTITY)
    for origin in (IDENTITY, CENTER, REGION):
        wait(
            "ready " + origin,
            lambda: client.request(
                origin + "/actuator/health", expect=(200, 401, 502, 503)
            )[0]
            in (200, 401),
        )
    owner = {"Authorization": "Bearer " + client.login()}

    def api(path, method="GET", body=None, codes=(200,)):
        reply = client.request(
            CENTER + path, method=method, payload=body, headers=owner, expect=codes
        )[2]
        return json.loads(reply) if reply else None

    bucket = str(
        uuid.UUID(
            api(
                "/v1/buckets",
                "POST",
                {"name": "gzip-" + uuid.uuid4().hex, "requestId": str(uuid.uuid4())},
            )["id"]
        )
    )
    path = f"/v1/buckets/{bucket}"
    wait(
        "bucket grant",
        lambda: client.request(
            REGION + path + "/access?action=WRITE",
            headers=owner,
            expect=(204, 403, 502, 503),
        )[0]
        == 204,
    )
    rng = random.Random(417)
    pattern = b"geo-storage-control-catalog-data"
    source = bytearray(
        (pattern * (2 * 1024 * 1024 // len(pattern) + 1))[: 2 * 1024 * 1024]
    )
    source[::8] = rng.randbytes(len(source) // 8)
    source = bytes(source)
    checksum = hashlib.sha256(source).hexdigest()
    key = "object"

    def upload():
        req = urllib.request.Request(
            REGION + path + "/object?key=" + key,
            method="PUT",
            data=source,
            headers={
                **owner,
                "X-Operation-Id": str(uuid.uuid4()),
                "Content-Type": "application/octet-stream",
            },
        )
        with client.client.open(req, timeout=30) as r:
            return json.load(r)

    receipt = upload()
    rev = str(uuid.UUID(receipt["revisionId"]))
    initial = wait(
        "first evaluation",
        lambda: sql(
            f"SELECT reason FROM policy_plan WHERE revision_id='{rev}' LIMIT 1"
        ),
    )
    link = api(path + "/links?key=" + key, "POST", {"ttlSeconds": 600}, (200, 201))[
        "url"
    ]
    assert urllib.parse.urlsplit(link).netloc == "localhost:28443"
    samples = []

    def measure(profile):
        fields = {"Accept-Encoding": "gzip"}
        fixed_format = client.request(link, headers=fields, expect=(307,))[1][
            "Location"
        ]
        assert urllib.parse.urlsplit(fixed_format).netloc == "localhost:28444"
        for i in range(N):
            for through_center in [False, True] if i % 2 == 0 else [True, False]:
                start = time.perf_counter_ns()
                destination = fixed_format
                if through_center:
                    destination = client.request(link, headers=fields, expect=(307,))[
                        1
                    ]["Location"]
                _, headers, encoded = client.request(destination, headers=fields)
                if profile == "GZIP":
                    assert headers.get("Content-Encoding") == "gzip"
                    result = gzip.decompress(encoded)
                else:
                    assert headers.get("Content-Encoding") is None
                    result = encoded
                assert hashlib.sha256(result).hexdigest() == checksum
                elapsed = round((time.perf_counter_ns() - start) / 1e6, 3)
                samples.append(
                    dict(
                        profile=profile,
                        via="center+region" if through_center else "region",
                        trial=i + 1,
                        ms=elapsed,
                        wireBytes=len(encoded),
                    )
                )
        return len(encoded)

    baseline = measure("NONE")
    original = api("/v1/policy/model")
    model = copy.deepcopy(original["settings"])
    p = model["parameters"]
    for weight in (
        "latencyWeight",
        "networkWeight",
        "syncWeight",
        "cpuWeight",
        "migrationWeight",
        "availabilityWeight",
        "budgetWeight",
    ):
        p[weight] = 0
    p.update(
        storageWeight=25,
        compressionChangeThreshold=0,
        addReplicaThreshold=0,
        deleteReplicaThreshold=0,
    )
    changed = api(
        "/v1/policy/model",
        "PUT",
        {"expectedVersion": original["version"], "settings": model},
    )
    try:
        storage_class = api(
            "/v1/admin/storage-classes",
            "POST",
            dict(
                name="gzip-" + uuid.uuid4().hex,
                minReplicas=1,
                maxReplicas=1,
                allowedRegions=["A"],
                demandProfile={"A": 10},
            ),
            (200, 201),
        )
        start = time.monotonic()
        api(
            path + "/storage-class?key=" + key,
            "PUT",
            dict(expectedRevision=rev, classId=storage_class["id"]),
            (204,),
        )
        manual = str(uuid.uuid4())
        for _ in range(2):
            api(
                "/v1/evaluation-requests",
                "POST",
                dict(requestId=manual, revisionId=rev),
            )
        timeline = []

        def switched():
            raw = sql(
                f"SELECT count(*),coalesce(string_agg(profile,','),'') FROM object_representation WHERE revision_id='{rev}' AND state='READY'"
            )
            count, profile = raw.split("|")
            timeline.append(
                dict(
                    seconds=round(time.monotonic() - start, 3),
                    readyRegions=int(count),
                    profile=profile,
                )
            )
            return profile == "GZIP"

        wait("GZIP promotion", switched)

        def replica():
            _, _, data = client.request(
                REGION + path + "/object?key=" + key + "&routeOnly=true&refresh=true",
                headers=owner,
            )
            value = json.loads(data)
            assert value["revisionId"] == rev
            return next((r for r in value["replicas"] if r["profile"] == "GZIP"), None)

        record = wait("regional GZIP", replica)
        compressed = measure("GZIP")
        assert (record["encodedLength"], baseline) == (compressed, len(source))
        assert all(row["readyRegions"] == 1 for row in timeline)
        logical = str(uuid.uuid4())
        read_headers = {**owner, "X-Logical-Read-Id": logical, "X-Read-Origin": "A"}
        for _ in range(2):
            client.request(REGION + path + "/object?key=" + key, headers=read_headers)

        def deduplicated():
            return (
                sql(
                    f"SELECT count(*) FROM demand_read WHERE revision_id='{rev}' AND logical_read_id='{logical}' AND origin_region='A' AND served_at IS NOT NULL"
                )
                == "1"
            )

        wait("demand telemetry", deduplicated)
        estimate = sql(f"""SELECT (i.input->>'sourceBytes')::bigint,(p->>'ratio')::float FROM evaluation_snapshot i JOIN evaluation_job j USING(job_id)
                    CROSS JOIN LATERAL jsonb_array_elements(i.input->'profiles') p WHERE j.revision_id='{rev}' AND p->>'code'='GZIP' LIMIT 1""")
        raw, ratio = map(float, estimate.split("|"))
        assert int(raw) == len(source)
        series = {}
        for profile in ("NONE", "GZIP"):
            for via in ("region", "center+region"):
                durations = sorted(
                    s["ms"]
                    for s in samples
                    if s["profile"] == profile and s["via"] == via
                )
                series[f"{via} {profile}"] = {
                    "p50Ms": durations[math.ceil(0.5 * N) - 1],
                    "p95Ms": durations[math.ceil(0.95 * N) - 1],
                }
        result = dict(
            sourceBytes=len(source),
            encodedBytes=compressed,
            predictedEncodedBytes=math.ceil(raw / ratio),
            assumedRatio=ratio,
            observedRatio=round(len(source) / compressed, 4),
            sourceSha256=checksum,
            firstDecision=initial,
            initialVersion=original["version"],
            experimentVersion=changed["version"],
            operationId=receipt["operationId"],
            revisionId=rev,
            bucketId=bucket,
            representationId=record["representationId"],
            runsPerSeries=N,
            transition=timeline,
            series=series,
            samples=samples,
        )
        dest = (
            Path(sys.argv[1])
            if len(sys.argv) > 1
            else ROOT / "docs/experiments/results"
        )
        dest.mkdir(parents=True, exist_ok=True)
        (dest / "compose-gzip.json").write_text(json.dumps(result, indent=2) + "\n")
        print(
            json.dumps(
                {
                    k: result[k]
                    for k in (
                        "sourceBytes",
                        "encodedBytes",
                        "predictedEncodedBytes",
                        "series",
                    )
                },
                ensure_ascii=False,
            )
        )
    finally:
        api(
            "/v1/policy/model",
            "PUT",
            dict(expectedVersion=changed["version"], settings=original["settings"]),
        )


if __name__ == "__main__":
    main()
