# Building from Source

This guide covers building the Go mobile core (`dabula.aar`), running unit tests and Android Lint, producing signed release APKs, and verifying the zero-Google-Play-Services build contract.

---

## 1. Prerequisites

| Tool | Version / Configuration | Notes |
| --- | --- | --- |
| **JDK** | JDK 17+ (verified with **Zulu JDK 21**) | Set `JAVA_HOME` (`compileOptions` / `kotlinOptions` target JVM 17). |
| **Android SDK** | Compile/Target SDK **35**, Min SDK **26** | Set `ANDROID_HOME` (e.g. `$HOME/Library/Android/sdk`). |
| **Android NDK** | Installed under `$ANDROID_HOME/ndk/<version>` | Required only when rebuilding `dabula.aar`; `build-aar.sh` auto-selects the latest installed NDK if `ANDROID_NDK_HOME` is unset. |
| **Go & `gomobile`** | **Go 1.24+** and `golang.org/x/mobile/cmd/gomobile` | Required only when rebuilding `app/libs/dabula.aar` from `nikgrebnev/nebula`. |

---

## 2. Syncing the Go Mobile Core (`./scripts/sync-aar.sh`)

`dabula-android` embeds the Dabula / Nebula Go engine (`app/libs/dabula.aar`), built from the companion `nikgrebnev/nebula` repository (`dabula/v1.12` branch):

```sh
git clone -b dabula/v1.12 https://github.com/nikgrebnev/nebula.git ../nebula-upstream-work
./scripts/sync-aar.sh
```

If your Nebula checkout lives in another directory, pass `NEBULA_DIR`:

```sh
NEBULA_DIR=/path/to/nebula ./scripts/sync-aar.sh
```

### What `scripts/sync-aar.sh` and `mobile/build-aar.sh` Do

1. Invokes `../nebula-upstream-work/mobile/build-aar.sh --out app/libs/dabula.aar`.
2. Stages the Go source in a temporary directory without `.git` so `gomobile` does not leak local workspace paths into Go `BuildInfo`.
3. Runs `gomobile bind` with:
   - `-trimpath -ldflags="-s -w"` (reproducible stripped binary without local paths)
   - `-target=android/arm64` (`arm64-v8a`)
   - `-androidapi=26` (Android 8.0+)
   - `-javapkg=org.dabula.vpn.core`

---

## 3. Running Tests & Building Debug / Release APKs

All Gradle tasks run from the `dabula-android` repository root:

```sh
# Unit tests + Debug APK + Release APK
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
```

You can also run Android Lint:

```sh
./gradlew lintDebug
```

- **Debug APK output:** `app/build/outputs/apk/debug/app-debug.apk` and automatically copied to **`dabula.apk`** at the repository root by the `copyDebugApk` task.
- **Release APK output:** `app/build/outputs/apk/release/app-release.apk` (with R8 minification `isMinifyEnabled = true` and `isShrinkResources = true` enabled).

---

## 4. Configuring Release Signing (`local.properties`)

`app/build.gradle.kts` resolves release signing credentials from **gitignored `local.properties`** first, falling back to environment variables:

```properties
DABULA_KEYSTORE_PATH=/path/to/release.jks
DABULA_KEYSTORE_PASSWORD=your-store-password
DABULA_KEY_ALIAS=dabula
DABULA_KEY_PASSWORD=your-key-password
```

> [!CAUTION]
> **Never commit** keystores, passwords, or `local.properties` to git. Notice also that the in-app self-updater (`UpdateChecker.verifyApkSigningCerts`) pins future updates to the signing certificate of the installed APK—always sign official releases with the same release key.

If no signing properties are configured, `./gradlew :app:assembleRelease` still compiles an unsigned release APK.

---

## 5. Verifying Zero Play Services / MLKit / Firebase

Dabula VPN guarantees zero proprietary Google SDKs or telemetry:

1. **Dependencies (`app/build.gradle.kts`):** Only AndroidX (`core-ktx`, `appcompat`, `material`, `constraintlayout`, `fragment-ktx`, `recyclerview`, `lifecycle-runtime-ktx`, `webkit`, `security-crypto`), CameraX (`camera-core`, `camera-camera2`, `camera-lifecycle`, `camera-view`), `com.google.zxing:core` (pure-Java QR decoding), `kotlinx-coroutines-android`, and `app/libs/dabula.aar`.
2. **Verify resolved dependency graph:**

   ```sh
   ./gradlew :app:dependencies --configuration releaseRuntimeClasspath \
     | grep -iE "play-services|gms|firebase|mlkit|crashlytics|analytics" || echo "Clean: zero Play Services / Firebase / MLKit"
   ```

3. **Manifest & network checks (`app/src/main/AndroidManifest.xml`):**
   - `android:allowBackup="false"`
   - `android:usesCleartextTraffic="false"` with `network_security_config.xml` permitting loopback `127.0.0.1` only.
   - No `com.google.android.gms.*` metadata or permissions.
