# Build and sign the Android APK

Use Flutter 3.38.5, Dart 3.10, JDK 17, Android SDK 36, Build Tools 36.0.0, Platform-Tools, NDK 28.2.13676358 and Android SDK CMake 3.22.1. The repo uses its Gradle wrapper. The commands below run in PowerShell 7 from the project root.

```powershell
git clone --depth 1 --branch v1.9.6 https://github.com/ggml-org/whisper.cpp.git .work/whisper.cpp
git -C .work/whisper.cpp rev-parse HEAD
.\bench\Prepare-AndroidCascade.ps1
flutter pub get
flutter analyze
flutter test
flutter build apk --release --target-platform android-arm64
```

Check that the Whisper checkout matches `96ec4d9823e9d0211944172da35f9f29134af990`. Reuse that checkout when present. The preparation script verifies the Sherpa-ONNX AAR, ONNX Runtime AAR and SentencePiece source archive. For regular installs, models come from the app's download screen.

Run `android\gradlew.bat` from the Android directory with `-Ptarget-platform=android-arm64 :app:testDebugUnitTest :app:lintDebug :app:lintRelease`. If Android lint reports `PropertyEscape` on Windows, escape the drive-letter colons in Flutter's generated `android/local.properties`. The optional `bench/Prepare-FlutterEngine.ps1` can populate a local Maven cache for the pinned Flutter Android engine if the standard Maven endpoint stalls. Its output directory is the value of `SUBFLOW_FLUTTER_MAVEN` for that build.

## Owner-controlled signing

The release build creates an unsigned `build/app/outputs/flutter-apk/app-release.apk`. Use a dedicated owner-controlled release signing key stored outside this checkout, with an encrypted backup and credentials in the owner's password manager. Record the release certificate's SHA-256 fingerprint. Continue using that signing identity for compatible updates.

Use SDK Build Tools 36.0.0. The signing command prompts for credentials. Use the final output name only after signing succeeds.

```powershell
zipalign -P 16 -f 4 build/app/outputs/flutter-apk/app-release.apk SubFlow-aligned.apk
apksigner sign --ks $ReleaseKeystore --ks-key-alias $ReleaseKeyAlias --out SubFlow-v1.0.0-android-arm64.apk SubFlow-aligned.apk
apksigner verify --verbose --print-certs SubFlow-v1.0.0-android-arm64.apk
zipalign -c -P 16 4 SubFlow-v1.0.0-android-arm64.apk
$apkName = 'SubFlow-v1.0.0-android-arm64.apk'
$checksum = (Get-FileHash $apkName -Algorithm SHA256).Hash.ToLowerInvariant()
"$checksum  $apkName" | Set-Content -Encoding ascii SHA256SUMS.txt
```

On a spare ARM64 device or an isolated ARM64 virtual device, use the signed artifact to verify install, model download, model-ready state, muted playback subtitles and stop. Android upgrades a package only when its signing identity is compatible. The developer's current personal installation uses a debug signature. A production key produces a different identity. Android would reject such an update and uninstalling the personal app would remove its private settings and models. Leave that installation in place during release verification. [Android signing](https://developer.android.com/studio/publish/app-signing) · [16 KB page support](https://developer.android.com/guide/practices/page-sizes)
