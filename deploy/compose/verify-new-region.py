#!/usr/bin/env python3
"""Start D1 then D2 in a named, disposable three-region deployment. Leaves D serving until the demo is shut down."""

import argparse
import gzip
import json
import runpy
import subprocess
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path

BASE = Path(__file__).resolve().parent
shared = runpy.run_path(str(BASE / "verify-access.py"))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--demo-project", required=True)
    parser.add_argument(
        "--overlay",
        action="append",
        default=[],
        type=Path,
        help="Additional Compose settings of the running demo",
    )
    args = parser.parse_args()
    base = [
        "docker",
        "compose",
        "-p",
        args.demo_project,
        "-f",
        str(BASE / "compose.yaml"),
        "-f",
        str(BASE / "compose.demo.yaml"),
    ]

    def run(*cmd):
        return subprocess.check_output(
            cmd, text=True, stderr=subprocess.PIPE, timeout=100
        ).strip()

    assert run(*base, "port", "control", "443") == "127.0.0.1:18443"
    # Match the image actually deployed by this project, including stage-specific build tags.
    image = run(
        "docker",
        "inspect",
        "--format",
        "{{.Config.Image}}",
        run(*base, "ps", "-q", "storage-c1"),
    )
    runpy.run_path(str(BASE / "enroll-region-d.py"))["main"]()
    overlay = BASE / ".local/region-d/verified-image.yaml"
    overlay.write_text(
        "services:\n  storage-d1:\n    image: "
        + json.dumps(image)
        + "\n  storage-d2:\n    image: "
        + json.dumps(image)
        + "\n"
    )
    for path in args.overlay:
        base.extend(["-f", str(path.resolve())])
    base.extend(["-f", str(BASE / "compose.region-d.yaml"), "-f", str(overlay)])

    def cc(*params):
        return run(*base, *params)

    def sql(statement):
        return cc(
            "exec",
            "-T",
            "regional-db-d",
            "psql",
            "-U",
            "postgres",
            "-d",
            "regional",
            "-Atc",
            statement,
        )

    def until(name, fn):
        deadline = time.monotonic() + 150
        while time.monotonic() < deadline:
            try:
                val = fn()
                if val:
                    return val
            except (
                subprocess.SubprocessError,
                urllib.error.URLError,
                TimeoutError,
                ConnectionError,
            ):
                pass
            time.sleep(0.4)
        raise RuntimeError("Timed out waiting for " + name)

    api = shared["Probe"]()
    auth = {"Authorization": "Bearer " + api.login()}
    center = shared["CENTER"]
    d = "https://localhost:18449"

    def regions():
        return json.loads(api.request(center + "/v1/bootstrap", headers=auth)[2])[
            "regions"
        ]

    if cc("ps", "-q", "storage-d2"):
        raise SystemExit(
            "Use a fresh named demo to verify D2 joining after D1, or keep the existing D running."
        )
    assert not any(r["id"] == "D" for r in regions()), (
        "D must be JOINING before the first process starts"
    )
    cc("up", "-d", "regional-db-d", "s3-d", "storage-d1", "regional-d")
    until("D1 admitted", lambda: any(r["id"] == "D" for r in regions()))
    generation = until(
        "D shared generation",
        lambda: sql(
            "SELECT generation FROM region_gate WHERE region_id='D' AND state='SERVING'"
        ),
    )
    _, _, raw = api.request(
        center + "/v1/buckets",
        method="POST",
        headers=auth,
        expect=(200, 201),
        payload={"requestId": str(uuid.uuid4()), "name": "dynamic-" + uuid.uuid4().hex},
    )
    bucket = json.loads(raw)["id"]
    path = "/v1/buckets/" + bucket
    until(
        "D writer grant",
        lambda: api.request(
            d + path + "/access?action=WRITE",
            headers=auth,
            expect=(204, 403, 502, 503, 504),
        )[0]
        == 204,
    )
    content = b"D accepted this write outside the original deployment\0"
    key = "arrival.bin"
    request = urllib.request.Request(
        d + path + "/object?key=" + key,
        method="PUT",
        headers={
            **auth,
            "X-Operation-Id": str(uuid.uuid4()),
            "Content-Type": "application/octet-stream",
        },
        data=content,
    )
    with api.client.open(request, timeout=15) as reply:
        revision = json.load(reply)["revisionId"]
    cc("up", "-d", "--no-deps", "storage-d2")

    # Wait for the fresh process itself, not just a successful request through the D proxy.
    # A protected request to D2 with no bearer distinguishes a closed filter (503) from a serving authentication chain (401).
    def second_admitted():
        container = cc("ps", "-q", "storage-d2")
        if not container:
            return False
        response = cc(
            "exec",
            "-T",
            "regional-d",
            "curl",
            "--cacert",
            "/etc/geo/ca.pem",
            "--max-time",
            "5",
            "--silent",
            "--output",
            "/dev/null",
            "--write-out",
            "%{http_code}",
            "https://storage-d2:8080/v1/bootstrap",
        )
        return response == "401"

    until("D2 process admission", second_admitted)
    assert (
        sql(
            "SELECT generation FROM region_gate WHERE region_id='D' AND state='SERVING'"
        )
        == generation
    )
    assert api.request(d + path + "/object?key=" + key, headers=auth)[2] == content
    assert (
        json.loads(
            api.request(center + path + "/metadata?key=" + key, headers=auth)[2]
        )["revisionId"]
        == revision
    )
    key = "placement.bin"
    a = shared["REGIONS"][0]
    request = urllib.request.Request(
        a + path + "/object?key=" + key,
        method="PUT",
        headers={**auth, "X-Operation-Id": str(uuid.uuid4()), "Content-Type": "application/octet-stream"},
        data=content,
    )
    with api.client.open(request, timeout=15) as reply:
        placed_revision = json.load(reply)["revisionId"]
    _, _, raw_class = api.request(
        center + "/v1/admin/storage-classes",
        method="POST",
        headers=auth,
        expect=(201,),
        payload={
            "name": "two-regions-" + uuid.uuid4().hex,
            "minReplicas": 2, "maxReplicas": 2, "allowedRegions": ["A", "D"], "demandProfile": {},
        },
    )
    api.request(
        center + path + "/storage-class?key=" + key,
        method="PUT",
        headers=auth,
        payload={"expectedRevision": placed_revision, "classId": json.loads(raw_class)["id"]},
        expect=(204,),
    )

    def ready_regions():
        result = json.loads(api.request(center + path + "/placement?key=" + key, headers=auth)[2])
        return result["revisionId"] == placed_revision and {r["regionId"] for r in result["replicas"]} == {"A", "D"}

    until("registered copies in A and D", ready_regions)
    _, headers, copied = api.request(d + path + "/object?key=" + key + "&refresh=true", headers=auth)
    if headers["X-Profile"] == "GZIP":
        copied = gzip.decompress(copied)
    assert headers["X-Revision-Id"] == placed_revision and copied == content
    print("PASS: the model placed the second required copy in the enrolled D and D returned the original bytes.")
    print(
        "PASS: D absent from initial bootstrap, D1 restored and accepted PUT, D2 joined the same database generation, and GET returned the original bytes."
    )


if __name__ == "__main__":
    main()
