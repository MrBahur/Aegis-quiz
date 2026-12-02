#!/usr/bin/env python3
"""Download each catalog hero's Dota 2 minimap icon, preferring a custom (cosmetic) Wiki icon."""

import argparse
from concurrent.futures import ThreadPoolExecutor
import gzip
import hashlib
import json
from pathlib import Path
import re
import shutil
import struct
from time import sleep
from urllib.parse import unquote, urlencode, urlsplit
from urllib.request import Request, urlopen

ROOT = Path(__file__).resolve().parents[1]
WEBSITE = ROOT / "website"
ICON_DIR = "assets/images/hero-minimap-icons"
MANIFEST = f"{ICON_DIR}/manifest.json"
WEB_MODULE = WEBSITE / "hero-icons.js"
# The Android app bundles the same files so its UI and LAN browser client work offline.
ANDROID_DIR = ROOT / "app/src/main/assets/hero-minimap-icons"
WIKI = "https://dota2.fandom.com"
CUSTOM_CATEGORY = "Category:Custom_hero_minimap_icons"
STANDARD_CATEGORY = "Category:Hero_minimap_icons"
SUFFIX = " minimap icon.png"
# Last resort for heroes the Dota 2 Wiki has no minimap icon for. Liquipedia files are CC BY-SA 3.0.
LIQUIPEDIA = "https://liquipedia.net/commons"
LIQUIPEDIA_FILES = {"ringmaster": "File:Ringmaster mapicon dota2 gameasset.png"}
PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"


def get(url):
    for attempt in range(3):
        try:
            # Liquipedia's API terms require gzip.
            request = Request(url, headers={"User-Agent": "AegisQuizAssetImporter/1.0",
                                            "Accept-Encoding": "gzip"})
            with urlopen(request, timeout=25) as response:
                data = response.read()
                if response.headers.get("Content-Encoding") == "gzip":
                    data = gzip.decompress(data)
                return response.headers.get_content_type(), data
        except OSError:
            if attempt == 2:
                raise
            sleep(2 ** attempt)


def api(wiki=WIKI, **params):
    params.update(format="json", formatversion="2")
    return json.loads(get(f"{wiki}/api.php?{urlencode(params)}")[1])


def category_files(category):
    """Every file in a Wiki category with its download URL, size and SHA-1."""
    files, cont = [], {}
    while True:
        data = api(action="query", generator="categorymembers", gcmtitle=category, gcmtype="file",
                   gcmlimit="500", prop="imageinfo", iiprop="url|size|mime|sha1", **cont)
        files += [page for page in data.get("query", {}).get("pages", []) if page.get("imageinfo")]
        if "continue" not in data:
            break
        cont = data["continue"]
    if not files:
        raise ValueError(f"{category} returned no files")
    return files


def single_file(title, wiki=WIKI):
    """A file outside the categories, or None if it is missing or redirects to another image."""
    data = api(wiki, action="query", titles=title, prop="imageinfo", iiprop="url|size|mime|sha1")
    page = data["query"]["pages"][0]
    if page.get("missing") or not page.get("imageinfo"):
        return None
    # Ringmaster's page redirects to the generic "Unknown icon", which isn't a hero icon.
    expected = title.removeprefix("File:").replace(" ", "_")
    # The stored file name is the last ".png" path segment (Fandom appends "/revision/latest").
    segments = unquote(urlsplit(page["imageinfo"][0]["url"]).path).split("/")
    if next((s for s in reversed(segments) if s.endswith(".png")), None) != expected:
        return None
    return page


def file_name(page):
    return page["title"].removeprefix("File:")


def download_url(url):
    """The URL to fetch an icon from, after checking it points at one of the two wikis' image stores."""
    parts = urlsplit(url)
    if (parts.scheme == "https" and parts.hostname == "static.wikia.nocookie.net"
            and re.fullmatch(r"cb=\d+", parts.query)
            and re.fullmatch(r"/dota2_gamepedia/images/[0-9a-f]/[0-9a-f]{2}/[^/]+\.png/revision/latest",
                             parts.path, re.I)):
        # Without format=original the Fandom CDN converts images to WebP.
        return url + "&format=original"
    if (parts.scheme == "https" and parts.hostname == "liquipedia.net" and not parts.query
            and re.fullmatch(r"/commons/images/[0-9a-f]/[0-9a-f]{2}/[^/]+\.png", parts.path, re.I)):
        return url
    raise ValueError(f"Unexpected icon URL: {url}")


def custom_hero(name, heroes_by_name):
    """Map "<Item> [Alt ]<Hero> minimap icon.png" to (hero, is_alt)."""
    if not name.endswith(SUFFIX):
        return None, False
    stem = name[: -len(SUFFIX)]
    # Longest name first, so a hero whose name ends another hero's name can't steal its icon.
    for hero_name in sorted(heroes_by_name, key=len, reverse=True):
        if stem.endswith(" " + hero_name):
            prefix = stem[: -len(hero_name) - 1]
            return heroes_by_name[hero_name], prefix.endswith(" Alt")
    return None, False


def choose_icons(heroes, custom_files, standard_files):
    heroes_by_name = {hero["name"]: hero for hero in heroes}
    candidates = {hero["id"]: [] for hero in heroes}
    for page in custom_files:
        hero, is_alt = custom_hero(file_name(page), heroes_by_name)
        if hero:
            candidates[hero["id"]].append((is_alt, file_name(page), page))
    standard = {file_name(page): page for page in standard_files}

    chosen, missing = {}, []
    for hero in heroes:
        options = sorted(candidates[hero["id"]], key=lambda c: (c[0], c[1].casefold()))
        expected = hero["name"] + SUFFIX
        if options:
            # Several cosmetics can have icons; use the main (non-"Alt") style, then the first by name.
            kind, page = "custom", options[0][2]
        elif expected in standard:
            kind, page = "standard", standard[expected]
        else:
            # Newer heroes can have the standard file without being added to the category yet.
            kind, page = "file", single_file("File:" + expected)
        if not page and hero["id"] in LIQUIPEDIA_FILES:
            kind, page = "liquipedia", single_file(LIQUIPEDIA_FILES[hero["id"]], LIQUIPEDIA)
        if not page:
            missing.append(hero["id"])
            continue
        chosen[hero["id"]] = {
            "hero": hero["name"],
            "kind": kind,
            "wikiFile": file_name(page),
            "customCandidates": [name for _, name, _ in options],
            "page": page,
        }
    return chosen, missing


def png_size(data):
    if not data.startswith(PNG_SIGNATURE) or data[12:16] != b"IHDR":
        raise ValueError("not a PNG")
    return struct.unpack(">II", data[16:24])


def download(hero_id, entry, previous):
    info = entry.pop("page")["imageinfo"][0]
    source = info["url"]
    url = download_url(source)
    path = f"{ICON_DIR}/{hero_id}.png"
    target = WEBSITE / path
    prior = previous.get(hero_id)
    if (prior and prior.get("source") == source and target.is_file()
            and hashlib.sha256(target.read_bytes()).hexdigest() == prior.get("sha256")):
        data = target.read_bytes()
    else:
        mime, data = get(url)
        if mime != "image/png":
            raise ValueError(f"{source} returned {mime}")
        # The CDN can serve a recompressed copy, so the bytes may not match the Wiki's SHA-1.
        png_size(data)
        temporary = target.with_suffix(".png.tmp")
        temporary.write_bytes(data)
        temporary.replace(target)
    width, height = png_size(data)
    if (width, height) != (info["width"], info["height"]):
        raise ValueError(f"{source}: unexpected image size {width}x{height}")
    entry.update(path=path, source=source, sha256=hashlib.sha256(data).hexdigest(),
                 width=width, height=height)
    return hero_id, entry


def write_text(target, text):
    temporary = target.with_name(target.name + ".tmp")
    temporary.write_text(text, encoding="utf-8")
    temporary.replace(target)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--workers", type=int, default=8, help="Maximum parallel downloads")
    args = parser.parse_args()

    catalog = (WEBSITE / "heroes.js").read_text(encoding="utf-8")
    heroes = json.JSONDecoder().raw_decode(catalog.split("window.AEGIS_HEROES = ", 1)[1])[0]
    (WEBSITE / ICON_DIR).mkdir(parents=True, exist_ok=True)
    manifest_path = WEBSITE / MANIFEST
    previous = json.loads(manifest_path.read_text())["icons"] if manifest_path.is_file() else {}

    chosen, missing = choose_icons(heroes, category_files(CUSTOM_CATEGORY), category_files(STANDARD_CATEGORY))
    with ThreadPoolExecutor(max_workers=args.workers) as pool:
        icons = dict(pool.map(lambda item: download(*item, previous), chosen.items()))
    icons = {hero["id"]: icons[hero["id"]] for hero in heroes if hero["id"] in icons}

    manifest = {
        "sources": {"custom": f"{WIKI}/wiki/{CUSTOM_CATEGORY}", "standard": f"{WIKI}/wiki/{STANDARD_CATEGORY}",
                    "liquipedia": {hero_id: f"{LIQUIPEDIA}/{title.replace(' ', '_')}"
                                   for hero_id, title in LIQUIPEDIA_FILES.items()}},
        "missing": missing,
        "icons": icons,
    }
    write_text(manifest_path, json.dumps(manifest, indent=2, ensure_ascii=False) + "\n")
    paths = {hero_id: entry["path"] for hero_id, entry in icons.items()}
    write_text(WEB_MODULE,
               "// AUTO-GENERATED by scripts/download-hero-icons.py. Do not edit by hand.\n"
               "// Hero id -> local minimap icon. Heroes without an icon are absent and use the initials fallback.\n"
               f"window.AEGIS_HERO_ICONS = {json.dumps(paths, indent=1)};\n")

    # Mirror the icons into the APK assets and drop files no hero references any more.
    ANDROID_DIR.mkdir(parents=True, exist_ok=True)
    wanted = {f"{hero_id}.png" for hero_id in icons}
    for directory in (WEBSITE / ICON_DIR, ANDROID_DIR):
        for stale in directory.glob("*.png"):
            if stale.name not in wanted:
                stale.unlink()
                print(f"Removed unreferenced {stale.relative_to(ROOT)}")
    for name in sorted(wanted):
        shutil.copyfile(WEBSITE / ICON_DIR / name, ANDROID_DIR / name)

    kinds = {kind: sum(entry["kind"] == kind for entry in icons.values())
             for kind in ("custom", "standard", "file", "liquipedia")}
    print(f"Mapped {len(icons)}/{len(heroes)} heroes: {kinds['custom']} custom, {kinds['standard']} standard, "
          f"{kinds['file']} uncategorized standard files, {kinds['liquipedia']} from Liquipedia. "
          f"No icon: {', '.join(missing) or 'none'}")


if __name__ == "__main__":
    main()
