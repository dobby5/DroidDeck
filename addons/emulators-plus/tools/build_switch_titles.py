#!/usr/bin/env python3
"""Builds addons/emulators-plus/assets/switch-titles.tsv from blawar/titledb (MIT).

Each line holds a base title: title ID, name, icon and banner. eShop image URLs are stored as their hash only.
The first line records the titledb commit and the build date, which the release workflow checks for staleness.
The add-on reads the file as text, so it stays uncompressed; the .dlc package compresses it.
"""
import argparse
import datetime
import io
import json
import os
import sys
import urllib.request

TITLEDB = "https://raw.githubusercontent.com/blawar/titledb/{ref}/{name}"
COMMITS = "https://api.github.com/repos/blawar/titledb/commits/master"
ESHOP = "https://img-eshop.cdn.nintendo.net/i/"
DEFAULT_REGIONS = ["US.en.json", "GB.en.json", "JP.ja.json"]
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "assets", "switch-titles.tsv")


def fetch(url):
    request = urllib.request.Request(url, headers={"User-Agent": "droiddeck-switch-titles"})
    with urllib.request.urlopen(request, timeout=300) as response:
        return response.read()


def image(url):
    if not url:
        return ""
    if url.startswith(ESHOP) and url.endswith(".jpg"):
        return url[len(ESHOP):-4]
    return url


def clean(text):
    return " ".join(str(text or "").replace("\t", " ").split())


def is_base(title_id):
    try:
        value = int(title_id, 16)
    except (TypeError, ValueError):
        return False
    return len(title_id) == 16 and value & 0x1FFF == 0


def collect(sources):
    titles = {}
    for data in sources:
        for entry in data.values():
            if not isinstance(entry, dict):
                continue
            title_id = (entry.get("id") or "").upper()
            name = clean(entry.get("name"))
            if not is_base(title_id) or not name or title_id in titles:
                continue
            titles[title_id] = (name, image(entry.get("iconUrl")), image(entry.get("bannerUrl")))
    return titles


def render(titles, commit, date):
    out = io.StringIO()
    out.write(f"# titledb {commit} {date}\n")
    for title_id in sorted(titles):
        name, icon, banner = titles[title_id]
        out.write(f"{title_id}\t{name}\t{icon}\t{banner}\n")
    return out.getvalue()


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", default=OUT)
    parser.add_argument("--ref", default=None, help="titledb commit (default: the newest on master)")
    parser.add_argument("--input", action="append", default=[], help="local titledb region file, in order of preference")
    parser.add_argument("--region", action="append", default=[], help="titledb region file to download")
    args = parser.parse_args(argv)

    ref = args.ref
    if ref is None and not args.input:
        ref = json.loads(fetch(COMMITS))["sha"]
    if args.input:
        sources = [json.load(open(path, encoding="utf-8")) for path in args.input]
    else:
        sources = [json.loads(fetch(TITLEDB.format(ref=ref, name=name))) for name in (args.region or DEFAULT_REGIONS)]
    titles = collect(sources)
    if len(titles) < 1000:
        print(f"only {len(titles)} titles; refusing to write a short index", file=sys.stderr)
        return 1
    text = render(titles, ref or "local", datetime.date.today().isoformat())
    out = os.path.abspath(args.out)
    os.makedirs(os.path.dirname(out), exist_ok=True)
    with open(out, "w", encoding="utf-8", newline="\n") as handle:
        handle.write(text)
    print(f"{len(titles)} titles -> {out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
