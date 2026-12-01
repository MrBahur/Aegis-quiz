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
