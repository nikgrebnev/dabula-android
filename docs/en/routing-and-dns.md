# Routing, Multi-Network Mux & Mesh DNS

Dabula VPN for Android runs a full multi-network Nebula overlay engine (`MultiNode`) inside a single Android `VpnService` TUN interface (`100.64.250.2`), giving you per-network failover, per-app UID routing, and split-horizon `*.mesh` DNS without root.

---

## 1. Multi-Network Mux (`MultiNode`)

You can import and run up to **8 concurrent Nebula networks** simultaneously over one Android VPN tunnel:

- Open **Networks** from the top-left pill on **Home** or **More → Networks** (`NetworksBottomSheet`).
- Toggle individual networks **On/Off** (maximum 8 enabled at once; if you import a 9th, it is saved disabled until you turn another off).
- **Default Network:** Tap **Set Default** on any enabled network. All traffic—unless overridden by a per-app rule or domain route—exits through the Default network. Switching the default network applies live while connected.
- **Rename / Delete:** Rename any network locally for readability or delete it (which also cleans up or remaps app routes targeting that network).
- **Roaming-Aware Underlay:** `UnderlyingNetworkSelector` tracks validated physical networks (`NET_CAPABILITY_INTERNET`, `NET_CAPABILITY_NOT_VPN`), binds protected underlay sockets to the best Wi-Fi or cellular uplink, and triggers a debounced `rebind()` on handoff.

---

## 2. Exit Selection, Failover & Exit Groups

On **Home**, each enabled network lists its available exit gateways (for example `eu-fi-1` at `10.100.0.1`, `de-fra-1` at `10.100.0.2`, `us-nyc-1` at `10.100.0.3`):

- **`Auto (Fastest)`:** Uses Dabula's Active-Standby exit selector to pick the healthiest lowest-latency exit automatically and fail over if packet loss or probe failures occur.
- **Manual Pin:** Tap any exit card to strictly pin traffic for that network to that exit (and switch that network to Default if you tapped an exit under a secondary network).
- **Exit Groups (`Group` button):**
  - Tap **Group** next to **Exit nodes** to open `ExitGroupBottomSheet`.
  - Check a subset of exits (or tap a **Network preset** synced from your Control Plane, such as `eu-exits`).
  - `Auto` mode and failover only rotate among checked exits; unchecked nodes remain connected as Nebula relays and mesh peers.
- **Path, Latency & Loss Telemetry:** Each exit card displays:
  - **`Direct`** or **`via <relay>`** (or multi-hop relay chain)
  - **RTT (`ms`)** and **packet loss (`loss X%`)**
  - **Active** / **Offline** / **Not in group** status badges

---

## 3. Per-App Split Routing (`Apps` Tab)

![Per-App Routing and Custom Exits](../assets/android-apps-en.png)

Open the **Apps** tab (or use the quick toggle on **Home**) to control which Android apps use the VPN and which exit they use.

### Global Split Modes

| Mode | Behavior | Applies |
| --- | --- | --- |
| **All apps** (`SplitMode.ALL`) | Every installed app routes through the Default network & exit. | TUN builder (`reapplySplit`) |
| **All except selected** (`SplitMode.EXCLUDE_SELECTED`) | All apps use VPN except apps explicitly set to **Direct (Bypass VPN)**. | TUN builder (`addDisallowedApplication`) |
| **Selected only** (`SplitMode.INCLUDE_ONLY`, Whitelist) | Only explicitly selected apps enter the VPN tunnel; all others bypass directly. | TUN builder (`addAllowedApplication`) |

- **Home Quick Toggle:** Switch between **All apps** and **Selected only** right from the **Home** tab; your existing excluded/included app lists are preserved when toggling back and forth.
- **Self-Exclusion Invariant:** `org.dabula.vpn` is **always** excluded from TUN capture (`SplitTunnelConfig`) so Nebula underlay UDP sockets and loopback WebViews (`127.0.0.1:4280`, `127.0.0.1:4288`) never loop through the tunnel.
- **Pending Bypass Apply Bar:** Adding or removing **Direct** / **Selected only** apps modifies Android's OS-level TUN package list, which requires rebuilding the `VpnService` descriptor. Dabula batches these edits into a bottom bar (**`X bypass changes pending` · `Undo` · `Apply`**) so you can configure multiple apps and reconnect once when ready.

### Filtering & Search

Inside **Apps**:
- Search by app name or package ID (`org.example.app`).
- Filter using chips: **All**, **Modified**, **Direct**, and **Custom exit**.
- Toggle **Show system apps** from the `⋮` overflow menu to route or bypass system components and browsers.

### Live Per-App Custom Exits (Android 10+ / API 29+, Zero Reconnect!)

Tap any app row to open `AppRouteBottomSheet` and choose:
1. **Default VPN** — Follows the primary network and exit chosen on **Home**.
2. **Direct (Bypass VPN)** — Excludes the app from the TUN interface (queued for **Apply**).
3. **Custom exit** *(Android 10+ / API 29+)* — Pin the app to a specific **Network** (e.g., `example-mesh` vs. a work mesh) and optionally **Auto on this network** or one or more specific exits (e.g., `de-fra-1`).

Custom exit and custom network rules are pushed **live** to the gVisor/TUN stack via `Node.setAppRoutes` (`Node.setAppExitRules` UID mapping) **with zero tunnel reconnect**.

> [!NOTE]
> Android assigns UIDs per app; if multiple packages share the same `android:sharedUserId`, Dabula displays a notice in the route sheet because UID-level custom exit rules apply to all packages sharing that UID.

---

## 4. Local Mesh DNS (`100.64.250.53`) & Domain Routes

Configure split DNS and domain-based steering under **More → Domains & DNS** (`DomainRoutesBottomSheet`):

### Local Mesh DNS Toggle

- **When enabled:** Android TUN configures **`100.64.250.53`** as the tunnel DNS server. Inside the Go core, embedded MeshDNS intercepts port 53 queries inside the TUN:
  - Resolves **`*.mesh`** hostnames (for example `eu-fi-1.mesh`, `cp.example.com` if mapped, or synced mesh hosts) locally without leaking queries to public resolvers.
  - Evaluates domain routing rules and dynamically injects TTL-bounded split routes into `exit_client`.
- **When disabled:** The TUN uses fallback public DNS servers (`1.1.1.1` and `8.8.8.8` for IPv4; `2606:4700:4700::1111` and `2001:4860:4860::8888` for IPv6 profiles), and IPv4-only tunnels attach an IPv6 sinkhole ULA (`fd00:dab0::2/128` + `::/0`) to prevent IPv6 leaks.
- Toggling **Local Mesh DNS** while connected restarts the TUN once to update Android's `VpnService.Builder` DNS servers.

### Synced & Local Domain Rules

Each network maintains two sets of domain rules (applied live without reconnecting via `setDomainRoutes`):

1. **Synced rules** *(read-only, marked with a `Synced` badge)*: Pushed by your Control Plane bundle.
2. **Local domain rules**: Added on-device via **+ Add rule** for exact domains (`example.org`) or wildcards (`*.example.org`). If a local rule uses the same pattern as a synced rule, the local rule overrides it.

Each rule targets one of three actions:
- **Direct** — Route matching domain traffic outside the exit tunnel.
- **Exit group** — Steer matching domains through a synced exit group (e.g., `eu-exits`).
- **Exit IP** — Steer matching domains through a specific exit node IP (e.g., `10.100.0.2`; cannot target the network's own VPN IP).
