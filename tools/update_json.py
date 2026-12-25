#!/usr/bin/env python3
"""update.json for a release: what the app's updater needs (version, build number, APK, checksum), in the same form
as GitHub's own answer. A file has no limit on checks per IP, so it also works through a VPN server many people share.
Usage: update_json.py TAG true|false(pre-release) NOTES.md APK [APK for 64-bit phones] > update.json"""
import datetime, hashlib, json, os, sys

tag, pre, notes, apks = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4:]
base = "https://github.com/chaliraza777/ReXVPN/releases/"
def asset(apk):
    name = os.path.basename(apk)
    with open(apk, "rb") as f:
        sha = hashlib.sha256(f.read()).hexdigest()
    return {"name": name, "browser_download_url": base + "download/" + tag + "/" + name, "digest": "sha256:" + sha}
json.dump({
    "tag_name": tag, "prerelease": pre == "true", "draft": False,
    "html_url": base + "tag/" + tag,
    "published_at": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
    "body": open(notes, encoding="utf-8").read(),
    "assets": [asset(a) for a in apks],
}, sys.stdout, ensure_ascii=False, indent=1)
