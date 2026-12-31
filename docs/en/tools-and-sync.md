# Diagnostics, Embedded Tools & Live Sync

Dabula VPN includes built-in traffic telemetry, an isolated gVisor exit speed/IP tester, loopback-hardened web diagnostics, Ed25519-signed Control Plane sync, and a cryptographically verified self-updater.

---

## 1. Traffic Stats (`Stats` Tab)

![Stats Tab and Built-In Exit Load Test](../assets/android-stats-loadtest-en.png)

Open the **Stats** tab to inspect live and historical tunnel usage stored locally on-device in SQLite (`StatsDatabase`, 90-day retention):

- **Live Speed Chart:** Real-time download (`↓`) and upload (`↑`) throughput chart with selectable windows: **`1m`**, **`15m`**, and **`1h`**.
- **Traffic History:** Bar chart and period totals (`↓` / `↑`) across **`24h`**, **`7d`**, and **`30d`**.
- **Network Filter Chips:** Filter all history charts and breakdowns by **All** or any individual saved network.
- **Breakdowns:**
  - **By network & exit:** Per-gateway RX/TX totals (including `Direct` traffic).
  - **Top apps:** Top **15** apps by combined traffic volume, resolved to app icons and names (with `System` and `Unknown / Other` grouping where applicable).
- **Reset Stats:** Tap **Reset stats** at the bottom of the screen to clear recorded device traffic history after confirmation.

---

## 2. Built-In gVisor Exit Load Test

Verify real-world speed, latency, path, and public egress IP without affecting other running apps (**More → Exit Load Test**):

- **3 Presets:**
  1. **Active exit (2 MB):** Runs a 2-concurrency `1048576`-byte test (`timeout_sec: 20`, `check_ip: true`) against the currently active exit.
  2. **All exits (1 MB each):** Benchmarks every configured exit on the active network sequentially (`concurrency: 1`, `timeout_sec: 15`, `check_ip: true`).
  3. **30s stress (active):** Runs a sustained 30-second throughput test (`duration_sec: 30`, `concurrency: 2`, `check_ip: true`) and records a per-sample timeline.
- **Report Metrics:**
  - **Path:** `direct` or `via <relay>`
  - **External IP (`IP:`):** Public egress IP seen by the exit (`check_ip`)
  - **Throughput & Latency:** Average `Mbps`, `TTFB` in `ms`, total bytes, and `chunks ok / failed`
  - **Copy Report:** Tap **Copy report** to copy the formatted text summary to your clipboard.

---

## 3. Embedded Web Tools (`Mesh Map` & `Advanced Web Panel`)

![Embedded Mesh Map WebView](../assets/android-webtool-map-en.png)

Open **More → Mesh Map** or **More → Advanced Web Panel (:4288)** to launch `WebToolActivity`:

- **Loopback-Only Isolation (`LoopbackUrlValidator`):** The embedded `WebView` enforces `allowFileAccess = false`, `allowContentAccess = false`, `MIXED_CONTENT_NEVER_ALLOW`, and intercepts every main-frame and subresource request—permitting **only** `http://127.0.0.1:<allowed-port>` (baseline ports `4280` for Mesh Map at `/map` and `4288` for `vpn_panel`, plus any active network's declared loopback status/panel ports). Any attempt to navigate externally is blocked (`403 Forbidden` / toast warning).
- **Multi-Network Switcher:** When 2 or more networks are running, a chip bar at the top lets you switch which network's loopback panel or map is displayed.
- **Automatic Language Propagation:** `WebToolActivity` appends `?lang=en` or `?lang=ru` to match your selected in-app language (`System / English / Русский`).
- **Auto-Retry & Refresh:** If the Go engine is still warming up its loopback listener, `WebToolActivity` performs an automatic retry and provides a toolbar **Refresh** button.

---

## 4. Live Engine Logs (`LogsBottomSheet`)

Open **More → Live Logs** to inspect the buffered Nebula/Dabula engine log stream in real time:

- Displays severity and log lines emitted by the embedded `dabula.aar` core (`onLog`).
- **Copy:** Copies all buffered log lines to the clipboard.
- **Share:** Opens the Android share sheet (`ACTION_SEND`) to send logs to an admin or issue report.
- **Clear:** Clears the in-memory log buffer.

---

## 5. Control Plane Live Sync & Certificate Auto-Renewal

![More Tab with Control Plane Live Sync](../assets/android-more-sync-en.png)

When a network is linked to a Dabula Control Plane (`https://cp.example.com` + Ed25519 public key), **More → Config Sync** keeps exit groups, domain routes, and certificates synchronized automatically:

### Setup & Verification

- Control Plane parameters are normally populated from your provisioned profile, or can be viewed/edited under **More → Control plane sync** (`Control plane URL`, 32-byte Base64 `Ed25519 public key`, `network ID`, and `node ID`).
- Every fetched bundle is verified against the pinned **Ed25519** public key before being parsed or applied.

### Dead Man's Switch & Manual Confirmation Gate

- **45s Dead Man's Switch:** After applying a new remote revision (`rev #N`), the core monitors Control Plane reachability. If connectivity fails within the watchdog window, it automatically rolls back to the last known good revision (`lastGoodRev`) and surfaces **`Rollback: <reason>`** on the **More** tab.
- **Manual Confirmation Gate:** Toggle **Confirm config updates manually** in **More** if you prefer to review remote revisions before applying them. When a new revision arrives, a banner appears (**`Update rev #N ready`**) with **Approve** and **Dismiss** buttons.
- **Check Now:** Tap **Check now** while connected to poll the Control Plane immediately.

### Silent Certificate Auto-Renewal

- Before your phone certificate expires, Control Plane sync can silently renew it in-mesh via `onCertRenewed`:
  1. Android validates the renewed `dabula1:` payload with `Mobile.inspectQR`.
  2. `ProfileStore.replaceNetworkQr` updates the encrypted credentials and `certUntil` expiry date in place without dropping your app/domain rules.
  3. If renewal validation or storage fails, Dabula logs the error, shows it in sync status, and posts a **`Certificate renewal failed`** notification so you never get silently locked out.

---

## 6. Verified In-App Self-Updater

Open **More → App update** (or tap when the **`New`** badge appears from the 24-hour background check):

1. Fetches release metadata strictly over **HTTPS** from `https://api.github.com/repos/nikgrebnev/dabula-android/releases/latest` (ignoring drafts and prereleases).
2. Compares semantic versions (`SemVer`).
3. Fetches the release's `SHA256SUMS` (or inline release-note SHA-256) and downloads the `.apk` into a private staging cache, blocking any non-HTTPS redirect.
4. Enforces **four security gates** before invoking Android's `FileProvider` installer:
   - **SHA-256 checksum match** (deletes staged file on mismatch or missing checksum)
   - **Anti-downgrade check:** `candidate.longVersionCode > installed.longVersionCode`
   - **Signing-certificate pin:** candidate APK signing certificate digests must exactly match the currently installed Dabula APK
   - **Package ID check:** must match `org.dabula.vpn`

---

## 7. Quick Settings Tile

`DabulaTileService` integrates with Android's system Quick Settings panel:

- **One-tap Connect / Disconnect:** Starts `DabulaVpnService` directly if a profile exists and Android VPN permission is already granted; otherwise opens `MainActivity` to complete setup or grant permission.
- **Live Subtitle (Android 10+):** Reflects `Off`, `Connecting…`, or `On (<active exit>)`, updating automatically whenever exits fail over or you switch gateways.
