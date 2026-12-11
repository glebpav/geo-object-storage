#!/usr/bin/env python3
"""Verify issuance, regional redirect, expiry, author revocation and public-mode barriers."""
import json
import runpy
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from pathlib import Path

access = runpy.run_path(str(Path(__file__).with_name("verify-access.py")))
CENTER, REGIONS, SUBJECT = access["CENTER"], access["REGIONS"], access["SERVICE_SUBJECT"]


def protected_get(probe, url, expected):
    # A signed URL contains a bearer credential. Avoid URL-bearing library exceptions.
    try:
        response = probe.client.open(urllib.request.Request(url), timeout=10)
    except urllib.error.HTTPError as error:
        response = error
    except OSError:
        raise RuntimeError("TLS request for signed download failed") from None
    with response:
        if response.status not in expected:
            raise RuntimeError(f"Signed download returned HTTP {response.status}, expected {expected}")
        return response.status, response.headers, response.read()


def main():
    probe = access["Probe"]()
    admin = {"Authorization": "Bearer " + probe.login()}
    author = {"Authorization": "Bearer " + probe.service_token()}
    _, _, raw = probe.request(CENTER + "/v1/buckets", method="POST", headers=admin,
                              payload={"requestId": str(uuid.uuid4()), "name": "links-" + uuid.uuid4().hex})
    bucket = json.loads(raw)["id"]
    path = f"/v1/buckets/{bucket}"
    key = "reports/archive.zip"
    query = urllib.parse.urlencode({"key": key})
    grant = CENTER + path + "/grants/" + SUBJECT + "/"
    for role in ("EDITOR", "SHARE"):
        probe.request(grant + role + "?requestId=" + str(uuid.uuid4()), method="PUT", headers=admin)
    for _ in range(120):
        if probe.request(REGIONS[1]+path+"/access?action=WRITE", headers=author, expect=(204,403))[0] == 204:
            break
        time.sleep(.25)
    else:
        raise RuntimeError("Writer permission was not applied in B")
    data = b"PK\x03\x04ignore file extension for transport compression\x00"
    request = urllib.request.Request(REGIONS[1] + path + "/object?" + query, method="PUT", data=data,
                                     headers={**author, "X-Operation-Id": str(uuid.uuid4()),
                                              "Content-Type": "application/zip"})
    with probe.client.open(request, timeout=20) as response:
        revision = json.load(response)["revisionId"]

    def issue(ttl):
        _, _, result = probe.request(CENTER+path+"/links?"+query, method="POST", headers=author,
                                     payload={"ttlSeconds": ttl}, expect=(201,))
        result = json.loads(result)
        assert result["revisionId"] == revision and result["url"].startswith(CENTER + "/s/")
        return result["url"]

    def regional(url):
        _, headers, _ = protected_get(probe, url, (307,))
        assert headers["Cache-Control"] == "no-store"
        location = headers["Location"]
        assert any(location.startswith(region + "/public/v1/download?ticket=") for region in REGIONS)
        return location

    def wait_operation(operation):
        for _ in range(200):
            _, _, result = probe.request(CENTER+"/v1/operations/"+operation, headers=admin)
            if json.loads(result)["status"] == "SUCCEEDED":
                return
            time.sleep(.15)
        raise RuntimeError("Operation barrier did not close")

    original = issue(300)
    location = regional(original)
    _, headers, received = protected_get(probe, location, (200,))
    assert headers["Cache-Control"] == "no-store" and headers["Content-Type"] == "application/zip" and received == data
    expires = regional(issue(2))
    time.sleep(2.1)
    protected_get(probe, expires, (403,))

    revocation = str(uuid.uuid4())
    probe.request(grant+"SHARE?requestId="+revocation, method="DELETE", headers=admin, expect=(200,202))
    wait_operation(revocation)
    protected_get(probe, original, (403,))
    protected_get(probe, location, (403,))
    probe.request(grant+"SHARE?requestId="+str(uuid.uuid4()), method="PUT", headers=admin)
    protected_get(probe, original, (403,))
    reissued = issue(300)
    assert reissued != original
    previous_location = regional(reissued)
    replacement = str(uuid.uuid4())
    request = urllib.request.Request(REGIONS[1]+path+"/object?"+query, method="PUT", data=data+b"v2",
                                     headers={**admin,"X-Operation-Id":replacement,
                                              "X-Expected-Revision":revision,"Content-Type":"application/zip"})
    with probe.client.open(request,timeout=20) as response:
        assert response.status in (200,202)
    wait_operation(replacement)
    protected_get(probe,reissued,(410,))
    protected_get(probe,previous_location,(412,403,))

    public = CENTER+"/public/v1/objects?"+urllib.parse.urlencode({"bucketId":bucket, "key":key})
    protected_get(probe, public, (403,))
    operation = str(uuid.uuid4())
    probe.request(CENTER+path+"/read-mode", method="PUT", headers=admin,
                  payload={"requestId":operation, "mode":"PUBLIC"}, expect=(200,202))
    wait_operation(operation)
    public_location = regional(public)
    for _ in range(100):
        if protected_get(probe, public_location, (200,403))[0] == 200:
            break
        time.sleep(.2)
    else:
        raise RuntimeError("Public mode did not converge")
    operation = str(uuid.uuid4())
    probe.request(CENTER+path+"/read-mode", method="PUT", headers=admin,
                  payload={"requestId":operation, "mode":"PRIVATE"}, expect=(200,202))
    wait_operation(operation)
    protected_get(probe, public_location, (403,))
    print("Private link, bounded redirect expiry, revocation generation and public-mode barrier passed.")


if __name__ == "__main__":
    main()
