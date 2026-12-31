# Dabula VPN for Android — LLM Deployment & Provisioning Guide

> Deterministic, zero-guessing operational manual for AI coding and operations agents provisioning Android devices onto a Dabula / Nebula cluster or building `dabula-android` (`org.dabula.vpn`) from source. Every constant, endpoint, schema shape, and constraint below is verified against `dabula-android` Kotlin sources and the Dabula Go core (`mobile/`, `phone_profile.go`, `phone_issuer.go`, `phone_vpn_config.go`, `controlplane/`).

---

## 1. Indexes, Schemas & Artifacts

### Repositories & Portal
- **Android Repository:** `https://github.com/nikgrebnev/dabula-android` (`main` branch)
- **Latest Signed APK Release:** `https://github.com/nikgrebnev/dabula-android/releases/latest`
- **Docs Portal:** `https://nikgrebnev.github.io/dabula-android/`
- **QR & Deep-Link Constructor:** `https://nikgrebnev.github.io/dabula-android/constructor/`
- **Core Dabula Repository:** `https://github.com/nikgrebnev/dabula` (`main` branch; upstream-aligned mirror `https://github.com/nikgrebnev/nebula` on `dabula/v1.12`)
- **Core Dabula LLM Index:** `https://raw.githubusercontent.com/nikgrebnev/dabula/main/llms.txt`

### Machine-Readable Android LLM Indexes & Schema
| Artifact | Raw GitHub URL | GitHub Pages URL | Purpose |
| --- | --- | --- | --- |
| Compact Index (`llms.txt`) | `https://raw.githubusercontent.com/nikgrebnev/dabula-android/main/llms.txt` | `https://nikgrebnev.github.io/dabula-android/llms.txt` | `llmstxt.org` index of all EN/RU/LLM docs, schema, constructor, and core Dabula cross-links. |
| Full Bundle (`llms-full.txt`) | `https://raw.githubusercontent.com/nikgrebnev/dabula-android/main/llms-full.txt` | `https://nikgrebnev.github.io/dabula-android/llms-full.txt` | Consolidated single-file bundle of `llms.txt`, this guide, and all `docs/en/*.md` guides. |
| JSON Schema (`provisioning-schema.json`) | `https://raw.githubusercontent.com/nikgrebnev/dabula-android/main/docs/llm/provisioning-schema.json` | `https://nikgrebnev.github.io/dabula-android/llm/provisioning-schema.json` | Draft 2020-12 JSON Schema for `Dabula1Payload`, `MultiNodeConfig`, `DomainRouteRule`, `AppExitRule`, and `PhoneVpnServerConfig`. |
| Agent Deployment Guide (EN) | `https://raw.githubusercontent.com/nikgrebnev/dabula-android/main/docs/llm/android-deployment.md` | `https://nikgrebnev.github.io/dabula-android/#/llm/android-deployment` | This deterministic provisioning & build runbook. |
| Agent Deployment Guide (RU) | `https://raw.githubusercontent.com/nikgrebnev/dabula-android/main/docs/llm/android-deployment.ru.md` | `https://nikgrebnev.github.io/dabula-android/#/llm/android-deployment.ru` | Russian mirror of this runbook. |

---

## 2. Hard Android & Provisioning Invariants (NEVER Violate)

1. **Maximum 8 concurrent overlay networks:** `MultiNodeConfigBuilder.MAX_ACTIVE_NETWORKS = 8` (matched by `maxMuxNetworks = 8` in `mobile/mux.go`). Enabled networks beyond 8 are truncated; all active networks share a single Android `VpnService` TUN interface (`100.64.250.2/32`, IPv6 sinkhole `fd00:dab0::2/128`, MTU `1280`).
2. **Android API level floor & feature split:**
   - **Android 8.0 (API 26, `minSdk = 26`)** is the hard minimum for the app and `VpnService` package allow/disallow split-tunneling (`SplitMode.ALL`, `EXCLUDE_SELECTED`, `INCLUDE_ONLY`).
   - **Android 10 (API 29)** is required for **per-app custom exit routing** (`ConnectivityManager.getConnectionOwnerUid` + `Node.setAppExitRules` / `MultiNode.setAppRoutes`) and for the **Quick Settings tile subtitle** (`DabulaTileService`). On API 26–28, `resolveConnectionUID` returns `-1`, so per-app exit routing cannot resolve UIDs.
3. **Self-exclusion invariant (`org.dabula.vpn`):** `SplitTunnelConfig.plan()` and `DabulaVpnService` **always** keep `org.dabula.vpn` outside TUN capture (explicitly in `disallowedPackages` for `ALL`/`EXCLUDE_SELECTED`, and filtered out of `allowedPackages` in `INCLUDE_ONLY`, with fallback to disallowing `org.dabula.vpn` if `allowedPackages` resolves empty). Underlay sockets also call `VpnService.protect(fd)` via `PlatformCallback.protectSocket`.
4. **Android Always-On VPN "Block connections without VPN" conflict:** When using `SplitMode.EXCLUDE_SELECTED` (or `INCLUDE_ONLY` / direct split-app bypasses), Android system setting **"Block connections without VPN"** MUST be **OFF**. When enabled by Android, the OS drops packets from excluded/bypassed apps because their sockets bypass the TUN.
5. **Local Mesh DNS vs. Android Private DNS (DoT):** Enabling Mesh DNS (`store.isMeshDnsEnabled()`) configures the TUN DNS server to `100.64.250.53` (`SplitTunnelConfig.MESH_DNS_SERVER_IP`) instead of `1.1.1.1` / `8.8.8.8`. If Android **Private DNS (DNS-over-TLS)** is set to a hostname or strict mode, Android routes DNS directly over port 853 outside `100.64.250.53` and bypasses `*.mesh` resolution. Instruct users/MDM to set Private DNS to **Off** (or **Automatic** only when DoT does not intercept `*.mesh`).
6. **Strict loopback-only `WebToolActivity` (`WebView`):** `WebToolActivity` + `LoopbackUrlValidator` + `network_security_config.xml` (`usesCleartextTraffic="false"` globally) **only** allow `http://127.0.0.1:<port>` for baseline ports `4280` (`/map`) and `4288` (embedded `vpn_panel`) plus active per-network loopback ports reported by `MultiNodeStatus`. Non-loopback hosts, `https://`, credentials in URLs, `file://`, and external subresources are blocked (HTTP `403` in `shouldInterceptRequest`).
7. **Zero Google Play Services / Firebase / MLKit & Verified Self-Updater:**
   - QR scanning uses on-device CameraX + ZXing (`com.google.zxing:core`). No Google Play Services, Firebase, MLKit, or telemetry SDKs exist anywhere in the APK.
   - `UpdateChecker` fetches GitHub Releases via `https://api.github.com/repos/nikgrebnev/dabula-android/releases/latest` and enforces: HTTPS-only URLs and redirects (`MAX_REDIRECTS = 5`), mandatory SHA-256 verification against release checksum asset or body, strict anti-downgrade (`candidateCode > installedCode` via `PackageInfoCompat.getLongVersionCode`), and exact **signing certificate SHA-256 pin match** against the currently installed APK (`verifyApkSigningCerts`).
8. **Phone isolation best practice (server-side):** Always pair `phone_vpn:` with:
   - A constrained **Sub-CA** (`nebula-cert sign-subca`) scoped strictly to the phone pool CIDR (keeping `ca.key` offline).
   - **`isolated_exit_cidrs`** covering the phone pool CIDR so phones cannot reach arbitrary mesh hosts directly.
   - **`firewall.inbound[].exit_nat_only: true`** on exit gateways so phone traffic may only traverse `exit_nat` to the internet and cannot access the exit host's local LAN/services.
9. **`dabula1:` wire format warning (NOT JSON):** A `dabula1:` token is a `dabula1:`-prefixed, unpadded `base64url`-encoded, raw-`DEFLATE` (RFC 1951) binary TLV stream (`ppTagVersion 0x01` .. `ppTagPeerCA 0x0B`, max 64 KiB decompressed, max 128 KiB encoded). **Never** try to base64-encode JSON into `dabula1:`. Generate tokens only via `POST /api/phones/issue` or Dabula's `EncodePhoneProfileQR`; inspect safely via `Mobile.inspectQR(qr)`.

---

## 3. Deterministic End-to-End Provisioning Recipes

All examples use synthetic RFC 5737 / RFC 1918 addresses (`10.100.0.0/24`, `198.51.100.10`, `203.0.113.21`, `cp.example.com`). Replace with target deployment values.

### Recipe A — Server Sub-CA + `phone_vpn` Issuer -> Issue QR / `dabula://` Link for Android

1. **Generate offline Root CA + constrained Phone Sub-CA (`nebula-cert`):**
   ```sh
   mkdir -p pki && cd pki
   nebula-cert ca -name "example-mesh Root CA" -duration 43800h -out-crt ca.crt -out-key ca.key

   nebula-cert sign-subca \
     -ca-crt ca.crt -ca-key ca.key \
     -name "phone-subca" \
     -networks "10.100.0.128/26" \
     -unsafe-networks "0.0.0.0/0" \
     -groups "phones,exit-guests" \
     -duration 17520h \
     -out-crt phone-subca.crt -out-key phone-subca.key

   cat ca.crt phone-subca.crt > ca-bundle.crt

   nebula-cert sign -ca-crt ca.crt -ca-key ca.key \
     -name "issuer-node" -ip "10.100.0.11/24" -groups "phone-admins,mesh" \
     -out-crt issuer-node.crt -out-key issuer-node.key
   chmod 0600 *.key
   # Move ca.key offline; deploy ca.crt, ca-bundle.crt, phone-subca.{crt,key}, issuer-node.{crt,key}
   ```

2. **Configure `phone_vpn:` + isolation on the issuer node (`/etc/nebula/config.yml`):**
   ```yaml
   pki:
     ca: /etc/nebula/ca-bundle.crt
     cert: /etc/nebula/issuer-node.crt
     key: /etc/nebula/issuer-node.key

   static_host_map:
     "10.100.0.1": ["198.51.100.10:4242"]

   lighthouse:
     am_lighthouse: false
     interval: 60
     hosts: ["10.100.0.1"]
     link_report_interval: 15s

   isolated_exit_cidrs:
     - "10.100.0.128/26"

   phone_vpn:
     enabled: true
     state_file: /var/lib/dabula/phones.json
     issuer_cert: /etc/nebula/phone-subca.crt
     issuer_key: /etc/nebula/phone-subca.key
     root_ca_cert: /etc/nebula/ca.crt
     pool_cidr: "10.100.0.128/26"
     default_ttl: 8760h
     admin_groups: ["phone-admins"]
     exits: ["10.100.0.21", "10.100.0.22"]

   vpn_panel:
     enabled: true
     listen: 127.0.0.1:4288
     state_dir: /var/run/nebula-vpn-panel

   status:
     listen: 127.0.0.1:4280
   ```
   On each exit gateway (`10.100.0.21`, `10.100.0.22`), include `ca-bundle.crt` in `pki.ca`, enable `exit_nat`, and enforce `exit_nat_only: true` on phone inbound rules:
   ```yaml
   isolated_exit_cidrs:
     - "10.100.0.128/26"
   firewall:
     inbound:
       - proto: any
         port: any
         group: phones
         local_cidr: 0.0.0.0/0
         exit_nat_only: true
   ```

3. **Validate & start issuer, then call `POST /api/phones/issue`:**
   ```sh
   sudo nebula -test -config /etc/nebula/config.yml
   sudo systemctl restart nebula
   ```
   Issue a phone profile via the loopback `vpn_panel` API (requires the CSRF token from `GET http://127.0.0.1:4288/` or `/api/status`):
   ```sh
   CSRF="$(curl -s http://127.0.0.1:4288/api/status | jq -r '.csrfToken')"
   RESP="$(curl -s -X POST http://127.0.0.1:4288/api/phones/issue \
     -H 'Content-Type: application/json' \
     -H "X-CSRF-Token: ${CSRF}" \
     -d '{"name":"pixel-ops","ttlHours":8760}')"
   QR_TOKEN="$(printf '%s' "$RESP" | jq -r '.qrText')"
   printf 'Deep link: dabula://import?p=%s\n' "$QR_TOKEN"
   ```
   - `RESP.phone` contains the persisted `PhoneRecord` (`fp`, `ip`, `n`, `ifp`, `ea`, etc.).
   - `RESP.qrText` is the `dabula1:...` payload; `RESP.qrPngDataUrl` is a ready-to-display `data:image/png;base64,...` QR image.

4. **Enroll on Android:**
   - Scan `RESP.qrPngDataUrl` in `QrScanActivity` (CameraX + ZXing), **or**
   - Open `dabula://import?p=<dabula1:...>` or `dabula://enroll?p=<dabula1:...>` (`DeepLinkParser.parseUri`), **or**
   - Share via Android `ACTION_SEND` (`DeepLinkParser.parseSharedText`) / paste into the import dialog.
   - `QrPayloadMatcher` automatically matches existing profiles by SHA-256 of `(root_ca_cert, issuer_cert)` TLV tags (`0x04`, `0x05`) for in-place re-enrollment without losing per-app routing or exit pins.

---

### Recipe B — Control Plane Managed Android Fleet

Use this when managing `exit_groups`, `domain_routes`, and automatic Sub-CA certificate renewal (`auto_renew`) across Android devices from a Dabula Control Plane.

1. **Declare `exit_groups`, `domain_routes`, and `phone_vpn` in `/etc/dabula/topology.yaml`:**
   ```yaml
   version: 1
   rev: 1

   network:
     name: "example-mesh"
     cidr: "10.100.0.0/24"
     dns_domain: "mesh"
     mobile_mtu: 1280
     cipher: "aes"
     isolated_exit_cidrs: ["10.100.0.128/26"]
     phone_vpn:
       pool_cidr: "10.100.0.128/26"
       admin_groups: ["phone-admins"]
       default_ttl: "8760h"
       state_file: "/var/lib/dabula/phones.json"
       exit_group: "eu-exits"
     control_plane:
       mesh_url: "http://10.100.0.1:4299"
       bootstrap_url: "https://cp.example.com"

   exit_groups:
     eu-exits:
       label: "EU Exit Pool"
       exits: ["de-fra-1"]

   domain_routes:
     - pattern: "*.internal.example.com"
       action: "direct"
     - pattern: "*.egress.example.com"
       exit_group: "eu-exits"
   ```
   Validate and apply the topology on the Control Plane node per `nikgrebnev/dabula` (`nebula -test` + Control Plane reload/apply).

2. **Configure Control Plane Sync on Android:**
   - In the Android app network settings (or via `NetworkSyncConfig`), set:
     - `control_plane_url`: Control Plane mesh URL (e.g. `http://10.100.0.1:4299`, reached over the in-mesh gVisor HTTP bridge in `mobile/sync_bridge.go`).
     - `control_plane_public_key`: Base64-encoded 32-byte Ed25519 public key (`SyncConfigValidator.isValidEd25519PublicKeyBase64`).
     - `cp_network_id` & `cp_node_id` (defaults to mobile network ID / cert name if omitted).
   - On tunnel start (`DabulaVpnService.configureSyncAndDnsOnStartLocked`), Android builds `NetworkSyncConfig.toConfigureJson(...)` (`enabled: true`, `auto_apply`, `state_dir`, `qr_payload`, `binary_version`) and calls `MultiNode.configureControlPlaneSync(netId, syncCfgJson)`.
   - `mobile/sync_bridge.go` starts `SyncAgent` (`poll_interval_sec` default `60`, 45s Dead Man's Switch rollback) and `RenewalAgent` (`auto_renew` default `true`, `renew_before_hours` default `336` = 14 days).

3. **Verify Live Sync & Auto-Renewal on Android:**
   - **Live bundle sync:** When the Control Plane publishes a new signed revision, `PlatformCallback.onConfigSynced` (or `onSyncPendingApproval` when manual confirmation is enabled) fires -> `ProfileStore` persists `exit_groups` & `domain_routes` -> `DomainRouteMerger.toCoreJson(synced, local)` merges synced + local rules and calls `node.updateExitGroups` + `node.setDomainRoutes` without restarting the VPN.
   - **Certificate auto-renewal:** Within `renew_before_hours` (or `force_rotate`), `RenewalAgent` rotates keys in-mesh and invokes `PlatformCallback.onCertRenewed(networkID, newQRPayload, notAfterEpochSec)`, updating the `dabula1:` payload in Keystore-backed `EncryptedSharedPreferences`.
   - Inspect live sync state (`current_rev`, `last_good_rev`, `pending_approval`, `cert_not_after_epoch`, `last_ack_epoch`, `revoked`, `last_rollback_reason`) in the Android network sync card / `VpnStateBus`.

---

### Recipe C — Reproducible Build from Source (`dabula.aar` + APK)

**Prerequisites:**
- JDK 17+ (verified with Zulu JDK 21) with `JAVA_HOME` set.
- Android SDK (Compile SDK 35, `minSdk 26`, `arm64-v8a`) with `ANDROID_HOME` and `ANDROID_NDK_HOME`.
- Go 1.24+ and `gomobile` (`gomobile init` completed) — only needed when rebuilding `app/libs/dabula.aar`.

1. **Clone repositories side-by-side and build `app/libs/dabula.aar`:**
   ```sh
   git clone https://github.com/nikgrebnev/dabula-android.git
   git clone -b dabula/v1.12 https://github.com/nikgrebnev/nebula.git nebula-upstream-work
   cd dabula-android
   ./scripts/sync-aar.sh
   ```
   `scripts/sync-aar.sh` invokes `../nebula-upstream-work/mobile/build-aar.sh --out app/libs/dabula.aar`, staging outside the repo without `.git` and running `gomobile bind -trimpath -ldflags="-s -w" -target=android/arm64 -androidapi=26 -javapkg=org.dabula.vpn.core` so local paths never leak into `libgojni.so`.

2. **Run unit tests and build the debug APK:**
   ```sh
   ./gradlew :app:testDebugUnitTest :app:assembleDebug
   ```
   (Optional full lint + release build with `DABULA_KEYSTORE_*` in `local.properties` or env: `./gradlew :app:lintDebug :app:assembleRelease`.)

---

## 4. Verification & Troubleshooting Matrix

| Symptom / Area | Where / How to Verify | Root Cause & Exact Fix |
| --- | --- | --- |
| **Throughput / Exit IP / Path Check** | Open **More -> Load Test** (`LoadTestBottomSheet`): presets **Active Exit** (`1 MiB`, `concurrency=2`), **All Exits** (`exits:["all"]`), **Sustained** (`30s`). | Inspects `external_ip`, `mbps`, `ttfb_ms`, `chunks_ok/failed`, `direct` vs `via <relay>`. If `external_ip` matches ISP instead of exit, verify `SplitMode` and disable Android Always-On **"Block connections without VPN"**. |
| **Mesh Map / Loopback Panel** | Open **More -> Mesh Map** (`http://127.0.0.1:4280/map`) or **Advanced Web Panel** (`http://127.0.0.1:4288`) in `WebToolActivity`. | Non-loopback URLs are rejected (`403 Forbidden`) by `LoopbackUrlValidator`. Ensure VPN is running and `org.dabula.vpn` remains excluded from TUN capture. |
| **Live Diagnostics & Logs** | Open **More -> Logs** (`LogsBottomSheet` backed by `VpnStateBus`) or `adb logcat -s DabulaVpnService:*`. | Surfaces `ProtectSocket`, `ResolveConnectionUID`, `SyncBridge`, and Go core handshake/probe events without external crash reporters. |
| **Phone Revocation** | On issuer/control node `vpn_panel`: `POST /api/phones/revoke` with `{"scope":"phone","target":"<fp>"}` (or `"issuer"` / `"all"`). | Propagated via `PhoneSync` across the mesh; target phone tunnels tear down immediately. In Control Plane mode, `NetworkSyncRuntimeStatus.revoked` flips `true`. |
| **Config Sync Rollback** | Check `last_rollback_reason`, `current_rev`, `last_good_rev`, `last_error` in Android sync status. | Dead Man's Switch (45s probe window in `controlplane/sync_agent.go`) automatically reverts structural configs to `last_known_good.yml` if mesh/Control Plane connectivity drops. Fix the `topology.yaml` rule and bump `rev`. |
| **`*.mesh` DNS Not Resolving** | Toggle Mesh DNS ON in More/Settings (`100.64.250.53` inside TUN). | Disable Android **Private DNS** (DoT) when testing `*.mesh`, or ensure `network.dns_domain` matches and `mesh_dns.enabled: true` is active on Control Plane / peers. |
| **Self-Updater Blocked** | Trigger **Check for Updates** (`UpdateChecker`). | Fails closed with `INSECURE_URL`, `MISSING_CHECKSUM`, `CHECKSUM_MISMATCH`, `DOWNGRADE_BLOCKED` (`longVersionCode <= installed`), or `SIGNING_MISMATCH` (APK signed with different key). Re-install via `adb install` only when intentionally switching signing keys. |
