**English** | **[Русский](README.ru.md)** | **[Docs Portal](https://nikgrebnev.github.io/dabula-android/)** | **[QR & Routing Constructor](https://nikgrebnev.github.io/dabula-android/constructor/)** | **[For LLMs (`llms.txt`)](llms.txt)** | **[Dabula Core](https://github.com/nikgrebnev/dabula)**

# Dabula VPN for Android

**Dabula VPN for Android** (`org.dabula.vpn`) is an open-source, zero-telemetry Material 3 Android VPN client powered by the **Dabula / Nebula** Go engine (`app/libs/dabula.aar`, built from [nikgrebnev/nebula (`dabula/v1.12`)](https://github.com/nikgrebnev/nebula/tree/dabula/v1.12) / [Dabula Core](https://github.com/nikgrebnev/dabula)). It runs on **Android 8.0+ (API 26)** on **ARM64 (`arm64-v8a`)** with **zero Google Play Services, MLKit, or Firebase**—delivering multi-network overlay muxing, live per-app custom exit routing, split-horizon `*.mesh` DNS, Ed25519-signed Control Plane sync, and cryptographic self-updates inside a single self-contained APK.

---

## Key Capabilities

- **Zero Proprietary SDKs & Encrypted Keystore Storage:** Pure AndroidX + CameraX + ZXing (`com.google.zxing:core`)—no Google Play Services, MLKit, Firebase, or analytics. All profiles, keys, and sync tokens live exclusively in `EncryptedSharedPreferences` backed by Android Keystore (`android:allowBackup="false"`, `FLAG_SECURE` on QR import).
- **Multi-Network Mesh Mux (Up to 8 Networks):** Run up to **8 concurrent Nebula networks** (`MultiNode`) over a single Android `VpnService` TUN interface (`100.64.250.2`), with 1-tap default network switching, roaming-aware underlay binding, and per-network failover.
- **Per-App Split Tunneling & Live Custom Exits (API 26+ / 29+):** Global **All apps**, **All except selected**, and **Selected only** (Whitelist) modes on Android 8.0+, plus live per-app custom network and exit-node rules via `ConnectivityManager` UID attribution (`Node.setAppRoutes` / `Node.setAppExitRules`) on **Android 10+ (API 29+)** with zero tunnel reconnect. `org.dabula.vpn` is always self-excluded from TUN capture.
- **1-Tap Exit Switching, Relay Telemetry & Exit Groups:** Pick **`Auto (Fastest)`**, strictly pin any exit gateway, or scope failover with **Exit Groups** (and synced network presets) while viewing live `Direct` vs. `via <relay>` paths, RTT (`ms`), and packet loss (`%`).
- **Local Mesh DNS (`100.64.250.53`) & Domain Routes:** Embedded split-horizon Mesh DNS intercepts port 53 inside the TUN to resolve `*.mesh` hostnames locally and evaluate synced or local domain rules (`Direct`, `Exit group`, `Exit IP`) without leaking queries.
- **Instant `dabula1:` QR & `dabula://` Provisioning:** Scan `dabula1:` QR codes offline via CameraX/ZXing (or pick a gallery screenshot), open `dabula://import?p=...` / `dabula://enroll?p=...` deep links, or send text via Android Share (`ACTION_SEND`). Smart Root CA / Issuer SHA-256 matching updates existing networks in place while preserving your app and domain rules.
- **Live Control Plane Sync & Cert Auto-Renewal:** Polls Ed25519-signed topology bundles, enforces a **45-second Dead Man's Switch** automatic rollback on connectivity loss, supports optional manual update approval, and silently renews Sub-CA phone certificates in-mesh (`onCertRenewed`).
- **gVisor Exit Load Test & Traffic Stats:** Benchmark single-exit, all-exit, or 30-second sustained throughput directly through the embedded gVisor stack with external `check_ip` verification, alongside SQLite traffic charts (`1m` / `15m` / `1h` live; `24h` / `7d` / `30d` history; top 15 apps).
- **Loopback-Hardened Mesh Map & VPN Panel (`WebView`):** Inspect the live network graph (`http://127.0.0.1:4280/map`) and `vpn_panel` (`http://127.0.0.1:4288`) inside `WebToolActivity`, locked strictly to `127.0.0.1` via `LoopbackUrlValidator` and `network_security_config.xml`.
- **In-App Language Switcher (`System / English / Русский`) & Quick Settings Tile:** Switch language across both native screens and embedded WebViews (`?lang=en` / `?lang=ru`), and toggle the tunnel or see the active exit (`On (<exit>)` on API 29+) from Android Quick Settings.
- **Verified GitHub Releases Self-Updater:** Checks `nikgrebnev/dabula-android` releases over HTTPS-only and enforces **SHA-256 checksum**, **`longVersionCode` anti-downgrade**, **signing-certificate pinning**, and **`org.dabula.vpn` package ID** verification before launching Android's installer.

---

## Visual Preview

| Home Screen & Exit Selector | Per-App Split & Custom Exits |
| --- | --- |
| [![Home Screen with Active Exit List](docs/assets/android-home-en.png)](docs/en/quickstart.md) | [![Per-App Routing and Custom Exits](docs/assets/android-apps-en.png)](docs/en/routing-and-dns.md) |
| **Traffic Stats & gVisor Exit Load Test** | **QR & Routing Constructor (Offline Web Tool)** |
| [![Stats Tab and Built-In Exit Load Test](docs/assets/android-stats-loadtest-en.png)](docs/en/tools-and-sync.md) | [![Interactive Android Provisioning & QR Constructor](docs/assets/constructor-en.png)](docs/en/constructor.md) |

---

## Quick Install & 3-Step Onboarding

Download the latest signed APK and `SHA256SUMS` from **[GitHub Releases](https://github.com/nikgrebnev/dabula-android/releases/latest)**:

```sh
# Optional: verify APK integrity before sideloading
sha256sum -c SHA256SUMS --ignore-missing
```

1. **Install the APK** on Android 8.0+ (`arm64-v8a`) and allow **Install unknown apps** when prompted (future updates verify themselves inside **More → App update**).
2. **Import a `dabula1:` profile** from `vpn_panel` (**Phones**) or the **[QR & Routing Constructor](https://nikgrebnev.github.io/dabula-android/constructor/)**:
   - Tap **Scan QR** (or **Pick image** from gallery),
   - Open a `dabula://import?p=dabula1:...` deep link, or
   - Share/paste a `dabula1:...` token via Android Share (`ACTION_SEND`).
3. **Tap Connect** on **Home**, authorize Android `VpnService`, and choose **`Auto (Fastest)`** or pin a specific exit node (`eu-fi-1`, `de-fra-1`, `us-nyc-1`).

For full setup instructions (including Sub-CA `phone_vpn:` configuration and `isolated_exit_cidrs`), see the **[Quickstart Guide](docs/en/quickstart.md)**.

---

## Documentation Map

### User & Operator Guides (`docs/en/`)

| Guide | Covers |
| --- | --- |
| [Quickstart Guide](docs/en/quickstart.md) | Requirements, verified APK install, 3-way QR/link import, exit switching, language switcher, Exit Load Test, Quick Settings tile. |
| [Provisioning & Security](docs/en/provisioning.md) | Offline Sub-CA (`nebula-cert sign-subca`), `phone_vpn:` YAML, `isolated_exit_cidrs` + `exit_nat_only`, `dabula1:`/`dabula://` formats, smart CA replace, revocation. |
| [Routing, Multi-Network Mux & Mesh DNS](docs/en/routing-and-dns.md) | Up to 8 concurrent networks, `Auto`/manual exits & Exit Groups, per-app split modes, live API 29+ custom exits, `100.64.250.53` `*.mesh` DNS & domain rules. |
| [Diagnostics, Embedded Tools & Live Sync](docs/en/tools-and-sync.md) | SQLite Traffic Stats, gVisor Exit Load Test, loopback Mesh Map (`127.0.0.1:4280/map`) & Web Panel (`:4288`), Live Logs, Ed25519 Control Plane sync + Dead Man's Switch, self-updater. |
| [Interactive QR & Routing Constructor](docs/en/constructor.md) | Zero-backend browser constructor ([`docs/constructor/index.html`](docs/constructor/index.html)) for `dabula1:` QRs, `dabula://` links, `phone_vpn:` YAML, and Sub-CA CLI commands. |
| [Building from Source](docs/en/building.md) | Syncing `app/libs/dabula.aar` via `./scripts/sync-aar.sh` (`gomobile bind -trimpath`), Gradle tests/lint/release signing, zero-Play-Services dependency verification. |
| [Troubleshooting](docs/en/troubleshooting.md) | Always-On "Block connections without VPN" bypass fix, Doze battery settings, API 26–28 vs 29+ behavior, Private DNS `*.mesh` fix, sync rollbacks. |

### Interactive Tools & Machine-Readable Docs (For LLMs)

| Resource | Purpose |
| --- | --- |
| [`docs/constructor/index.html`](docs/constructor/index.html) | Standalone offline/online **[QR & Routing Constructor](https://nikgrebnev.github.io/dabula-android/constructor/)** |
| [`llms.txt`](llms.txt) | Compact `llmstxt.org` index of Android & Core Dabula documentation |
| [`llms-full.txt`](llms-full.txt) | Consolidated single-file markdown context bundle for LLMs and coding agents |
| [`docs/llm/android-deployment.md`](docs/llm/android-deployment.md) | Deterministic Android deployment & provisioning runbook for AI agents ([Russian](docs/llm/android-deployment.ru.md)) |
| [`docs/llm/provisioning-schema.json`](docs/llm/provisioning-schema.json) | Draft 2020-12 JSON Schema for `Dabula1Payload`, `MultiNodeConfig`, `DomainRouteRule`, `AppExitRule`, and `PhoneVpnServerConfig` |
| [Core Dabula Docs](https://nikgrebnev.github.io/dabula/) | Server-side cluster, Control Plane, `exit_nat`, `phone_vpn`, and transport docs ([`nikgrebnev/dabula`](https://github.com/nikgrebnev/dabula)) |

---

## Requirements & Building from Source

- **Runtime:** Android 8.0+ (API 26), `arm64-v8a`; per-app custom exit routing and Quick Settings active-exit subtitle require Android 10+ (API 29).
- **Build Toolchain:** JDK 17+ (verified with Zulu JDK 21), Android SDK (Compile/Target SDK 35, Min SDK 26), plus Go 1.24+, `gomobile`, and Android NDK when rebuilding `app/libs/dabula.aar`.

```sh
# 1. Optional: rebuild the reproducible -trimpath Go mobile core from nikgrebnev/nebula
git clone -b dabula/v1.12 https://github.com/nikgrebnev/nebula.git ../nebula-upstream-work
./scripts/sync-aar.sh

# 2. Run unit tests, Android Lint, and build Debug / Release APKs
./gradlew :app:testDebugUnitTest lintDebug :app:assembleDebug :app:assembleRelease
```

Release signing reads `DABULA_KEYSTORE_PATH`, `DABULA_KEYSTORE_PASSWORD`, `DABULA_KEY_ALIAS`, and `DABULA_KEY_PASSWORD` from gitignored `local.properties` or environment variables. See **[Building from Source](docs/en/building.md)** for full details.

---

## Security & License

- **Strict Loopback & Local-Only Secrets:** Cleartext HTTP is disabled globally (`android:usesCleartextTraffic="false"`), allowing only `http://127.0.0.1` for local diagnostics; all credentials remain encrypted on-device in Android Keystore.
- **License:** Open-source under the project [LICENSE](LICENSE), embedding the Dabula / Nebula Go core ([nikgrebnev/dabula](https://github.com/nikgrebnev/dabula), MIT-licensed Slack Nebula heritage with gVisor netstack).
