#!/usr/bin/env python3
"""Packs a release: SZScooter.apk and its signed description, SZScooter-android.json, which the app's updater reads.

    tools/release.py app/build/outputs/apk/release/app-release.apk out/ --notes "What is new"

Both files go into one GitHub release, tagged v<version>. The app installs nothing whose description is not signed
with the private half of updates/release-public.pem. That key stays outside the repository.
"""
import argparse, base64, hashlib, json, os, re, shutil, subprocess, sys, tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
KEY = Path.home() / "Library/Application Support/SZScooter/ReleaseSigning/update-p256.pem"
PACKAGE = "com.intuition.szscooter"


def run(*command):
    return subprocess.run(command, check=True, capture_output=True).stdout


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("apk", type=Path)
    p.add_argument("out", type=Path)
    p.add_argument("--notes", required=True, help="what is new, for the rider, at most 1000 characters")
    p.add_argument("--key", type=Path, default=KEY)
    p.add_argument("--test", action="store_true", help="allow a build made for a test server")
    a = p.parse_args()

    sdk = Path(os.environ.get("ANDROID_HOME", Path.home() / "Library/Android/sdk"))
    tools = max((sdk / "build-tools").iterdir(), key=lambda d: [int(n) for n in re.findall(r"\d+", d.name)])
    badging = run(tools / "aapt2", "dump", "badging", a.apk).decode()
    package, build, version = re.search(r"package: name='(\S+)' versionCode='(\d+)' versionName='(\S+)'", badging).groups()
    if package != PACKAGE or "application-debuggable" in badging:
        sys.exit("This is not a release build of the app.")
    cleartext = "usesCleartextTraffic" in run(tools / "aapt2", "dump", "xmltree", "--file", "AndroidManifest.xml", a.apk).decode() and \
        re.search(r"usesCleartextTraffic\S*=true", run(tools / "aapt2", "dump", "xmltree", "--file", "AndroidManifest.xml", a.apk).decode())
    if cleartext and not a.test:
        sys.exit("This build takes its updates from a test server.")
    if len(a.notes) > 1000:
        sys.exit("The notes are too long.")

    content = a.apk.read_bytes()
    payload = json.dumps({
        "schema": 1, "platform": "android", "build": int(build), "version": version, "size": len(content),
        "sha256": hashlib.sha256(content).hexdigest(), "file": f"{build}.apk", "notes": a.notes,
    }, ensure_ascii=False, separators=(",", ":")).encode()
    with tempfile.TemporaryDirectory() as folder:
        plain, signed = Path(folder, "payload"), Path(folder, "signature")
        plain.write_bytes(payload)
        run("openssl", "dgst", "-sha256", "-sign", a.key, "-out", signed, plain)
        # The app knows only this public key: a wrong private one would lock everybody out.
        run("openssl", "dgst", "-sha256", "-verify", ROOT / "updates/release-public.pem", "-signature", signed, plain)
        envelope = json.dumps({"payload": base64.b64encode(payload).decode(), "signature": base64.b64encode(signed.read_bytes()).decode()})
    if len(envelope) > 16 * 1024:
        sys.exit("The description is too large.")
    a.out.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(a.apk, a.out / "SZScooter.apk")
    (a.out / "SZScooter-android.json").write_text(envelope)
    print(f"{version} (build {build}), {len(content) / 1e6:.1f} MB, in {a.out}")


if __name__ == "__main__":
    main()
