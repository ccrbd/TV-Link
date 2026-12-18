#!/usr/bin/env python3
"""Publish a soft update: the web page, channel lists and page scripts, without a new app.

Commit your changes to tv/src/main/assets first. This writes content/manifest.json for the current commit,
signs it with signing/content.pem (not in the repository) and, with --push, commits and pushes it.
TVs check once a day and take it if it is newer than what they have. See tv/.../Content.kt.

  python3 tools/publish-content.py           # write and sign only
  python3 tools/publish-content.py --push    # also commit and push

An app built after this carries these files and this version itself (BuildConfig.CONTENT), so it never takes an older download.
"""
import hashlib, json, os, re, subprocess, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = "tv/src/main/assets/"
KEY = os.path.join(ROOT, "signing/content.pem")

def git(*a, binary=False):
    r = subprocess.run(["git", *a], cwd=ROOT, capture_output=True, check=True)
    return r.stdout if binary else r.stdout.decode().strip()

def main():
    if not os.path.exists(KEY): sys.exit("signing/content.pem is missing: only the owner can publish updates.")
    names = [n for n in git("ls-files", ASSETS).splitlines()
             if re.match(r"^(index\.html|lists/[^/]+\.m3u|web/[a-z0-9-]+\.js)$", n[len(ASSETS):])]
    dirty = git("status", "--porcelain", "--", *names)
    if dirty: sys.exit("Commit these first:\n" + dirty)
    commit = git("rev-parse", "HEAD")
    bundled = 3  # the version of the files in apps built before any update was published (Content.BUNDLED)
    gradle = open(os.path.join(ROOT, "tv/build.gradle.kts")).read()
    min_app = int(re.search(r"versionCode = (\d+)", gradle).group(1))
    out = os.path.join(ROOT, "content"); os.makedirs(out, exist_ok=True)
    mf = os.path.join(out, "manifest.json")
    prev = json.load(open(mf))["version"] if os.path.exists(mf) else 0
    files = {}
    for n in names:
        b = git("show", f"{commit}:{n}", binary=True)
        files[n[len(ASSETS):]] = {"from": n, "sha256": hashlib.sha256(b).hexdigest(), "size": len(b)}
    m = {"version": max(prev, bundled) + 1, "minApp": min_app, "commit": commit, "files": files}
    open(mf, "w").write(json.dumps(m, indent=1, sort_keys=True) + "\n")
    sig = os.path.join(out, "manifest.sig")
    subprocess.run(["openssl", "dgst", "-sha256", "-sign", KEY, "-out", sig, mf], check=True)
    pub = subprocess.run(["openssl", "ec", "-in", KEY, "-pubout"], capture_output=True, check=True).stdout
    subprocess.run(["openssl", "dgst", "-sha256", "-verify", "/dev/stdin", "-signature", sig, mf], input=pub, check=True, capture_output=True)
    print(f"Content update {m['version']} for app versionCode {min_app}+, commit {commit[:10]}: {', '.join(files)}")
    if "--push" in sys.argv:
        git("add", "content/manifest.json", "content/manifest.sig")
        git("commit", "-m", f"Content update {m['version']}")
        subprocess.run(["git", "push", "-q"], cwd=ROOT, check=True)
        print("Pushed. TVs take it within a day, or at once with GET /api/content?check=1.")

main()
