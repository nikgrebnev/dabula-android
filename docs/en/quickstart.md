# Quickstart Guide

Get **Dabula VPN for Android** running in a few minutes with zero Google Play Services, zero analytics, and encrypted on-device profile storage.

---

## 1. Requirements

| Requirement | Minimum | Notes |
| --- | --- | --- |
| **Android OS** | Android 8.0 (API 26) | Required for core VPN tunnel & per-app split tunneling (`All via VPN`, `All except selected`, `Selected only`). |
| **Per-App Custom Exits** | Android 10 (API 29) | Required for assigning individual apps to specific networks or exit nodes without reconnecting (`ConnectivityManager` UID routing). |
| **CPU Architecture** | `arm64-v8a` (ARM64) | Modern 64-bit Android phones and tablets. |
| **Provisioning Profile** | `dabula1:` QR or `dabula://` link | Issued by your gateway via `vpn_panel`, `POST /api/phones/issue`, or the [Android Provisioning Constructor](constructor.md). |

---

## 2. Installing the Signed APK

Dabula VPN is distributed as an open-source, self-contained APK via GitHub Releases—no Google Play Store, Play Services, MLKit, or Firebase dependencies.

1. Download the latest APK and `SHA256SUMS` from [GitHub Releases](https://github.com/nikgrebnev/dabula-android/releases/latest).
2. *(Recommended)* Verify the SHA-256 checksum on your computer or in Termux before installing:

   ```sh
   sha256sum -c SHA256SUMS --ignore-missing
   ```

3. Open the downloaded `.apk` on Android and allow **Install unknown apps** for your browser or file manager when prompted.
4. Once installed, future updates can be checked and verified directly inside the app (**More → App update**), which enforces HTTPS-only downloads, SHA-256 verification, `longVersionCode` anti-downgrade protection, and signing-certificate pinning.

---

## 3. Importing a Mesh Profile (3 Ways)

On first launch, Dabula opens the **Home** onboarding screen. You can add up to **8 concurrent networks** using any of the three import methods:

### Method A: Scan or Pick a `dabula1:` QR Code

1. Tap **Scan QR** on the Home onboarding screen (or the QR icon in the top-right corner of **Home**).
2. Grant **Camera** permission and point the camera at the `dabula1:...` QR code shown in `vpn_panel` (**Phones**) or the [Constructor](https://nikgrebnev.github.io/dabula-android/constructor/).
   - Use the on-screen **Zoom** (`1.0×` cycle) or pinch-to-zoom and **Flash** controls in low light.
3. No camera access? Tap **Pick image** to decode a saved QR screenshot from your gallery via CameraX/ZXing (100% offline on-device).

### Method B: Open a `dabula://` Deep Link

Tap a provisioning link directly on your phone from a messenger, email, or browser:

```text
dabula://import?p=dabula1:...
```

(`dabula://enroll?p=dabula1:...` is also supported.) Android opens Dabula VPN and displays a confirmation dialog showing the certificate name, assigned overlay IP (e.g. `10.100.0.201`), exit count, and lighthouse count.

### Method C: Paste or Share via Android Share (`ACTION_SEND`)

- **Paste manually:** Inside the QR scanner screen, tap **Paste code** (or **Paste or pick image** from onboarding), tap **Paste from clipboard**, and confirm.
- **Android Share:** Share any text snippet or message containing either a `dabula://import?p=...` URL or a `dabula1:...` payload directly to **Dabula VPN**—the parser automatically extracts the embedded profile token from surrounding prose.

> [!TIP]
> **Re-issuing a certificate keeps your rules:** When importing an updated QR/link whose Root CA or Subordinate CA matches an existing network, Dabula offers to **update the existing network in place** while preserving your custom network name, per-app split rules, and domain routes.

---

## 4. Connecting and Switching Exits

![Home Screen with Active Exit List](../assets/android-home-en.png)

1. On the **Home** tab, tap the large **Power / Connect** card.
2. On first connect:
   - Grant **Notifications** permission (Android 13+) so the foreground VPN status notification and certificate renewal alerts can display.
   - Accept the system **Connection request** dialog to authorize Android `VpnService`.
3. Once status switches to **Protected**, Dabula displays your tunnel IP, active exit, live throughput, and the **Exit nodes** list:
   - **`Auto (Fastest)`:** Active-Standby automatic failover among healthy exits (or within your chosen **Group** subset).
   - **Tap any exit card** (for example `eu-fi-1`, `de-fra-1`, or `us-nyc-1`) to strictly pin traffic to that exit. Live badges show `Direct` vs. `via <relay>` path, RTT in milliseconds, and packet loss percentage.
   - Tap **Group** next to **Exit nodes** to restrict `Auto` failover to a subset of exits while keeping unselected hosts online as Nebula relays and mesh peers.

---

## 5. Switching App Language (`System / English / Русский`)

Dabula VPN supports **English** and **Русский** across both native Android screens and embedded loopback web tools (`Mesh Map` and `Advanced Web Panel`):

1. Open the **More** tab.
2. Tap **Language** and select **System default**, **English**, or **Русский**.
3. Embedded WebView tools automatically receive `?lang=en` or `?lang=ru` to match your selected app language.

---

## 6. Verifying External IP via Exit Load Test

Confirm your traffic is actually exiting through the chosen gateway (e.g. `eu-fi-1` or `de-fra-1`) without leaving the app:

1. Open **More → Exit Load Test**.
2. Keep **Active exit (2 MB)** selected (or pick **All exits (1 MB each)** to compare every gateway).
3. Tap **Run test**.
4. Inspect the report for:
   - **Path:** `direct` or `via <relay>`
   - **IP:** Public egress IP returned by `check_ip`
   - **Speed & TTFB:** Real gVisor-tunneled throughput (`Mbps`), time-to-first-byte (`ms`), and `chunks ok / failed`.

---

## 7. Quick Settings Tile

Add the **Dabula VPN** tile to your Android notification shade for 1-tap toggling:

1. Swipe down twice to open Android **Quick Settings** and tap the **Edit** (pencil) button.
2. Drag the **Dabula VPN** tile into your active tiles grid.
3. Tap the tile anytime to start or stop the tunnel. On Android 10+, the tile subtitle displays `Off`, `Connecting…`, or `On (<active exit>)`.

---

## Next Steps

- [Provisioning & Security](provisioning.md) — Sub-CA setup, `phone_vpn:` YAML, smart replacement, and revocation
- [Routing & Mesh DNS](routing-and-dns.md) — Multi-network muxing, per-app UID exits, and `*.mesh` DNS
- [Tools, Stats & Control Plane Sync](tools-and-sync.md) — Stats history, Mesh Map, Ed25519 config sync, and self-updater
- [Troubleshooting](troubleshooting.md) — Android killswitch, battery optimization, and Private DNS fixes
