# Dabula VPN for Android

Open-source, mobile-first Material 3 Android VPN client powered by the Dabula / Nebula `dabula.aar` Go core (`org.dabula.vpn`).

- **Go Core / Mesh Gateway Branch:** [nikgrebnev/nebula (dabula/v1.12)](https://github.com/nikgrebnev/nebula/tree/dabula/v1.12)
- **Download APK:** [Latest GitHub Release](https://github.com/nikgrebnev/dabula-android/releases/latest)

## Features

- **Material 3 UI (DayNight, EN + RU):** Clean native Android interface with automatic light/dark themes and full English & Russian localization.
- **Multi-Network Mesh Mux (up to 8 networks):** Run up to 8 simultaneous Nebula overlay networks over a single Android `VpnService` TUN interface, with quick network switching and management.
- **1-Tap Exit Switching, Strict Manual Pin & Exit Groups:** Switch active exit gateways in one tap, strictly pin a chosen exit, or configure Exit Groups (auto-failover subsets that keep selected relays active and ordered).
- **Live Relay Hop & RTT Visibility:** Inspect direct vs. relayed paths (`Direct`, `via <relay>`, multi-hop chains), packet loss, and live latency per exit directly in the home list and hero card.
- **Unified Per-App Routing & Whitelist Mode (Android 8+ / 10+):** Route all apps, exclude selected apps, or use Whitelist mode (selected apps only), plus assign per-app exit rules applied live via `Node.setAppExitRules` without reconnecting the VPN. The VPN app itself is always excluded from TUN capture to keep loopback UI and underlay sockets isolated.
- **Smart QR, Deep-Link & Share Provisioning (Zero Play Services):** Scan `dabula1:...` provisioning QR codes via CameraX + ZXing (zero Google Play Services / MLKit / Firebase), open `dabula://` deep links, share profiles/files via Android Share (`ACTION_SEND`), or paste profiles manually. Supports smart replacement by TLV RootCA/Issuer matching and encrypts stored profiles on-device using Android Keystore (`EncryptedSharedPreferences`).
- **Verified In-App Updater:** Check for new GitHub Releases directly inside the app with HTTPS-only downloads, SHA-256 checksum verification, `longVersionCode` anti-downgrade checks, and signing-certificate pinning.
- **Live Control Plane Config Sync:** Receive signed configuration updates and in-mesh certificate renewals automatically with Ed25519 signature verification, Dead Man's Switch automatic rollback on connectivity loss, and an optional manual-confirm toggle before applying updates.
- **Split-DNS (`*.mesh`) & Per-Domain Routing:** Optional local tunnel DNS resolution for `*.mesh` domains alongside per-domain and exit-group routing rules in the routing UI.
- **Relayed Path-Probe Failover (`dabula.aar`):** Improved relayed path-probe failover reliability bundled in the embedded Go core.
- **Observability & Diagnostics:** Live Traffic Stats & throughput chart, built-in gVisor Exit Load Test (multi-exit & sustained throughput benchmarks with external IP verification), Mesh Map (`http://127.0.0.1:4280/map`), Live Logs viewer, and loopback Advanced Web Panel (`http://127.0.0.1:4288`).
- **Quick Settings Tile & Battery-Aware Polling:** Toggle the VPN and inspect the active exit from Android Quick Settings, with roaming-aware underlying network selection and battery-friendly status polling.

## Requirements

- Android 8.0+ (API 26; per-app multi-exit rules require Android 10+ / API 29)
- JDK 17+ (build verified with Zulu JDK 21) & Android SDK (Compile SDK 35)
- Go 1.24+ & `gomobile` (only when rebuilding `app/libs/dabula.aar` from source)

## Building from Source

1. Clone the companion Dabula / Nebula Go core repository alongside `dabula-android` and build `app/libs/dabula.aar`:

```bash
git clone -b dabula/v1.12 https://github.com/nikgrebnev/nebula.git ../nebula-upstream-work
./scripts/sync-aar.sh
```

2. Build the debug APK (`dabula.apk` at repo root) and run unit tests + Android Lint:

```bash
./gradlew assembleDebug testDebugUnitTest lintDebug
```

3. For signed release builds (`./gradlew assembleRelease`), configure signing via environment variables or the gitignored `local.properties` file:

```properties
DABULA_KEYSTORE_PATH=/path/to/release.jks
DABULA_KEYSTORE_PASSWORD=...
DABULA_KEY_ALIAS=...
DABULA_KEY_PASSWORD=...
```

## Security & Privacy

- **Zero Telemetry / Zero Proprietary SDKs:** No analytics, crash reporters, ads, Google Play Services, MLKit, or Firebase.
- **Encrypted Local Storage:** Provisioned network configs and keys are stored exclusively on-device in `EncryptedSharedPreferences` backed by Android Keystore.
- **Strict Loopback Isolation:** `network_security_config.xml` and the embedded `WebViewClient` host allowlist permit `127.0.0.1` loopback traffic only.
- **Reproducible `-trimpath` Native Core:** The embedded Go core (`libgojni.so`) is built with `-trimpath` so local build paths are not leaked into release binaries.
