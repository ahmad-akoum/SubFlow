# SubFlow — Offline Live Subtitle Translator for Android

SubFlow translates compatible Android playback into floating English subtitles. It was built to follow Brazilian Portuguese videos and livestreams, including when media volume is zero.

Once the model pack is installed, speech recognition and translation run on the phone. No account or subscription is required. The overlay keeps the three latest subtitles by default. You can show one to five, drag the overlay, and adjust text size and background opacity.

<img src="docs/public-screenshots/controls-light.png" alt="SubFlow in light mode with the Brazilian Portuguese model ready" width="290"> <img src="docs/public-screenshots/controls-dark.png" alt="SubFlow in dark mode with subtitle appearance controls" width="290">

## Install and start translating

Download the signed ARM64 APK and `SHA256SUMS.txt` from the [SubFlow V1.0.0 release](https://github.com/ahmad-akoum/SubFlow/releases/tag/v1.0.0). Compare the APK's SHA-256 hash with the checksum before installing. Android may ask you to allow installs from the browser or file manager you used. You can turn that permission back off after installing.

1. Use an ARM64 phone running Android 10 or later. Allow at least 1 GB of free storage for the APK and Brazilian Portuguese model pack.
2. Open SubFlow and download the model for your selected language. Brazilian Portuguese uses 787.7 MB. The experimental Whisper pack uses 60.6 MB, including the shared voice detector.
3. Allow the floating overlay, audio capture and notifications when prompted. The notification gives you a way to stop translation from outside SubFlow.
4. Choose **Entire screen**, or **Single app** on Android 14 or later where available. Tap **Start translation** and approve Android's capture prompt. SubFlow uses this grant to capture playback audio.
5. Open a compatible player. Read the English overlay and stop the session from SubFlow or its notification when finished.

## Languages and limitations

| Source | Status |
| --- | --- |
| Brazilian Portuguese | Primary language, with a dedicated Parakeet and OptimaMT pipeline |
| European Portuguese, Spanish, French and German | Small replay samples tested with Whisper Base. Results vary and may change meaning. |
| Auto detect and other listed languages | Experimental. Output may include source-language fragments or unrelated text. |
| Arabic | Disabled in the language picker. Auto detect drops segments identified as Arabic. |

Android lets audio-producing apps restrict playback capture. Some players, protected streams and calls may produce no captions. Background music and overlapping voices can cause missed speech, repetitions or misleading captions. Names, numbers and negation can change in translation. Use the overlay for general understanding where mistakes are acceptable.

The signed V1.0.0 APK passed a native ARM64 smoke test on a OnePlus 7T Pro running Android 12, including muted offline playback and rolling English subtitles. Earlier controlled testing used a OnePlus Nord CE 3 5G running Android 15. In one muted offline fixture run lasting 30 minutes and 20.9 seconds, a pre-release build produced 328 subtitle frames with zero decoder failures or queue evictions. Median latency was 5.21 seconds from speech onset or 1.89 seconds from its detected endpoint. On 16 held-out conversational excerpts per mix, fixed-window replay preserved 10 clear meanings, 7 with louder piano, and 9 with vocals. Performance and accuracy vary with the audio and hardware.

## Privacy and implementation

Initial model setup contacts the model publisher's download host over HTTPS. Capture uses Android playback PCM in memory. SubFlow does not send audio or subtitles to a server, store a transcript, or record the screen. The active subtitle history clears on stop.

Flutter and Dart provide the controls. Kotlin manages Android MediaProjection, audio capture, the foreground service and overlay. JNI and C++ connect the Whisper and Silero engines, while Sherpa-ONNX runs Parakeet and ONNX Runtime runs OptimaMT. Downloaded files are checked against pinned sizes and SHA-256 hashes before use.

[Build and signing guide](docs/BUILD.md) · [Model licensing and sources](docs/MODELS.md) · [Third-party notices](docs/THIRD-PARTY.md) · [V1.0.0 release notes](docs/RELEASE-NOTES.md)

## License

Ahmad Akoum licenses the developer-authored SubFlow source under Apache License 2.0. Model files and third-party software retain their upstream terms. [Apache License 2.0](LICENSE) · [NOTICE](NOTICE)
