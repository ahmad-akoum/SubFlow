# SubFlow V1.0.0

SubFlow translates compatible Android playback into floating English subtitles, including at zero media volume. Brazilian Portuguese uses Parakeet PT-BR and OptimaMT. After the first model download, translation runs on the phone without a connection or account.

- Start one capture session for compatible playback and stop from the app or notification. Entire-screen capture and supported single-app capture are available.
- Keep one to five rolling subtitles visible through pauses. The default is three. Move the overlay and adjust its font size and opacity.
- The Brazilian Portuguese pack downloads about 788 MB and verifies its files before use. Other listed languages use the experimental Whisper model. Arabic is disabled.

The ARM64 APK requires Android 10 or later. Single-app capture requires Android 14 or later and system support. The signed APK passed a native ARM64 smoke test on a OnePlus 7T Pro running Android 12, including muted offline playback, rolling English subtitles and cleanup after Stop. Earlier playback testing covered the OnePlus Nord CE 3 5G on Android 15. Some apps restrict audio capture. Music and overlapping speech can reduce accuracy. Names, numbers and negation can be wrong, and some speech may produce no subtitle.

The [V1.0.0 release](https://github.com/ahmad-akoum/SubFlow/releases/tag/v1.0.0) includes the production-signed `SubFlow-v1.0.0-android-arm64.apk` and `SHA256SUMS.txt`. [Installation](../README.md#install-and-start-translating) · [Model pack details](MODELS.md)
