#!/usr/bin/env python3
"""Measure the extra 307 round trip when a protected download starts at the center."""
import hashlib
import http.client
import json
import math
import runpy
import ssl
import statistics
import time
import urllib.parse
import urllib.request
import uuid
from pathlib import Path


def main():
    access=runpy.run_path(str(Path(__file__).with_name("verify-access.py")))
    probe=access["Probe"]()
    owner={"Authorization":"Bearer "+probe.login()}
    center=access["CENTER"]
    _,_,created=probe.request(center+"/v1/buckets",method="POST",headers=owner,
                              payload={"requestId":str(uuid.uuid4()),"name":"route-"+uuid.uuid4().hex})
    bucket=uuid.UUID(json.loads(created)["id"])
    path=f"/v1/buckets/{bucket}"
    region=access["REGIONS"][1]
    for _ in range(150):
        if probe.request(region+path+"/access?action=WRITE",headers=owner,expect=(204,403))[0]==204: break
        time.sleep(.2)
    file=bytes(range(256))*256
    checksum=hashlib.sha256(file).digest()
    put=urllib.request.Request(region+path+"/object?key=report.bin",method="PUT",data=file,
                               headers={**owner,"X-Operation-Id":str(uuid.uuid4()),"Content-Type":"application/octet-stream"})
    with probe.client.open(put,timeout=20) as response:
        assert json.load(response)["status"]=="SUCCEEDED"
    _,_,result=probe.request(center+path+"/links?key=report.bin",method="POST",headers=owner,
                             payload={"ttlSeconds":300},expect=(201,))
    link=json.loads(result)["url"]
    context=ssl.create_default_context(cafile=str(access["LOCAL"]/"tls.pem"))
    connections={}
    def get(url):
        target=urllib.parse.urlsplit(url)
        if target.netloc not in connections:
            connections[target.netloc]=http.client.HTTPSConnection(target.hostname,target.port,context=context,timeout=10)
        route=target.path+("?"+target.query if target.query else "")
        connection=connections[target.netloc]
        connection.request("GET",route,headers={"Accept-Encoding":"identity"})
        response=connection.getresponse()
        return response.status,response.getheader("Location"),response.read()
    try:
        status,location,_=get(link)
        assert status==307
        assert get(location)[2]==file
        for mode in ("regional","central","central","regional"):
            times=[]
            for _ in range(40):
                start=time.perf_counter()
                if mode=="central":
                    status,endpoint,_=get(link)
                    assert status==307
                else:
                    endpoint=location
                status,_,payload=get(endpoint)
                times.append((time.perf_counter()-start)*1000)
                if status!=200 or hashlib.sha256(payload).digest()!=checksum:
                    raise RuntimeError(f"Regional data check failed with HTTP {status}")
            times.sort()
            print(json.dumps({"via":mode,"objects":len(times),"size":len(file),
                              "p50_ms":round(statistics.median(times),2),
                              "p95_ms":round(times[math.ceil(.95*len(times))-1],2)}))
    finally:
        for connection in connections.values(): connection.close()


if __name__=="__main__":
    main()
