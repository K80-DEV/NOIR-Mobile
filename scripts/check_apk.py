#!/usr/bin/env python3
"""Checks a signed APK before it is published, and prints a receipt as JSON. It changes nothing.

    python3 scripts/check_apk.py app-release.apk [--cert SHA256-OF-THE-SIGNING-CERTIFICATE]

It needs aapt2 and apksigner from the Android build tools (ANDROID_HOME, or in the PATH) and ends with 1 if one check fails.
"""
import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import time
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
# Without the first, the app cannot install its own updates; without the others, phone use and assistant are missing.
NEEDED = ("android.permission.REQUEST_INSTALL_PACKAGES", "android.permission.QUERY_ALL_PACKAGES",
          "android.permission.BIND_ACCESSIBILITY_SERVICE")
# Prebuilt libraries from the source: the NPUs of Tensor, MediaTek and Snapdragon, and the Phonon voice.
LIBRARIES = ("libLiteRtDispatch_GoogleTensor.so", "libnoir_litert_mediatek.so", "libnoir_litert_qualcomm.so", "libnoir_phonon.so")


def tool(name):
    home = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    number = lambda path: [int(x) for x in re.findall(r"\d+", path.parent.name)]
    found = sorted(Path(home, "build-tools").glob("*/" + name), key=number) if home else []
    path = str(found[-1]) if found else shutil.which(name)
    if not path:
        raise SystemExit("%s was not found. Set ANDROID_HOME to the Android SDK." % name)
    return path


def run(*command):
    return subprocess.run([str(x) for x in command], capture_output=True, text=True, timeout=120)


def main():
    args = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    args.add_argument("apk")
    args.add_argument("--cert", help="the expected fingerprint of the signing certificate")
    got = args.parse_args()
    apk = Path(got.apk)
    badging = run(tool("aapt2"), "dump", "badging", apk).stdout
    manifest = run(tool("aapt2"), "dump", "xmltree", "--file", "AndroidManifest.xml", apk).stdout
    signer = run(tool("apksigner"), "verify", "--print-certs", apk)
    package = re.search(r"package: name='([^']*)' versionCode='(\d+)' versionName='([^']*)'", badging)
    if not package:
        raise SystemExit("aapt2 cannot read this file")
    gradle = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
    wanted = tuple(re.search(x, gradle)[1] for x in (r'applicationId = "([^"]+)"', r"versionCode = (\d+)", r'versionName = "([^"]+)"'))
    certs = re.findall(r"certificate SHA-256 digest: ([0-9a-f]{64})", signer.stdout)
    checks = {"package_and_version": package.groups() == wanted, "signature": signer.returncode == 0 and bool(certs),
              "not_debuggable": "application-debuggable" not in badging}
    for name in NEEDED:
        checks[name.rsplit(".", 1)[1]] = '"%s"' % name in manifest
    with zipfile.ZipFile(apk) as content:
        inside = set(content.namelist())
    for name in LIBRARIES:
        checks[name] = "lib/arm64-v8a/" + name in inside
    if got.cert:
        checks["certificate"] = re.sub(r"[^0-9a-f]", "", got.cert.lower()) in certs
    data = apk.read_bytes()
    print(json.dumps({"ok": all(checks.values()), "product": "noir-android", "package": package[1], "version_code": int(package[2]),
                      "version": package[3], "sha256": hashlib.sha256(data).hexdigest(), "bytes": len(data), "certificates": certs,
                      "checks": checks, "checked_utc": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())}, indent=2))
    return 0 if all(checks.values()) else 1


if __name__ == "__main__":
    sys.exit(main())
