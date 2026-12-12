# Screen & Voice Translator — Android native MVP

This repository is an Android Studio/Kotlin starter implementation, not a claim of universal real-time translation. It implements a user-consented screen-capture session, movable overlay, tap-to-scan OCR (ML Kit Latin recognizer), and on-device translation (ML Kit Translate). Translation language availability is the ML Kit list returned at runtime; it is not every global language. Model downloads require connectivity the first time. Auto-detect currently falls back to English as the OCR/translation source: it is explicitly not automatic language identification.

## Architecture

- `MainActivity`: language selection and display controls; requests Android's special overlay permission and MediaProjection consent.
- `OverlayService`: foreground service owns the MediaProjection, virtual display, ImageReader and window. It only captures after an explicit overlay tap; OCR and translation are asynchronous. Long-press the panel to stop the service.
- `data/Translator`: wraps ML Kit's on-device translation and model download lifecycle.
- `activity_main.xml` / `overlay_translation.xml`: Material 3 settings dashboard and readable floating text panel.
- `CapturePermissionActivity`: reserved placeholder.

## Build

Open this folder in Android Studio (JDK 17, Android Gradle Plugin 8.7.3), allow Gradle sync, and run on a physical Android device. Grant “display over other apps,” then tap **Enable floating translator** and approve Android's screen-sharing prompt. Re-tap after granting overlay access if prompted. Stop by long-pressing the panel or force-stopping the app.

## Important platform and product limitations

1. Android cannot silently capture arbitrary apps: MediaProjection requires prominent user consent, and a fresh consent is normally required per session. Apps may mark windows secure (`FLAG_SECURE`) or DRM-protected, in which case screenshots can be blank. The capture prompt may also expose the overlay itself in some OS/device configurations.
2. This MVP uses the Latin-script OCR model. Production needs script-aware OCR selection (Chinese, Devanagari, Japanese, Korean, etc.), crop/region UI, frame throttling, deduplication, and language identification; rescanning every frame is intentionally avoided for battery and privacy.
3. The “Microphone subtitles” switch only explains/request-permission scaffolding; it does not start STT/TTS. Android's built-in `SpeechRecognizer` can recognize microphone audio where supported, but not arbitrary app playback. Capturing playback audio needs Android 10+ `AudioPlaybackCapture` with a separate MediaProjection authorization, and only source apps that permit capture (`allowAudioPlaybackCapture`) are eligible. DRM/system-excluded audio cannot be captured. Real-time Whisper/DeepL services require an authenticated backend, streaming transport, privacy disclosures, and API keys kept server-side. TTS can use Android `TextToSpeech` once an STT/translation pipeline is implemented.
4. ML Kit supports a finite set of language pairs and offline model downloads; “all global languages” is not technically supportable by this local-only implementation. For broader coverage, use a licensed cloud translation/STT API behind a backend, with explicit consent and cost/privacy controls.
5. This is a demonstrator scaffold, not production-certified code. Test lifecycle behavior and OEM restrictions across target Android versions. For production, migrate legacy `startActivityForResult` to Activity Result APIs, add runtime notification permission UX, persistent user preferences, service stop action, robust projection callback handling, secure logging policy, accessibility review, localization, and automated UI/device tests.

## Permissions declared

`SYSTEM_ALERT_WINDOW` is special access granted in Settings; `FOREGROUND_SERVICE` and `FOREGROUND_SERVICE_MEDIA_PROJECTION` support the foreground capture service; `RECORD_AUDIO` is declared for future mic STT; `POST_NOTIFICATIONS` is declared for Android 13+ notification UX. The app does not request Accessibility Service permission because OCR is implemented through explicit MediaProjection capture, not accessibility scraping.
