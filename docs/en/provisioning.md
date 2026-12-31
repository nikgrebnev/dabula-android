# Provisioning & Security

This guide covers the complete provisioning lifecycle between a Dabula gateway (`phone_vpn:` + Sub-CA) and **Dabula VPN for Android**—from issuing isolated phone profiles to certificate rotation and revocation.

---

## 1. Server-Side Prerequisites

Never copy your Root CA private key (`ca.key`) onto an exit node, admin laptop, or phone issuer. Dabula uses a **2-level Subordinate CA** (`nebula-cert sign-subca`) combined with strict firewall isolation so compromised or lost phones cannot impersonate servers or reach internal LANs.

### Step 1: Create a Constrained Subordinate CA

On an offline workstation holding `ca.crt` and `ca.key`:

```sh
nebula-cert sign-subca \
  -ca-crt ca.crt \
  -ca-key ca.key \
  -name "example-mesh-phone-subca" \
  -networks "10.100.0.128/26" \
  -unsafe-networks "0.0.0.0/0" \
  -groups "phones,exit-guests" \
  -duration 8760h \
  -out-crt phone-subca.crt \
  -out-key phone-subca.key
```

> [!IMPORTANT]
> All lighthouses and exit gateways in `example-mesh` must include **both** `ca.crt` and `phone-subca.crt` in their `pki.ca` bundle so they trust leaf certificates signed by the Sub-CA. Keep `ca.key` offline after signing.

### Step 2: Configure `phone_vpn:` on the Issuer Node

Enable `phone_vpn:` alongside `vpn_panel:` on an admin node or exit gateway (such as `eu-fi-1`, `10.100.0.1`):

```yaml
vpn_panel:
  enabled: true
  listen: "127.0.0.1:4288"

phone_vpn:
  enabled: true
  state_file: /var/lib/dabula/phones.json
  pool_cidr: "10.100.0.128/26"             # IPv4 <= /30 or IPv6 <= /126 (never /0)
  default_ttl: 8760h                       # 365 days default leaf certificate lifetime
  admin_groups: ["admins"]
  exits: ["10.100.0.1", "10.100.0.2", "10.100.0.3"]
  issuer_cert: /etc/nebula/phone-subca.crt
  issuer_key: /etc/nebula/phone-subca.key
  root_ca_cert: /etc/nebula/ca.crt
```

### Step 3: Isolate Phones at the Exit Gateway (`isolated_exit_cidrs` + `exit_nat_only`)

On exit nodes (`eu-fi-1`, `de-fra-1`, `us-nyc-1`), isolate the phone pool so phones can browse the internet via `exit_nat` without reaching internal mesh services or each other:

```yaml
isolated_exit_cidrs:
  - "10.100.0.128/26"

firewall:
  inbound:
    - port: any
      proto: any
      cidr: "10.100.0.128/26"
      exit_nat_only: true
```

- `isolated_exit_cidrs` restricts packets from `10.100.0.128/26` to internet egress (`exit_nat`) and prevents lateral mesh access.
- `exit_nat_only: true` ensures inbound packets from phones are accepted **only** for NAT-masqueraded internet egress, never to host sockets on the exit server itself.

### Step 4: Issue a Phone Profile (`vpn_panel` or API)

- **Via Web UI (`vpn_panel`):** Open `http://127.0.0.1:4288/` (or via SSH tunnel `ssh -L 4288:127.0.0.1:4288 eu-fi-1`), go to the **Phones** card, enter a device name (e.g., `phone-alice`) and optional TTL, and click **Issue**. Scan the QR code directly with Dabula VPN.
- **Via HTTP API (`POST /api/phones/issue`):**

```sh
curl -sS -X POST http://127.0.0.1:4288/api/phones/issue \
  -H "Content-Type: application/json" \
  -H "X-CSRF-Token: <csrf-token>" \
  -d '{"name":"phone-alice","ttlHours":8760}'
```

The response includes the assigned overlay IP (e.g., `10.100.0.201`), the `dabula1:...` QR payload, and the `dabula://import?p=...` deep link.

---

## 2. Provisioning Payload & Deep-Link Formats

`DeepLinkParser` and `QrPayloadMatcher` validate every incoming profile before passing it to the Go core (`Mobile.inspectQR`):

### `dabula1:` Payload Format

```text
dabula1:<base64url-deflate-tlv-bundle>
```

- Prefix: exact `dabula1:` followed by URL-safe Base64 (`[A-Za-z0-9_-]+={0,2}`).
- Compressed TLV payload containing the phone certificate, private key, Root CA (`0x04`), optional Sub-CA Issuer (`0x05`), lighthouses (e.g., `10.100.0.1` at `198.51.100.10:4242`), advertised exits, and optional Control Plane sync metadata.
- Hard safety bounds enforced on-device: maximum token length **128 KB** (`131,072` bytes), maximum decompressed TLV size **64 KB** (`65,536` bytes), maximum raw share/link input **256 KB**.

### `dabula://` Deep Links (`ACTION_VIEW`)

Both `import` and `enroll` hosts are registered in `AndroidManifest.xml`:

```text
dabula://import?p=dabula1:...
dabula://enroll?p=dabula1:...
```

- Accepted query or fragment parameter keys: `p` or `payload`.
- Also accepts opaque `dabula:dabula1:...` URIs.
- Unsupported hosts or oversized inputs are rejected cleanly with an error dialog rather than crashing or partially importing.

### Android Share (`ACTION_SEND`, `text/plain`)

You can share a message from Telegram, Signal, Slack, or email directly to **Dabula VPN**. `DeepLinkParser.parseSharedText` scans `Intent.EXTRA_TEXT` (or `ClipData`) and extracts either:

1. An embedded `dabula://import?p=...` or `dabula://enroll?p=...` link inside surrounding prose, or
2. A standalone `dabula1:...` token delimited by whitespace or common punctuation (`(...)`, `[...]`, quotes, commas).

---

## 3. Smart Network Replacement (Root CA / Issuer Matching)

Re-issuing a phone profile (for example after rotating a Sub-CA or extending expiry) does **not** force you to reconfigure your device:

1. `QrPayloadMatcher` inflates the TLV payload and hashes the Root CA certificate (`TAG_ROOT_CA_CERT = 0x04`) and Issuer certificate (`TAG_ISSUER_CERT = 0x05`) with SHA-256.
2. If an existing saved network shares the same CA/Issuer fingerprint (or, as a fallback, the same VPN IP and certificate/network name), Dabula prompts:
   **"Update existing network?"**
   - **Update `"<name>"`** *(primary)*: replaces the stored `dabula1:` credentials, VPN IP, certificate name, expiry timestamp, and cached exits **in place**, preserving your custom network label, per-app split rules, per-app custom exit rules, and local domain routes. If that network is currently enabled and the VPN is running, the tunnel automatically restarts to apply the new credentials.
   - **Add as new** *(secondary)*: imports the profile as an independent network slot (up to 8 active networks).

---

## 4. On-Device Security & Certificate Lifecycle

- **Android Keystore Encryption:** All stored profiles, private keys, sync tokens, and routing preferences are saved in `EncryptedSharedPreferences` backed by an Android Keystore `MasterKey`.
- **Backup Disabled:** `android:allowBackup="false"` and restrictive `data_extraction_rules.xml` prevent ADB or cloud backups from extracting VPN keys.
- **Screen Capture Protection (`FLAG_SECURE`):** `QrScanActivity` sets `WindowManager.LayoutParams.FLAG_SECURE` so sensitive QR screens, pasted payloads, and recent-apps thumbnails cannot be screenshotted or recorded.
- **Loopback-Only Web Security:** `android:usesCleartextTraffic="false"` and `network_security_config.xml` block arbitrary cleartext HTTP while permitting local loopback (`127.0.0.1`) solely for embedded diagnostics.
- **Certificate Expiry Badges:** In **Networks** (`NetworksBottomSheet`), Dabula displays a warning badge when a certificate expires within **7 days** (`Expires in X d`) and an error badge (`Certificate expired`) once `notAfter` passes.

---

## 5. Revocation (`POST /api/phones/revoke` & Kill ALL)

When a phone is lost or decommissioned:

- **Single device revocation:** Click **Revoke** next to the device in `vpn_panel` → **Phones**, or call the API:

  ```sh
  curl -sS -X POST http://127.0.0.1:4288/api/phones/revoke \
    -H "Content-Type: application/json" \
    -H "X-CSRF-Token: <csrf-token>" \
    -d '{"name":"phone-alice"}'
  ```

- **Emergency mass revocation (Kill ALL):** In `vpn_panel` → **Phones**, use **Revoke ALL** to advance `revokeAllBefore`, invalidating every phone certificate issued prior to the cutoff timestamp in one action.
- **Immediate propagation:** Trigger **Sync** (or wait for Control Plane / peer phone-registry sync). Active lighthouses and exits drop revoked fingerprints immediately, and Dabula Android's sync status displays **Certificate revoked** if that device's cert is invalidated.
