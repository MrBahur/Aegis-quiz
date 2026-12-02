# Refresh Dota voice assets

The importer reads the rendered [Dota Plus chat wheel page](https://dota2.fandom.com/wiki/Chat_Wheel/Dota_Plus), downloads new or changed MP3s, and regenerates the manifests used by the web and Android hosts. It requires Python 3, Node.js for catalog regeneration, and internet access. The importer uses the Python standard library.

## Add newly listed sounds

From the repository root, regenerate the web catalog if the Kotlin quiz catalog changed, then run the importer.

```sh
node website/scripts/build-catalog.mjs
python3 scripts/download-voice-audio.py
```

The default run fetches the latest Wiki pages. It reuses local clips when the source URL and recorded SHA-256 match. Use `--workers 4` to reduce parallel requests or `--cache-dir /tmp/aegis-voice-wiki` to replay a saved set of Wiki responses. For future updates, omit `--cache-dir` or point it at a fresh directory so newly published sounds are included.

## Verify

```sh
node website/scripts/verify-voice-audio.mjs
node website/scripts/verify-voice-audio.mjs --base-url https://mrbahur.github.io/Aegis-quiz/
```

The first command runs offline. It confirms that every catalog quote has a manifest entry with the same text, and that every referenced MP3 exists, matches its SHA-256 and starts with valid MPEG Layer III frames. The second also downloads each quiz clip and checks for HTTP 200, an `audio/mpeg` content type and identical bytes. The deploy workflow runs both.

A quote only gets a clip when its normalized text exactly matches a Wiki transcript for that hero, so catalog lines must be verbatim Wiki transcripts. Kez and Ringmaster have no recordings on the Fandom Wiki, so their lines use the spoken fallback. The verifier allows only those two heroes to have no clip.

## Review and publish

- [`dota-plus/manifest.json`](../website/assets/audio/dota-plus/manifest.json) records each Wiki player’s transcript, source URL, local MP3 path, and SHA-256. Persona and Arcana variants can share a transcript.
- [`quiz-voices.json`](../website/assets/audio/quiz-voices.json) maps existing quiz quote IDs and text to matching files. It checks the chat wheel first and then the corresponding hero’s responses. Unmatched questions use the spoken fallback.
- Review the generated manifest changes, spot-check new clips against their Wiki players, and commit both manifests with the MP3s they reference. The GitHub Pages workflow publishes `website/` after the changes land on `main`. Android streams those published files.

# Refresh hero minimap icons

`download-hero-icons.py` gives every catalog hero a local minimap icon. It uses the Python standard library and needs internet access.

```sh
python3 scripts/download-hero-icons.py
node website/scripts/verify-hero-icons.mjs --online
```

For each hero in `website/heroes.js`, the importer picks the first match:

1. **Custom icon:** a file in [Category:Custom hero minimap icons](https://dota2.fandom.com/wiki/Category:Custom_hero_minimap_icons) named `<Item> <Hero> minimap icon.png`. When a hero has several, the importer takes the main style over an `Alt` style, then the first by name (for Pudge, *Feast of Abscession* rather than *The Toy Butcher*).
2. **Standard icon:** `<Hero> minimap icon.png` in [Category:Hero minimap icons](https://dota2.fandom.com/wiki/Category:Hero_minimap_icons).
3. **Uncategorized standard file:** the same file name outside the category. Newer heroes (Kez and Muerta) are only found this way. A file that redirects to another image is ignored.
4. **Liquipedia:** a file listed in `LIQUIPEDIA_FILES`, used only when steps 1–3 find nothing. Ringmaster's Dota 2 Wiki file redirects to the generic "Unknown icon", so Ringmaster uses [Ringmaster mapicon dota2 gameasset.png](https://liquipedia.net/commons/File:Ringmaster_mapicon_dota2_gameasset.png). Liquipedia's API requires gzip, which the importer sends. Liquipedia content is licensed CC BY-SA 3.0, and the website footer credits it.

A hero that none of these sources covers gets no icon, and the UI shows its initials.

The importer writes:

- `website/assets/images/hero-minimap-icons/<hero id>.png`, the icons. It requests `format=original` because the CDN otherwise converts images to WebP.
- [`manifest.json`](../website/assets/images/hero-minimap-icons/manifest.json) in the same folder, which records each hero's icon type (`custom`, `standard`, `file` or `liquipedia`), Wiki file, every custom candidate, source URL, size and SHA-256, plus the heroes without an icon.
- `website/hero-icons.js`, the hero id → path map the web edition loads.
- `app/src/main/assets/hero-minimap-icons/`, identical copies bundled in the APK. The Android UI and the LAN browser client therefore show icons without internet access.

The Wiki CDN can serve a recompressed copy of a file, so the importer checks that each download is a PNG with the Wiki's dimensions, not that it matches the Wiki's SHA-1.

`verify-hero-icons.mjs` runs offline by default. It checks that every catalog hero has an icon, that each file exists, is non-empty, matches its SHA-256 and decodes as a PNG (chunk CRCs and image data size), that the Android copies and `hero-icons.js` match the manifest, and that heroes with custom candidates use the preferred one. `--online` also re-reads the custom category and fails if a catalog hero there doesn't use a custom icon. It also fails if the Dota 2 Wiki gains a real icon for a hero that uses a Liquipedia one, so the importer can switch to it. `--base-url URL` downloads each icon from a deployed site. Both the website and APK workflows run the offline check.
