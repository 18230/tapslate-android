<p align="center"><img src="website/public/assets/logo.svg" width="88" alt="Tapslate"></p>

<h1 align="center">Tapslate</h1>
<p align="center">Tap once. Read any screen.<br>AI screen translator for Android.</p>
<p align="center"><a href="https://tapslate.geekicool.com">Website</a> · <a href="https://github.com/18230/tapslate-android/releases/latest">Download</a></p>

Tap the floating bubble and Tapslate translates everything on screen, drawing the translation right over the original text.

- **Context-aware**: the whole screen goes to the AI in one request, so text is translated with its context.
- **Accurate**: on-device OCR (PaddleOCR) for 30+ writing systems; names, numbers and links are kept.
- **35 target languages**; app interface in 17 languages.
- **Private**: screenshots stay on the phone; only recognized text is sent.

## Use

1. In Settings, enter an OpenAI-compatible endpoint, API key and model, and pick a target language.
2. Turn on the floating bubble and grant *display over other apps* and *screen capture*.
3. Tap the bubble in any app. Hold to see the original; tap ×, the bubble or Back to close.

## Build

Requires JDK 17+, Android SDK (compileSdk 36), Gradle 9. Min Android 8.0 (API 26).

```sh
gradle :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Release signing reads `~/.screentranslator/keystore.properties` (outside the repo). Release builds ship no endpoint or key.

## Code map

- `translate/llm/` — OCR, layout grouping, LLM client, overlay renderer
- `website/` — the landing page and its Cloudflare Worker
