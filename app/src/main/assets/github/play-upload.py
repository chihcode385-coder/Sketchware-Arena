#!/usr/bin/env python3
# Sketchware Arena: uploads an App Bundle to Google Play (Android Publisher API v3) with a service account.
# No pip packages: the JWT is signed with openssl. Writes play-result.json and the step summary.
import base64
import json
import os
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

API = "https://androidpublisher.googleapis.com/androidpublisher/v3/applications/"
UPLOAD = "https://androidpublisher.googleapis.com/upload/androidpublisher/v3/applications/"


def b64url(data):
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def result(ok, message, **extra):
    data = dict(ok=ok, message=message, **extra)
    with open("play-result.json", "w") as f:
        json.dump(data, f)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a") as f:
            f.write(("### ✅ " if ok else "### ❌ ") + "Google Play\n\n" + message + "\n")
    print(("::notice title=Google Play::" if ok else "::error title=Google Play::") + message.replace("\n", " "))
    if not ok:
        sys.exit(1)


def token(sa):
    now = int(time.time())
    header = b64url(json.dumps({"alg": "RS256", "typ": "JWT"}).encode())
    claims = b64url(json.dumps({
        "iss": sa["client_email"],
        "scope": "https://www.googleapis.com/auth/androidpublisher",
        "aud": sa.get("token_uri", "https://oauth2.googleapis.com/token"),
        "iat": now,
        "exp": now + 3000,
    }).encode())
    unsigned = (header + "." + claims).encode()
    with tempfile.NamedTemporaryFile("w", delete=False, suffix=".pem") as key:
        key.write(sa["private_key"])
    try:
        signature = subprocess.run(["openssl", "dgst", "-sha256", "-sign", key.name], input=unsigned,
                                   capture_output=True, check=True).stdout
    finally:
        os.unlink(key.name)
    jwt = unsigned.decode() + "." + b64url(signature)
    body = urllib.parse.urlencode({"grant_type": "urn:ietf:params:oauth:grant-type:jwt-bearer", "assertion": jwt}).encode()
    request = urllib.request.Request(sa.get("token_uri", "https://oauth2.googleapis.com/token"), data=body)
    try:
        with urllib.request.urlopen(request, timeout=60) as response:
            return json.load(response)["access_token"]
    except urllib.error.HTTPError as e:
        text = e.read().decode(errors="replace")
        try:
            text = json.loads(text).get("error_description") or text
        except Exception:
            pass
        raise Exception("HTTP %d: %s" % (e.code, text[:300]))


class ApiError(Exception):
    pass


def call(method, url, access, data=None, content_type="application/json", timeout=120):
    headers = {"Authorization": "Bearer " + access}
    if data is not None:
        headers["Content-Type"] = content_type
        if content_type == "application/json":
            data = json.dumps(data).encode()
    request = urllib.request.Request(url, data=data, method=method, headers=headers)
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            text = response.read().decode() or "{}"
            return json.loads(text)
    except urllib.error.HTTPError as e:
        text = e.read().decode(errors="replace")
        try:
            message = json.loads(text)["error"]["message"]
        except Exception:
            message = text[:500]
        raise ApiError("HTTP %d: %s" % (e.code, message))


def main():
    sa_path, aab = sys.argv[1], sys.argv[2]
    options = json.loads(base64.b64decode(os.environ["IN_RELEASE"]).decode("utf-8"))
    package = str(options.get("package_name", "")).strip()
    track = str(options.get("track") or "internal").strip()
    status = str(options.get("status") or "completed").strip()
    name = str(options.get("release_name") or "").strip()
    notes = str(options.get("notes") or "").strip()
    rollout = str(options.get("rollout") or "").strip()
    try:
        with open(sa_path) as f:
            sa = json.load(f)
        if "private_key" not in sa or "client_email" not in sa:
            raise ValueError("missing private_key / client_email")
    except Exception as e:
        result(False, "The service account file isn't a valid Google Cloud service account key (%s)." % e)
        return
    print("Service account:", sa["client_email"])
    try:
        access = token(sa)
    except Exception as e:
        result(False, "Google refused the service account key: %s" % e)
        return

    base = API + urllib.parse.quote(package)
    try:
        edit = call("POST", base + "/edits", access, {})
    except ApiError as e:
        hint = ""
        if "404" in str(e) or "not found" in str(e).lower():
            hint = ("\nThe app %s must already exist in Play Console (create it and upload the first bundle once by hand)"
                    " and the service account %s needs access to it (Play Console → Users and permissions)."
                    % (package, sa["client_email"]))
        elif "403" in str(e):
            hint = ("\nGive the service account %s the release permissions in Play Console → Users and permissions."
                    % sa["client_email"])
        result(False, "Couldn't open an edit for %s: %s%s" % (package, e, hint))
        return
    edit_id = edit["id"]
    edit_url = base + "/edits/" + edit_id
    print("Edit", edit_id)

    size = os.path.getsize(aab)
    print("Uploading %s (%.1f MB)" % (os.path.basename(aab), size / 1048576.0))
    with open(aab, "rb") as f:
        data = f.read()
    try:
        bundle = call("POST", UPLOAD + urllib.parse.quote(package) + "/edits/" + edit_id + "/bundles?uploadType=media",
                      access, data, "application/octet-stream", timeout=900)
    except ApiError as e:
        hint = ""
        text = str(e).lower()
        if "version code" in text:
            hint = "\nIncrease the version code (project settings) and publish again."
        elif "signed with" in text or "certificate" in text:
            hint = "\nThe bundle must be signed with the upload key registered in Play Console."
        result(False, "Google Play rejected the bundle: %s%s" % (e, hint))
        return
    version_code = bundle["versionCode"]
    print("Uploaded, version code", version_code)

    def release(release_status):
        r = {"versionCodes": [str(version_code)], "status": release_status}
        if name:
            r["name"] = name
        if notes:
            r["releaseNotes"] = [{"language": "en-US", "text": notes[:500]}]
        if release_status == "inProgress":
            r["userFraction"] = float(rollout)
        return r

    effective = status
    if status == "completed" and track == "production" and rollout:
        try:
            fraction = float(rollout)
            if 0 < fraction < 1:
                effective = "inProgress"
        except ValueError:
            pass
    try:
        call("PUT", edit_url + "/tracks/" + urllib.parse.quote(track), access, {"track": track, "releases": [release(effective)]})
        call("POST", edit_url + ":commit", access, {})
    except ApiError as e:
        if "draft app" in str(e).lower() and effective != "draft":
            print("The app is still a draft in Play Console: creating a draft release instead")
            effective = "draft"
            try:
                edit = call("POST", base + "/edits", access, {})
                edit_url = base + "/edits/" + edit["id"]
                bundle_list = call("GET", edit_url + "/bundles", access)
                if not any(str(b.get("versionCode")) == str(version_code) for b in bundle_list.get("bundles", [])):
                    call("POST", UPLOAD + urllib.parse.quote(package) + "/edits/" + edit["id"] + "/bundles?uploadType=media",
                         access, data, "application/octet-stream", timeout=900)
                call("PUT", edit_url + "/tracks/" + urllib.parse.quote(track), access, {"track": track, "releases": [release("draft")]})
                call("POST", edit_url + ":commit", access, {})
            except ApiError as e2:
                result(False, "Google Play: %s" % e2)
                return
        else:
            result(False, "Google Play didn't accept the release on the %s track: %s" % (track, e))
            return

    labels = {"internal": "Internal testing", "alpha": "Closed testing", "beta": "Open testing", "production": "Production"}
    message = "Version code %s of %s was released on %s (%s)." % (version_code, package, labels.get(track, track), effective)
    if effective == "draft":
        message += "\nIt's a draft: finish the release in Play Console."
    result(True, message, versionCode=version_code, track=track, status=effective, package=package)


if __name__ == "__main__":
    main()
