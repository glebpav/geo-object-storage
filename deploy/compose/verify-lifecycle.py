#!/usr/bin/env python3
"""A stopped C cannot acknowledge replacement, deletion or revocation; an open v1 stream survives."""
import argparse
import hashlib
import json
import os
import runpy
import subprocess
import time
import urllib.parse
import urllib.request
import uuid
from pathlib import Path

access=runpy.run_path(str(Path(__file__).with_name("verify-access.py")))
center,regions=access["CENTER"],access["REGIONS"]


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project",required=True)
    args=parser.parse_args()
    def region_c(command):
        ids=subprocess.check_output(["docker","ps","-aq","--filter","label=com.docker.compose.project="+args.project,
                                     "--filter","label=com.docker.compose.service=storage-c1"],text=True).split()
        if len(ids)!=1:
            raise RuntimeError("Expected one C1 in test project")
        subprocess.run(["docker",command,ids[0]],check=True,stdout=subprocess.DEVNULL)
    probe=access["Probe"]()
    owner={"Authorization":"Bearer "+probe.login()}
    reader={"Authorization":"Bearer "+probe.service_token()}
    _,_,raw=probe.request(center+"/v1/buckets",method="POST",headers=owner,payload=dict(
        requestId=str(uuid.uuid4()),name="lifecycle-"+uuid.uuid4().hex))
    bucket=json.loads(raw)["id"]
    path=f'/v1/buckets/{bucket}'
    obj=path+'/object?key=report'
    subject=access['SERVICE_SUBJECT']
    grant=path+'/grants/'+subject+'/READER'
    probe.request(center+grant+'?requestId='+str(uuid.uuid4()),method='PUT',headers=owner)
    def wait_access(region,headers,code):
        for _ in range(200):
            actual=probe.request(region+path+'/access?action=READ',headers=headers,expect=(204,403,502,503))[0]
            if actual==code:
                return
            time.sleep(.2)
        raise RuntimeError("Permission projection timeout")
    for region in regions:
        wait_access(region,reader,204)
    def put(region,data,expected=None,operation=None):
        operation=operation or str(uuid.uuid4())
        headers={**owner,"X-Operation-Id":operation,"Content-Type":"application/octet-stream"}
        if expected:
            headers["X-Expected-Revision"]=expected
        request=urllib.request.Request(region+obj,data=data,method="PUT",headers=headers)
        try:
            response=probe.client.open(request,timeout=30)
        except urllib.error.HTTPError as error:
            response=error
        with response:
            return response.status,json.load(response)
    def wait(operation):
        for _ in range(240):
            _,_,raw=probe.request(center+"/v1/operations/"+operation,headers=owner)
            if json.loads(raw)["status"]=="SUCCEEDED":
                return
            time.sleep(.25)
        raise RuntimeError("Barrier pending: "+operation)
    original=os.urandom(12*1024*1024)
    second=b"replacement revision"
    status,receipt=put(regions[0],original)
    v1=receipt["revisionId"]
    assert status==200 and v1
    stream=probe.client.open(urllib.request.Request(regions[0]+obj,headers=reader),timeout=60)
    try:
        prefix=stream.read(4096)
        region_c("stop")
        try:
            status,accepted=put(regions[1],second,v1)
            assert status==202 and accepted["status"]=="PENDING"
            v2=accepted["revisionId"]
            status,conflict=put(regions[0],b"losing edit",v1)
            assert status==409 and conflict["actualRevision"]==v2 and conflict["expectedRevision"]==v1
        finally:
            region_c("start")
        wait(accepted["operationId"])
        _,headers,hint=probe.request(regions[0]+obj,headers=reader)
        assert headers["X-Storage-Response"]=="route" and json.loads(hint)["revisionId"]==v2
        assert probe.request(regions[1]+obj,headers=reader)[2]==second
        assert hashlib.sha256(prefix+stream.read()).digest()==hashlib.sha256(original).digest()
    finally:
        stream.close()
    region_c("stop")
    try:
        operation=str(uuid.uuid4())
        _,_,raw=probe.request(center+grant+"?requestId="+operation,method="DELETE",headers=owner,expect=(202,))
        assert json.loads(raw)["status"]=="PENDING"
    finally:
        region_c("start")
    wait(operation)
    for region in regions:
        wait_access(region,reader,403)
    region_c("stop")
    try:
        operation=str(uuid.uuid4())
        status,_,raw=probe.request(center+obj,method="DELETE",
            headers={**owner,"X-Operation-Id":operation,"X-Expected-Revision":v2},expect=(202,))
        assert json.loads(raw)["status"]=="PENDING"
    finally:
        region_c("start")
    wait(operation)
    for region in regions:
        probe.request(region+obj,headers=owner,expect=(404,))
    print("PASS: live v1 stream completed; stale author lost CAS; new GET reached v2; C gated all three barriers.")

if __name__=="__main__":
    main()
