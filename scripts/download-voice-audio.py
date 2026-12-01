#!/usr/bin/env python3
"""Import the Wiki's rendered audio players and their adjacent transcripts."""

import argparse
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor
import hashlib
from html.parser import HTMLParser
import json
from pathlib import Path
import re
from time import sleep
from urllib.parse import quote, unquote, urlencode, urlsplit
from urllib.request import Request, urlopen

WEBSITE = Path(__file__).resolve().parents[1] / "website"
WIKI = "https://dota2.fandom.com"
CHAT_WHEEL = "Chat_Wheel/Dota_Plus"
WHEEL_MANIFEST = "assets/audio/dota-plus/manifest.json"
QUIZ_MANIFEST = "assets/audio/quiz-voices.json"
ROW = re.compile(r"<tr\b[^>]*>(.*?)</tr>", re.S)
ITEM = re.compile(r"<li\b[^>]*>(.*?)</li>", re.S)
PLAYER = re.compile(
    r'<audio\b[^>]*>\s*<source\b[^>]*\bsrc="([^"]+)"[^>]*>.*?</audio>'
    r'\s*<a\b[^>]*class="ext-audiobutton"[^>]*>.*?</a>\s*</span>',
    re.S,
)


class VisibleText(HTMLParser):
    def __init__(self, markup):
        super().__init__()
        self.parts = []
        self.feed(markup)
        self.close()

    def handle_data(self, data):
        self.parts.append(data)

    @property
    def text(self):
        return " ".join("".join(self.parts).split())


def player_lines(markup):
    for item in ITEM.findall(markup):
        parts = PLAYER.split(item)
        pending = []
        for source, transcript in zip(parts[1::2], parts[2::2]):
            pending.append(VisibleText(source).text)
            text = VisibleText(transcript).text
            if text:
                # Persona and Arcana variants can share one trailing transcript.
                for url in pending:
                    yield url, text
                pending.clear()


def get(url):
    for attempt in range(3):
        try:
            request = Request(url, headers={"User-Agent": "AegisQuizAssetImporter/1.0"})
            with urlopen(request, timeout=25) as response:
                return response.headers.get_content_type(), response.read()
        except OSError:
            if attempt == 2:
                raise
            sleep(2 ** attempt)


def wiki_page(page, cache_dir):
    params = urlencode({"action": "parse", "page": page, "prop": "text|revid",
                        "redirects": "1", "format": "json"})
    cached = cache_dir / (quote(page, safe="") + ".json") if cache_dir else None
    data = cached.read_bytes() if cached and cached.exists() else get(f"{WIKI}/api.php?{params}")[1]
    result = json.loads(data)
    if cached and not cached.exists():
        cached.write_bytes(data)
    if result.get("error", {}).get("code") == "missingtitle":
        return "", None
    parsed = result["parse"]
    return parsed["text"]["*"], parsed["revid"]


def asset_path(source, directory):
    url = urlsplit(source)
    match = re.fullmatch(r"/dota2_gamepedia/images/[0-9a-f]/[0-9a-f]{2}/([^/]+\.mp3)/revision/latest",
                         url.path, re.I)
    if url.scheme != "https" or url.hostname != "static.wikia.nocookie.net" or not match:
        raise ValueError(f"Unexpected audio URL: {source}")
    return f"assets/audio/{directory}/{quote(unquote(match[1]), safe='-_.')}"


def chat_wheel_entries(markup):
    heading = re.search(r'<span class="mw-headline" id="Sounds"', markup)
    if not heading:
        raise ValueError("Wiki page is missing its Sounds section")
    entries = []
    for html, category in ((markup[:heading.start()], "Hero lines"), (markup[heading.start():], "Sounds")):
        hero = None
        for row in ROW.findall(html):
            if category == "Hero lines":
                hero_cell = re.match(r'\s*<td rowspan="\d+">(.*?)</td>', row, re.S)
                if hero_cell:
                    names = re.findall(r'<a\b[^>]*href="/wiki/[^"]+"[^>]*>([^<>]+)</a>', hero_cell[1])
                    hero = VisibleText(names[-1]).text if names else None
            for source, text in player_lines(row):
                if not text or (category == "Hero lines" and not hero):
                    raise ValueError(f"Missing Wiki transcript or hero for {source}")
                entries.append({"category": category, "hero": hero, "text": text,
                                "path": asset_path(source, "dota-plus"), "source": source})
    if not entries or len(entries) != len(re.findall(r"<audio\b", markup)):
        raise ValueError("Some Wiki audio players were not mapped")
    return entries


def download_assets(entries, workers, previous):
    sources = {}
    for entry in entries:
        path, source = entry["path"], entry["source"]
        if sources.setdefault(path, source) != source:
            raise ValueError(f"Different Wiki sources use the same local path: {path}")

    def download(pair):
        path, source = pair
        target = WEBSITE / unquote(path)
        target.parent.mkdir(parents=True, exist_ok=True)
        prior = previous.get(path)
        if prior and prior["source"] == source and target.is_file():
            digest = hashlib.sha256(target.read_bytes()).hexdigest()
            if digest == prior["sha256"]:
                return path, digest

        mime, data = get(source)
        if mime != "audio/mpeg":
            raise ValueError(f"{source} returned {mime}")
        if len(data) < 1024 or not (data.startswith(b"ID3") or data[0] == 0xFF):
            raise ValueError(f"Invalid MP3: {source}")
        temporary = target.with_suffix(".mp3.tmp")
        temporary.write_bytes(data)
        temporary.replace(target)
        return path, hashlib.sha256(data).hexdigest()

    with ThreadPoolExecutor(max_workers=workers) as pool:
        hashes = dict(pool.map(download, sources.items()))
    for entry in entries:
        entry["sha256"] = hashes[entry["path"]]
    print(f"Verified {len(sources)} unique MP3 files for {len(entries)} entries", flush=True)


def normalized(text):
    return " ".join(re.findall(r"\w+", text.casefold().replace("'", "").replace("’", "")))


def quiz_entries(wheel_entries, cache_dir, workers):
    catalog = (WEBSITE / "heroes.js").read_text()
    heroes = json.JSONDecoder().raw_decode(catalog.split("window.AEGIS_HEROES = ", 1)[1])[0]
    wheel_by_hero = defaultdict(dict)
    for entry in wheel_entries:
        if entry["hero"]:
            wheel_by_hero[normalized(entry["hero"])].setdefault(normalized(entry["text"]), entry)

    def resolve_hero(hero):
        wheel = wheel_by_hero[normalized(hero["name"])]
        page = hero["name"].replace(" ", "_") + "/Responses"
        markup, revision = wiki_page(page, cache_dir)
        responses = {}
        for source, text in player_lines(markup):
            responses.setdefault(normalized(text), (source, text))

        resolved = {}
        for index, text in enumerate(hero["lines"], 1):
            key = normalized(text)
            if key in wheel:
                entry = wheel[key].copy()
                entry.update(sourcePage=CHAT_WHEEL)
            elif key in responses:
                source, transcript = responses[key]
                entry = {"text": transcript, "path": asset_path(source, "hero-responses"),
                         "source": source, "sourcePage": page, "revision": revision}
            else:
                continue
            entry["quote"] = text
            resolved[f'{hero["id"]}_{index}'] = entry
        return resolved

    entries = {}
    with ThreadPoolExecutor(max_workers=workers) as pool:
        for resolved in pool.map(resolve_hero, heroes):
            entries.update(resolved)
    return entries


def read_json(path, default):
    target = WEBSITE / path
    return json.loads(target.read_text(encoding="utf-8")) if target.is_file() else default


def write_json(path, value):
    target = WEBSITE / path
    temporary = target.with_suffix(".json.tmp")
    temporary.write_text(json.dumps(value, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    temporary.replace(target)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache-dir", type=Path, help="Reuse downloaded Wiki API responses")
    parser.add_argument("--workers", type=int, default=12, help="Maximum parallel requests")
    args = parser.parse_args()
    if args.cache_dir:
        args.cache_dir.mkdir(parents=True, exist_ok=True)

    markup, revision = wiki_page(CHAT_WHEEL, args.cache_dir)
    entries = chat_wheel_entries(markup)
    previous_wheel = read_json(WHEEL_MANIFEST, {}).get("entries", [])
    download_assets(entries, args.workers, {entry["path"]: entry for entry in previous_wheel})
    write_json(WHEEL_MANIFEST,
               {"source": f"{WIKI}/wiki/{CHAT_WHEEL}", "revision": revision, "entries": entries})

    quiz = quiz_entries(entries, args.cache_dir, args.workers)
    previous_quiz = read_json(QUIZ_MANIFEST, {}).values()
    verified = {entry["path"]: entry for entry in [*previous_quiz, *entries]}
    download_assets(quiz.values(), args.workers, verified)
    write_json(QUIZ_MANIFEST, quiz)
    print(f"Mapped {len(quiz)} quiz quotes")


if __name__ == "__main__":
    main()
