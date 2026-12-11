#!/usr/bin/env python3
"""Exercise regional GET, an uncached route and the catalog's keyset pagination."""
import argparse
import hashlib
import json
import runpy
import subprocess
import time
import urllib.request
import uuid
from pathlib import Path

access = runpy.run_path(str(Path(__file__).with_name("verify-access.py")))
center, regions = access["CENTER"], access["REGIONS"]


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--faults-project")
    project=parser.parse_args().faults_project
    def containers(command,names):
        ids=[]
        for name in names:
            matches=subprocess.check_output(["docker","ps","-aq","--filter","label=com.docker.compose.project="+project,
                                             "--filter","label=com.docker.compose.service="+name],text=True).split()
            if len(matches)!=1:
                raise RuntimeError("Expected exactly one container for "+name)
            ids.extend(matches)
        subprocess.run(["docker",command,*ids],check=True,stdout=subprocess.DEVNULL)
    probe = access["Probe"]()
    owner = {"Authorization":"Bearer " + probe.login()}
    _,_,raw = probe.request(center+"/v1/buckets",method="POST",headers=owner,
                            payload={"requestId":str(uuid.uuid4()),"name":"read-"+uuid.uuid4().hex})
    bucket = json.loads(raw)["id"]
    path = "/v1/buckets/"+bucket
    for region in regions:
        for _ in range(120):
            status,_,_ = probe.request(region+path+"/access?action=READ",headers=owner,expect=(204,403,502,503))
            if status==204:
                break
            time.sleep(.25)
        else:
            raise RuntimeError("Read right unavailable")
    def put(key, data, content_type="application/octet-stream"):
        request = urllib.request.Request(regions[0]+path+"/object?key="+key,method="PUT",data=data,
                                         headers={**owner,"X-Operation-Id":str(uuid.uuid4()),"Content-Type":content_type})
        with probe.client.open(request,timeout=20) as response:
            return json.load(response)["revisionId"]
    def get_json(suffix):
        return json.loads(probe.request(center+path+suffix,headers=owner)[2])
    payload = b"regional read\x00"
    digest = hashlib.sha256(payload).hexdigest()
    form_bytes=b"literal=100%&invalid_escape=%FF%\x00"
    put("opaque-form",form_bytes,"application/x-www-form-urlencoded")
    assert probe.request(regions[0]+path+"/object?key=opaque-form",headers=owner)[2]==form_bytes

    a = put("reports/a",payload)
    c = put("reports/c",b"sample c")
    listing = "/objects?prefix=reports%2F&limit=1"
    page = get_json(listing)
    assert page["items"][0]["key"] == "reports/a" and page["items"][0]["revisionId"] == a and page["nextCursor"]
    put("reports/0",b"insert before cursor")
    rest = get_json(listing+"&cursor="+page["nextCursor"])
    assert [item["revisionId"] for item in rest["items"]] == [c] and rest["nextCursor"] is None
    stat = get_json("/metadata?key=reports%2Fa")
    assert (stat["revisionId"],stat["sourceSize"],stat["checksum"]) == (a,len(payload),digest)
    _,headers,route = probe.request(regions[1]+path+"/object?key=reports%2Fa&refresh=true",headers=owner)
    assert headers["X-Storage-Response"]=="route" and json.loads(route)["revisionId"]==a
    target=json.loads(route)["replicas"][0]
    assert target["regionId"]=="A" and target["endpoint"]==regions[0]
    _,headers,data=probe.request(target["endpoint"]+path+"/object?key=reports%2Fa",headers=owner)
    assert data==payload and headers["X-Revision-Id"]==a and headers["X-Checksum"]==digest
    probe.request(regions[1]+path+"/object?key=missing",headers=owner,expect=(404,))
    if project:
        brokers=["kafka-a","kafka-b","kafka-c"]
        try:
            containers("pause",brokers)
            frozen=put("late",payload)
            assert get_json("/metadata?key=late")["revisionId"]==frozen
            assert get_json("/objects?prefix=late")["items"][0]["revisionId"]==frozen
            _,_,hint=probe.request(regions[1]+path+"/object?key=late",headers=owner)
            assert json.loads(hint)["revisionId"]==frozen
        finally:
            containers("unpause",brokers)
        direct=regions[0]+path+"/object?key=reports%2Fa"
        assert probe.request(direct,headers=owner)[2]==payload
        try:
            containers("stop",["control-a","control-b"])
            assert probe.request(direct,headers=owner)[2]==payload
            try:
                probe.request(center+path+"/metadata?key=reports%2Fa",headers=owner,expect=(502,503,504))
            except TimeoutError:
                pass  # A bounded network failure is also a temporary catalog failure.
        finally:
            containers("start",["control-a","control-b"])
        print("PASS: B resolved a miss while Kafka was offline; local A served bytes with both control processes stopped.")
    print("PASS: immediate stat/list across regions, stable cursor, B resolves A, identical source bytes and confirmed 404.")


if __name__ == "__main__":
    main()
