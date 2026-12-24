# Dabula VPN for Android

Open-source Android VPN client powered by the Dabula / Nebula `dabula.aar` Go core (`org.dabula.vpn`).

## Features

- **QR Profile Provisioning**: Scan `dabula1:...` provisioning QR codes via CameraX + ZXing (zero Google Play Services / MLKit / Firebase) or paste a code manually; stored encrypted on-device with Android Keystore (`EncryptedSharedPreferences`).
- **Embedded Local UI**:
  - **VPN** tab (`http://127.0.0.1:4288`)
  - **Map** tab (`http://127.0.0.1:4280/map`)
  - Strict `network_security_config.xml` and `WebViewClient` host allowlist permitting loopback `127.0.0.1` only.
- **Per-App Split Tunneling (Android 8+)**:
  - All apps through VPN
  - All except selected apps
  - Selected apps only
  - Always excludes this app package so loopback control/map views and underlay Nebula sockets remain clean.
- **Per-App Multi-Exit Routing (Android 10+)**:
  - Assign one or more exit gateways per installed app UID, applied live via `Node.setAppExitRules` without reconnecting the VPN.
- **Quick Settings Tile**: Start/stop the VPN and view the active exit directly from Android Quick Settings.

## Building

1. Build or copy `app/libs/dabula.aar` (see `scripts/sync-aar.sh`).
2. Build the debug APK and run unit tests:

```bash
./gradlew assembleDebug testDebugUnitTest
```
