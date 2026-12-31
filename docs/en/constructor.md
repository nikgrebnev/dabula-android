# Interactive Android Provisioning & QR Constructor

The **Android Provisioning & QR Constructor** is a standalone, zero-backend browser tool that lets you compose `dabula1:` profiles, `dabula://` deep links, `phone_vpn:` server configs, and Sub-CA PKI commands offline without uploading keys to any server.

![Interactive Android Provisioning & QR Constructor](../assets/constructor-en.png)

---

## 1. Opening the Constructor (Online or Offline)

- **Online (GitHub Pages):** [https://nikgrebnev.github.io/dabula-android/constructor/](https://nikgrebnev.github.io/dabula-android/constructor/)
- **Offline / Local:** Open [`../constructor/index.html`](../constructor/index.html) directly in any modern browser (`file://` or `python3 -m http.server` inside `docs/`).

All QR generation, TLV/Base64 encoding, and YAML rendering run **100% client-side in pure JavaScript**—zero network requests, zero server uploads.

---

## 2. Starting from Presets

Pick a baseline preset at the top of the constructor to pre-fill network topology, exits, and isolation settings, then customize:

- **Single-Region Exit Mesh (`example-mesh`):** 1 lighthouse + exit (`eu-fi-1`, `10.100.0.1` at `198.51.100.10:4242`) with phone pool `10.100.0.128/26`.
- **Multi-Region Exit Mesh:** Multiple exits (`eu-fi-1` `10.100.0.1`, `de-fra-1` `10.100.0.2`, `us-nyc-1` `10.100.0.3`) with `Auto (Fastest)` failover and exit groups.
- **Control Plane + Mesh DNS:** Pre-configures `https://cp.example.com`, Ed25519 sync public key placeholder, `*.mesh` DNS suffix, and synced domain routes.

---

## 3. Building `dabula1:` Payloads & `dabula://` Links

Fill in or paste your node's certificate material and mesh topology:

1. **Identity & PKI:** Device name (e.g., `phone-alice`), assigned VPN IP (`10.100.0.201/24`), leaf cert/key, Root CA (`ca.crt`), and optional Sub-CA (`phone-subca.crt`).
2. **Lighthouses & Exits:** Lighthouse mesh IP + public endpoint (`10.100.0.1` -> `198.51.100.10:4242`) and exit gateway IPs/names (`eu-fi-1`, `de-fra-1`, `us-nyc-1`).
3. **Output Formats Generated Live:**
   - **Scannable QR Code:** Rendered on-screen for immediate scanning with Dabula VPN's CameraX/ZXing scanner (or right-click/save PNG for **Pick image**).
   - **Raw `dabula1:...` Token:** Copyable text string for **Paste code** or Android Share.
   - **Deep Link (`dabula://import?p=dabula1:...`):** Clickable or shareable URI (`import` or `enroll` host) that launches Dabula VPN directly.

---

## 4. Generating Server-Side `phone_vpn:`, Sub-CA CLI & Domain Routes YAML

Alongside the client QR bundle, the constructor outputs matching server-side artifacts so gateway and phone configs stay aligned:

1. **2-Level Sub-CA PKI Commands:**
   ```sh
   nebula-cert sign-subca \
     -ca-crt ca.crt -ca-key ca.key \
     -name "example-mesh-phone-subca" \
     -networks "10.100.0.128/26" \
     -unsafe-networks "0.0.0.0/0" \
     -groups "phones,exit-guests" \
     -duration 8760h \
     -out-crt phone-subca.crt -out-key phone-subca.key
   ```
2. **`phone_vpn:` + Isolation YAML:** Ready-to-paste `phone_vpn:` block, `isolated_exit_cidrs`, and `exit_nat_only: true` firewall rules.
3. **Domain Routes YAML:** Starter `domain_routes:` rules (for example `*.mesh`, `*.example.org -> direct`, or `exit_group`) compatible with Control Plane bundles and `mesh_dns`.

---

## 5. Pairing with Dabula Desktop `vpn_panel`

For day-to-day phone fleet operations after your Sub-CA is deployed on an issuer node, use Dabula's desktop **`vpn_panel`** (`http://127.0.0.1:4288` → **Phones** card) alongside the constructor:

- Use the **Constructor** when bootstrapping a brand-new `example-mesh` network, testing `dabula1:` / `dabula://` payloads offline, or generating initial `phone_vpn:` + Sub-CA YAML/CLI scripts.
- Use **`vpn_panel` → Phones** (`POST /api/phones/issue`, `reissue`, `rename`, `revoke`, and **Revoke ALL**) to allocate sequential IPs from `pool_cidr`, persist `phones.json`, rotate certificates without touching `ca.key`, and sync revocations across mesh peers.

See also: [Core Dabula Config Constructor](https://nikgrebnev.github.io/dabula/en/constructor/) in the [Core Dabula Docs](https://nikgrebnev.github.io/dabula/).
