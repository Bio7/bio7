#!/bin/bash
# Downloads the SWTImageJ plugins bundled with Bio7 (the latest GitHub release
# of every plugin of the catalog of the Plugin Manager) into the folder plugins
# of this plugin (the jars are not in git; of a zip release the files of its
# folder plugins, like the Plugin Manager installs them). Used by the GitHub
# release workflow before the Maven build, and locally to update the plugins.
#
#   ./fetch_plugins.sh                 all plugins of the catalog
#   ./fetch_plugins.sh zarr boofcv     some plugins (the ids of the catalog)
#   BIO7_PLUGIN_CATALOG=<url or file> ./fetch_plugins.sh    another catalog
#
# A plugin without a release (or with an error) is skipped with a warning.
# With GITHUB_TOKEN (set in the workflow) the requests to the GitHub API are
# authenticated (a higher rate limit). The plugins and their versions are
# written to the environment of a GitHub workflow as BIO7_PLUGINS (e.g., for
# the release notes).
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
DEST="$HERE/plugins"
CATALOG="${BIO7_PLUGIN_CATALOG:-https://raw.githubusercontent.com/Bio7/swtimagej-plugin-manager/main/catalog.json}"

mkdir -p "$DEST"
python3 -I -B - "$CATALOG" "$DEST" "$@" <<'PY'
import fnmatch, io, json, os, sys, tempfile, urllib.request, zipfile

catalog, dest, wanted = sys.argv[1], sys.argv[2], sys.argv[3:]
token = os.environ.get("GITHUB_TOKEN", "")

def get(url, api=False):
    headers = {"User-Agent": "fetch-plugins"}
    if api:
        headers["Accept"] = "application/vnd.github+json"
        if token:
            headers["Authorization"] = "Bearer " + token
    with urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=120) as r:
        return r.read()

if os.path.isfile(catalog):
    plugins = json.load(open(catalog, encoding="utf-8"))["plugins"]
else:
    plugins = json.loads(get(catalog))["plugins"]
done = []
for p in plugins:
    if wanted and p["id"] not in wanted:
        continue
    src = p.get("source", {})
    if src.get("type") != "github":
        print(f"::warning::{p['name']}: no GitHub source, skipped")
        continue
    try:
        rel = json.loads(get(f"https://api.github.com/repos/{src['repo']}/releases/latest", api=True))
        assets = [a for a in rel["assets"] if fnmatch.fnmatch(a["name"], src["asset"])]
        if not assets:
            print(f"::warning::{p['name']}: no file {src['asset']} in the release {rel['tag_name']}, skipped")
            continue
        asset = assets[0]
        data = get(asset["browser_download_url"])
        if len(data) != asset["size"] or not data.startswith(b"PK"):
            raise IOError("incomplete download or not a jar")
        if asset["name"].lower().endswith(".zip"):
            # Like the Plugin Manager: the files of the folder plugins of the zip
            files = {}
            with zipfile.ZipFile(io.BytesIO(data)) as z:
                for e in z.infolist():
                    rel_path = e.filename
                    if e.is_dir() or not rel_path.startswith("plugins/"):
                        continue
                    rel_path = rel_path[len("plugins/"):]
                    if rel_path.startswith("/") or ".." in rel_path.split("/"):
                        raise IOError("unsafe path in the zip: " + e.filename)
                    files[rel_path] = z.read(e)
            if not files:
                raise IOError("the zip has no folder plugins")
        else:
            # The older versions of the plugin (e.g. Name-1.0.jar) are replaced
            for old in os.listdir(dest):
                if fnmatch.fnmatch(old, src["asset"]) and old != asset["name"]:
                    os.remove(os.path.join(dest, old))
            files = {asset["name"]: data}
        for rel_path, content in files.items():
            target = os.path.join(dest, *rel_path.split("/"))
            os.makedirs(os.path.dirname(target), exist_ok=True)
            fd, tmp = tempfile.mkstemp(dir=os.path.dirname(target), suffix=".part")
            with os.fdopen(fd, "wb") as f:
                f.write(content)
            os.chmod(tmp, 0o644)
            os.replace(tmp, target)
        done.append(f"{p['name']} {rel['tag_name']}")
        print(f"{p['name']} {rel['tag_name']}: {', '.join(sorted(files))} ({len(data) // 1024} KB)")
    except Exception as e:
        print(f"::warning::{p['name']}: {e}, skipped")
env = os.environ.get("GITHUB_ENV")
if env:
    with open(env, "a", encoding="utf-8") as f:
        f.write("BIO7_PLUGINS=" + ", ".join(done) + "\n")
print(f"{len(done)} plugins in {dest}")
PY
