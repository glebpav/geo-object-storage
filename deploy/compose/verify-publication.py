#!/usr/bin/env python3
"""Check an ambiguous first PUT, replay from a second region and a competing create."""
import concurrent.futures
import json
import runpy
import argparse
import subprocess
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path

access = runpy.run_path(str(Path(__file__).with_name("verify-access.py")))
CENTER, REGIONS = access["CENTER"], access["REGIONS"]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--faults-project", help="stop/restart Kafka and control services only in this demo Compose project")
    project = parser.parse_args().faults_project
    client = access["Probe"]()
    owner = {"Authorization": "Bearer " + client.login()}
    _, _, created = client.request(CENTER + "/v1/buckets", method="POST", headers=owner,
                                   payload={"requestId": str(uuid.uuid4()), "name": "pub-" + uuid.uuid4().hex})
    bucket = json.loads(created)["id"]
    for region in REGIONS:
        for attempt in range(80):
            status, _, _ = client.request(region + f"/v1/buckets/{bucket}/access?action=WRITE",
                                          headers=owner, expect=(204,403,502,503))
            if status == 204:
                break
            time.sleep(0.25)
        else:
            raise RuntimeError("Regional owner grant did not arrive")

    def put(region, key, operation, payload, accepted=(200,)):
        url = region + f"/v1/buckets/{bucket}/object?key=" + key
        fields = {**owner, "X-Operation-Id": operation, "Content-Type": "application/octet-stream"}
        request = urllib.request.Request(url, headers=fields, method="PUT", data=payload)
        try:
            result = client.client.open(request, timeout=20)
        except urllib.error.HTTPError as error:
            result = error
        with result:
            if result.status not in accepted:
                raise RuntimeError(f"PUT {key} returned {result.status}")
            return result.status, (json.load(result) if result.status < 500 else {})

    operation = str(uuid.uuid4())
    data = b"verified first object\x00"
    put(REGIONS[0], "document", operation, data)  # Deliberately discard the response.
    _, _, raw = client.request(CENTER + "/v1/operations/" + operation, headers=owner)
    known = json.loads(raw)
    assert known["status"] == "SUCCEEDED"
    assert put(REGIONS[2], "document", operation, data)[1]["revisionId"] == known["revisionId"]
    assert put(REGIONS[2], "document", operation, b"different", (409,))[1]["status"] == "CONFLICT"
    with concurrent.futures.ThreadPoolExecutor(2) as pool:
        writers = [pool.submit(put, region, "race", str(uuid.uuid4()), data, (200,409)) for region in REGIONS[:2]]
        assert sorted(writer.result()[0] for writer in writers) == [200,409]
    print("PASS: recovered committed PUT, same result through C, changed-body conflict and one concurrent winner.")
    if project:
        def compose(*args):
            base = Path(__file__).parent
            return subprocess.check_output(["docker", "compose", "-p", project, "-f", str(base/"compose.yaml"),
                                            "-f", str(base/"compose.demo.yaml"), *args], text=True).strip()
        def sql(query):
            return compose("exec","-T","catalog-primary","psql","-U","postgres","-d","catalog","-Atc",query)
        revision = uuid.UUID(known["revisionId"])
        assert sql(f"select (select count(*) from object_representation where revision_id='{revision}') || ':' || "
                   f"(select count(*) from evaluation_job where revision_id='{revision}')") == "1:1"
        brokers = ["kafka-a","kafka-b","kafka-c"]
        try:
            compose("pause", *brokers)
            _, result = put(REGIONS[0], "offline-brokers", str(uuid.uuid4()), data)
            revision = uuid.UUID(result["revisionId"])
            query = f"select count(*) from outbox where payload::jsonb->>'revisionId'='{revision}' and published_at is null"
            assert sql(query) == "2"
        finally:
            compose("unpause", *brokers)
        for _ in range(120):
            if sql(query) == "0":
                break
            time.sleep(1)
        else:
            raise RuntimeError("Outbox delivery did not resume")
        next_id = str(uuid.uuid4())
        try:
            compose("stop", "control-a","control-b")
            try:
                put(REGIONS[0], "offline-center", next_id, data, (202,500,502,503,504))
            except TimeoutError:
                pass  # The owner still checks the original operation ID after recovery.
        finally:
            compose("start", "control-a","control-b")
        for _ in range(120):
            code,_,body = client.request(CENTER+"/v1/operations/"+next_id,headers=owner,expect=(200,404,502,503,504))
            if code == 200 and json.loads(body)["status"] == "SUCCEEDED":
                break
            time.sleep(1)
        else:
            raise RuntimeError("Verified write was not recovered")
        print("PASS: one representation and one job, independent outbox delivery, recovery after center outage.")
    print("Verified bucket", bucket, "first revision", known["revisionId"])


if __name__ == "__main__":
    main()
