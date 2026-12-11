#!/usr/bin/env python3
"""Verify credential issuance, catalog grants and regional admission on the demo stack."""
import base64
import hashlib
import http.cookiejar
import json
import re
import secrets
import ssl
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from pathlib import Path

LOCAL = Path(__file__).resolve().parent / ".local"
IDENTITY = "https://localhost:18447"
CENTER = "https://localhost:18443"
REGIONS = [f"https://localhost:{port}" for port in (18444, 18445, 18446)]
PUBLIC_ID = "00000000-0000-4000-8000-000000000091"
SERVICE_ID = "00000000-0000-4000-8000-000000000141"
SERVICE_SUBJECT = "00000000-0000-4000-8000-000000000241"
CALLBACK = "http://127.0.0.1:17173/callback"


class ManualRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class Probe:
    def __init__(self, identity_url=IDENTITY):
        self.identity_url = identity_url
        tls = ssl.create_default_context(cafile=str(LOCAL / "tls.pem"))
        self.client = urllib.request.build_opener(
            urllib.request.HTTPSHandler(context=tls),
            urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()),
            ManualRedirect(),
        )

    def request(self, url, *, method="GET", form=None, payload=None, headers=None, expect=(200,)):
        fields = dict(headers or {})
        body = None
        if form is not None:
            fields["Content-Type"] = "application/x-www-form-urlencoded"
            body = urllib.parse.urlencode(form).encode()
        if payload is not None:
            fields["Content-Type"] = "application/json"
            body = json.dumps(payload).encode()
        request = urllib.request.Request(url, data=body, headers=fields, method=method)
        try:
            response = self.client.open(request, timeout=15)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            status = response.status
            if status not in expect:
                path = urllib.parse.urlsplit(url).path
                raise RuntimeError(f"{method} {path}: HTTP {status}, expected {expect}")
            return status, response.headers, response.read()

    def login(self):
        verifier = secrets.token_urlsafe(48)
        state = secrets.token_urlsafe(24)
        challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
        query = urllib.parse.urlencode(dict(
            response_type="code", client_id=PUBLIC_ID, redirect_uri=CALLBACK, state=state,
            code_challenge_method="S256", code_challenge=challenge, audience="geo-storage",
        ))
        self.request(self.identity_url + "/oauth2/authorize?" + query, expect=(302,))
        _, _, page = self.request(self.identity_url + "/login")
        csrf = re.search(rb'name="_csrf"[^>]+value="([^"]+)"', page).group(1).decode()
        self.request(self.identity_url + "/login", method="POST", form={
            "username": "admin", "password": (LOCAL / "admin-password").read_text().strip(), "_csrf": csrf,
        }, expect=(302,))
        _, headers, _ = self.request(self.identity_url + "/oauth2/authorize?" + query, expect=(302,))
        callback = urllib.parse.urlsplit(headers["Location"])
        assert callback.geturl().split("?")[0] == CALLBACK
        values = urllib.parse.parse_qs(callback.query)
        assert values["state"] == [state]
        _, _, result = self.request(self.identity_url + "/oauth2/token", method="POST", form=dict(
            grant_type="authorization_code", client_id=PUBLIC_ID, code=values["code"][0],
            code_verifier=verifier, redirect_uri=CALLBACK,
        ))
        return json.loads(result)["access_token"]

    def service_token(self):
        secret = (LOCAL / "sdk-demo-client-secret").read_text().strip()
        basic = base64.b64encode(f"{SERVICE_ID}:{secret}".encode()).decode()
        _, _, result = self.request(self.identity_url + "/oauth2/token", method="POST",
                                    form=dict(grant_type="client_credentials", audience="geo-storage"),
                                    headers={"Authorization": "Basic " + basic})
        result = json.loads(result)
        assert "refresh_token" not in result
        return result["access_token"]


def main():
    probe = Probe()
    admin = {"Authorization": "Bearer " + probe.login()}
    service = {"Authorization": "Bearer " + probe.service_token()}
    body = {"requestId": str(uuid.uuid4()), "name": "acl-" + uuid.uuid4().hex}
    _, _, created = probe.request(CENTER + "/v1/buckets", method="POST", payload=body, headers=admin)
    bucket = json.loads(created)["id"]
    _, _, repeated = probe.request(CENTER + "/v1/buckets", method="POST", payload=body, headers=admin)
    assert json.loads(repeated)["id"] == bucket
    permission = f"/v1/buckets/{bucket}/access?action=WRITE"
    for region in REGIONS:
        probe.request(region + permission, headers=service, expect=(403,))
        probe.request(region + permission, expect=(401,))
    probe.request(f"{CENTER}/v1/buckets/{bucket}/grants/{SERVICE_SUBJECT}/EDITOR?requestId={uuid.uuid4()}",
                  method="PUT", headers=admin)
    for region in REGIONS:
        deadline = time.monotonic() + 30
        while True:
            status, _, _ = probe.request(region + permission, headers=service, expect=(204, 403))
            if status == 204:
                break
            if time.monotonic() > deadline:
                raise RuntimeError("Regional permission was not applied")
            time.sleep(0.25)
    probe.request(f"{CENTER}/internal/v1/buckets/{bucket}/permissions", headers=service, expect=(401,))
    print("PASS: PKCE, client credentials, bucket creation replay, grant applied in A/B/C and audience separation.")


if __name__ == "__main__":
    main()
