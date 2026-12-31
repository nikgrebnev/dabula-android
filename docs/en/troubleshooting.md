# Troubleshooting

Practical fixes for common Android OS, routing, DNS, QR import, and sync issues in **Dabula VPN for Android**.

---

## 1. "Block connections without VPN" Breaks Split-App (`Direct`) Rules

**Symptom:** Apps configured as **Direct (Bypass VPN)** or unselected in **Selected only** (Whitelist) mode have no internet connectivity at all, even though the VPN is connected.

**Cause:** Android's system-level **"Block connections without VPN"** toggle inside Android **Settings → Network & internet → VPN → Dabula VPN** acts as a strict OS killswitch that drops *any* socket bypassing the TUN interface—including apps intentionally excluded via `addDisallowedApplication`.

**Fix:**
1. Open **More → Always-on VPN** (or Android **Settings → Network & internet → VPN → Dabula VPN** gear icon).
2. Keep **Always-on VPN** enabled if desired, **but turn OFF "Block connections without VPN"**.
3. Re-test your bypassed apps.

---

## 2. Background Disconnects / Battery Optimization (Doze)

**Symptom:** The tunnel drops after the screen locks for several minutes, or `Auto` failover / background sync stalls while the phone is in your pocket.

**Cause:** Aggressive OEM battery savers (Xiaomi MIUI/HyperOS, Samsung OneUI, Oppo/OnePlus ColorOS, Huawei EMUI) throttle or kill `DabulaVpnService` in Doze mode.

**Fix:**
1. Open Android **Settings → Apps → Dabula VPN → App battery usage** (or **Battery**).
2. Set battery mode to **Unrestricted** (disable optimization / background limits).
3. On OEM skins with autostart managers, enable **Auto-start** / **Lock in Recents** for **Dabula VPN**.

---

## 3. Per-App Custom Exit Unavailable

**Symptom:** Inside the **Apps** tab route sheet, **Custom exit** is disabled with *"Requires Android 10 or newer"*, and **More** shows *"Per-app custom exits: Android 10+ required"*.

**Cause:** Assigning individual apps to specific Nebula networks or exit IPs without reconnecting uses Android 10 (API 29+) UID socket/connection owner attribution (`ConnectivityManager`).

**Behavior by Android Version:**
- **Android 8.0–9 (API 26–28):** Tunnel works normally, and global per-app split tunneling (**All apps**, **All except selected**, **Selected only**) works via `VpnService.Builder` package allow/disallow lists. Per-app custom exit pinning is unavailable.
- **Android 10+ (API 29+):** Full live per-app custom network & custom exit rules via `Node.setAppRoutes`.

---

## 4. QR Scan or `dabula://` Deep Link Fails

**Symptom:** Scanning a QR code, opening a `dabula://import?p=...` link, or sharing text fails with *"Invalid Dabula QR code"* or *"No valid Dabula profile found"*.

**Checklist:**
1. **Payload format & limits:** Must start with `dabula1:` (for raw/QR) or `dabula://import?p=dabula1:...` / `dabula://enroll?p=dabula1:...`. Tokens larger than 128 KB (or 64 KB decompressed) are rejected.
2. **Truncated share text:** Messengers sometimes wrap or truncate long base64url strings. Try sharing as a **file/link**, or copy the full `dabula1:...` token and use **Paste code → Paste from clipboard** inside the QR screen.
3. **Camera permission denied or blurry screen:** Tap **Pick image** to decode a saved QR screenshot from your gallery, or tap the preview to trigger manual focus and toggle **Flash** / **Zoom**.
4. **Wrong issuer / untrusted CA on gateway:** If the profile imports cleanly but handshakes time out, verify that all lighthouses (`198.51.100.10:4242`) and exits (`eu-fi-1`, `de-fra-1`) trust **both** `ca.crt` and `phone-subca.crt` in `pki.ca`.

---

## 5. Control Plane Rollback, Dead Man's Switch & Renewal Errors

**Symptom:** **More → Config Sync** shows **`Rollback: <reason>`**, **`Sync error: ...`**, or you receive a **`Certificate renewal failed`** notification.

**What happened & how to fix:**
- **Dead Man's Switch Rollback:** After applying a new remote revision, the core lost reachability to `https://cp.example.com` within the 45-second watchdog window and automatically reverted to `lastGoodRev` so you stay connected. Check your Control Plane reachability, exit routing, or topology diff on the server, then tap **Check now** in **More**.
- **Ed25519 / Config Mismatch:** Open **More → Control plane sync** and confirm the **Control plane URL**, 32-byte Base64 **Ed25519 public key**, **network ID**, and **node ID** match the server.
- **Manual Confirmation Pending:** If **Confirm config updates manually** is enabled, tap **Approve** on the **`Update rev #N ready`** banner in **More**.
- **Certificate Revoked or Renewal Failed:** Check **Live Logs** for details. If the certificate was revoked on the server (`POST /api/phones/revoke` or **Revoke ALL**), re-issue a fresh QR/link from `vpn_panel` → **Phones** and import it—smart CA matching will update your existing network in place.

---

## 6. DNS Leaks or `*.mesh` Domains Not Resolving

**Symptom:** Hostnames like `eu-fi-1.mesh` fail to resolve, or domain routing rules under **Domains & DNS** have no effect.

**Fix:**
1. **Enable Local Mesh DNS:** Open **More → Domains & DNS** and ensure **Local Mesh DNS (`*.mesh` & domain routing)** (`100.64.250.53`) is turned **ON**. (Toggling it while connected briefly restarts the TUN to update Android's DNS server list.)
2. **Disable Android Private DNS (DoT) Override:** Android's system **Settings → Network & internet → Private DNS** (for example set to `dns.google` or `one.one.one.one`) sends DNS-over-TLS directly to port 853, bypassing the tunnel's `100.64.250.53:53` resolver. Set **Private DNS** to **Off** (or **Automatic** only if your carrier/Wi-Fi doesn't hijack it; **Off** guarantees `100.64.250.53` handles all tunnel queries).

---

## 7. Collecting Logs & Diagnostics for Bug Reports

Before reporting an issue on [GitHub](https://github.com/nikgrebnev/dabula-android):

1. **Live Engine Logs:** Open **More → Live Logs** and tap **Copy** or **Share**. (Logs do not expose private keys, but always review before posting publicly.)
2. **Exit Load Test:** Open **More → Exit Load Test**, run **All exits (1 MB each)**, and tap **Copy report** to attach real `Mbps`, `TTFB`, `chunks ok/failed`, path (`direct`/`via`), and external IP verification.
3. **Mesh Map:** Open **More → Mesh Map** (`127.0.0.1:4280/map`) to check lighthouse connectivity, peer tunnels, and relay hops visually.
