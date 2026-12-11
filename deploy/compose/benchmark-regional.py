#!/usr/bin/env python3
"""Compare regional GET through B1 and B1+B2 against their shared S3/PG."""
import argparse
import concurrent.futures
import hashlib
import http.client
import json
import math
import os
import random
import runpy
import ssl
import statistics
import subprocess
import time
import urllib.request
import uuid
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parent
access = runpy.run_path(str(ROOT / "verify-access.py"))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project", required=True)
    parser.add_argument("--clients", type=int, default=8)
    parser.add_argument("--per-client", type=int, default=12)
    parser.add_argument("--size", type=int, default=2097152)
    args = parser.parse_args()
    if not 1 <= args.clients <= 64 or not 1 <= args.per_client <= 100 or not 1 <= args.size <= 64 << 20:
        parser.error("Unsupported experiment size")
    environment = {**os.environ, "GEO_TARGET_NETWORK":args.project+"_default"}
    command = ["docker","compose","-p","geo-storage-bench-"+str(os.getpid()),"-f",str(ROOT/"compose.benchmark.yaml")]
    subprocess.run(command+["up","-d"],env=environment,check=True)
    try:
        ports = {name:int(subprocess.check_output(command+["port",name,"443"],env=environment).decode()
                          .strip().rsplit(":",1)[1]) for name in ("one","two")}
        probe = access["Probe"]()
        owner = {"Authorization":"Bearer "+probe.login()}
        _, _, raw = probe.request(access["CENTER"]+"/v1/buckets",method="POST",headers=owner,
                                  payload={"requestId":str(uuid.uuid4()),"name":"bench-"+uuid.uuid4().hex})
        bucket = json.loads(raw)["id"]
        path = "/v1/buckets/"+bucket
        for _ in range(100):
            if probe.request(access["REGIONS"][1]+path+"/access?action=WRITE",headers=owner,expect=(204,403))[0]==204:
                break
            time.sleep(.2)
        payload = random.Random(20261211).randbytes(args.size)
        expected = hashlib.sha256(payload).digest()
        path += "/object?key=bench.bin"
        request = urllib.request.Request(access["REGIONS"][1]+path,data=payload,method="PUT",headers={
            **owner,"X-Operation-Id":str(uuid.uuid4()),"Content-Type":"application/octet-stream"})
        with probe.client.open(request,timeout=30) as response:
            result = json.load(response)
            assert result["status"]=="SUCCEEDED"
        tls=ssl.create_default_context(cafile=str(access["LOCAL"]/"tls.pem"))

        def series(which, count):
            durations, upstreams = [], Counter()
            connection = http.client.HTTPSConnection("localhost",ports[which],context=tls,timeout=30)
            try:
                for _ in range(count):
                    start = time.perf_counter()
                    connection.request("GET",path,headers=owner)
                    response = connection.getresponse()
                    data = response.read()
                    durations.append((time.perf_counter()-start)*1000)
                    if response.status!=200 or response.getheader("X-Storage-Response")!="data" or hashlib.sha256(data).digest()!=expected:
                        raise RuntimeError(f"Regional read returned HTTP {response.status}, type {response.getheader('X-Storage-Response')}, {len(data)} bytes")
                    upstreams[response.getheader("X-Benchmark-Upstream")]+=1
            finally:
                connection.close()
            return durations,upstreams
        for name in ("one","two"):
            series(name,4)
        def counters(component):
            output = subprocess.check_output([
                "docker","compose","-p",args.project,"-f",str(ROOT/"compose.yaml"),"-f",str(ROOT/"compose.demo.yaml"),
                "exec","-T",component,"cat","/sys/fs/cgroup/cpu.stat","/sys/fs/cgroup/io.stat"
            ],text=True)
            cpu = next(int(row.split()[1]) for row in output.splitlines() if row.startswith("usage_usec "))
            read_bytes = sum(int(item.split("=")[1]) for item in output.split() if item.startswith("rbytes="))
            return component,(time.monotonic(),cpu,read_bytes)
        def snapshot():
            with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
                return dict(pool.map(counters,("storage-b1","storage-b2","regional-db-b","s3-b")))
        for name in ("one","two","two","one"):
            before=snapshot()
            start = time.perf_counter()
            with concurrent.futures.ThreadPoolExecutor(max_workers=args.clients) as pool:
                results=list(pool.map(lambda _:series(name,args.per_client),range(args.clients)))
            elapsed=time.perf_counter()-start
            after=snapshot()
            samples=sorted(duration for durations,_ in results for duration in durations)
            upstreams=sum((stat for _,stat in results),Counter())
            count=len(samples)
            if len(upstreams)!=(1 if name=="one" else 2):
                raise RuntimeError("Observed upstream count differs from intended topology")
            print(json.dumps({"instances":len(upstreams),"clients":args.clients,"requests":count,
                              "objectBytes":args.size,"seconds":round(elapsed,3),
                              "MiB_per_second":round(count*args.size/(1<<20)/elapsed,2),
                              "p50_ms":round(statistics.median(samples),2),
                              "p95_ms":round(samples[math.ceil(.95*count)-1],2),
                              "cpu_cores":{k:round((v[1]-before[k][1])/1e6/(v[0]-before[k][0]),2)
                                           for k,v in after.items()},
                              "device_read_MiB":{k:round((v[2]-before[k][2])/(1<<20),2) for k,v in after.items()},
                              "upstream_request_counts":sorted(upstreams.values()),
                              "sha256":expected.hex()}),flush=True)
    finally:
        subprocess.run(command+["down"],env=environment,check=True)


if __name__=="__main__":
    main()
