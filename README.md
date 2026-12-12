<p align="center">
  <img src="docs/assets/banner.svg" alt="ReX VPN" width="100%">
</p>

<p align="center">
  <a href="https://github.com/chaliraza777/ReXVPN/releases/latest"><img src="https://img.shields.io/github/v/release/chaliraza777/ReXVPN?label=latest%20release&color=3B2FC9" alt="Latest release"></a>
  <a href="https://github.com/chaliraza777/ReXVPN/releases"><img src="https://img.shields.io/github/downloads/chaliraza777/ReXVPN/total?color=5EEAD4&label=downloads" alt="Downloads"></a>
  <a href="https://github.com/chaliraza777/ReXVPN/actions/workflows/build.yml"><img src="https://github.com/chaliraza777/ReXVPN/actions/workflows/build.yml/badge.svg" alt="Build status"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/chaliraza777/ReXVPN?color=9B6CF6" alt="License: MIT"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 8.0+">
</p>

<p align="center"><b>A fast, open-source Android VPN client for servers you own or are allowed to use</b> —<br>
ReXUI panels, any V2Ray panel, and classic SSH injector setups, all in one small app.<br>
Light &amp; dark theme · No ads · No analytics · No account needed<br>
<b>Latest public release: v1.0.7</b></p>

---

## ⬇️ Download

Get the latest signed APK (currently **v1.0.7**) from the [**Releases**](https://github.com/chaliraza777/ReXVPN/releases/latest) page and install it. The in-app **Check for update** offers new public versions as they are published, and updates install normally over any v0.1.16-or-newer build — your configs and settings stay.

- Android 8.0 (SDK 26) or newer · `arm64-v8a` and `armeabi-v7a`
- ReX VPN (`com.rex.vpn`) installs side-by-side with ReX Tunnel

> Note: very old builds before v0.1.16 were signed with a different key — uninstall those first, then install the current release (in-app configs/settings will need re-adding).

## 🆕 What's new in v1.0.7

- **In-app update popup** — new version available? A popup on launch shows the version + highlights (Update now / Later / Skip this version).
- **Smooth swipe between configs and logs** — no more splash/flash, one swipe moves one page, dots glide with your finger.
- **Logs clear with the app** — disconnect and clear the app from recents and the log is wiped (a live VPN keeps its log).
- **Battery-friendly notification** — the animated wave is gone; one elegant static gradient line sits under the live ↓ ↑ speed, updates pause while the screen is off, and unchanged content is never reposted.
- **Selected config green border** — the chosen config's card gets a clear green border in the main list and Switch popup.
- From v1.0.6: readable notification text in dark and light.
- From v1.0.4: **professional glass UI + connect pill**, country flag in notification/Switch popup.

- **Professional glass UI + connect pill** — light glassmorphism, smooth animations, one pill with a round button, live ↓/↑ speed and Usage below it; **country flag** in the notification card and Switch popup, and a **battery-friendly notification card** with flag, live speed and an elegant gradient line.
- From v1.0.3: **UDP for games, voice and video over SSH and SOCKS** via badvpn-udpgw — **Settings → UDPGW port**, default **7300**, probed for real on connect; coloured panel banner in logs.
- **Panel server banner in colour** in the connection log (🚀 ReXUI Panel 🚀), with safe HTML parsing — no raw tags, no WebView.
- From v1.0.2: **country flag** beside the share button on every config, **NetMod-style detailed SSH SSL/WebSocket logs**, **subscription Edit** (name and link together), and a fixed **Switch** popup for changing configs from the widget/shortcut.

## ✨ Highlights

- **Every major protocol in one app** — no juggling five different clients
- **Injector-style SSH** like NetMod / HTTP Custom: free-form payload, SNI and Host — write anything, on any domain
- **Subscriptions** with data used / limit / days left, pull to refresh; long-press to edit name and link
- **Country flag** on every config row, and **detailed connection logs** (SSL/TLS, WebSocket payload, server banner, UDP and proxy-tethering info)
- **Locked configs** for providers, bound to the original app signature and format version
- **UDP over SSH/SOCKS (UDPGW)** for games and calls, with a configurable port in Settings
- **Game mode**, per-app proxy, proxy tethering, rules, widget + Quick Settings tile, Switch popup
- **Private by default** — configs encrypted on the phone, IPv6 tunnelled or blocked, no trackers

## 🔌 Protocols

Everything runs straight to **your own server**.

| Group | Types |
|-------|-------|
| **V2Ray** | VLESS (TCP / WS / gRPC / XHTTP / HTTPUpgrade / Reality / Vision / Encryption), VMess, Trojan, Shadowsocks |
| **SSH** | **SSH (WS/TLS/PROXY)** — one entry, injector-style editor. Plain SSH, WS, WS TLS, TLS, Proxy, Proxy TLS, WS Proxy, WS Proxy TLS |
| **UDP** | Hysteria2 (port hopping + salamander), WireGuard, UDP Custom |
| **DNS tunnels** | SlowDNS (DNSTT), VayDNS, Slipstream, V2Ray + DNS |
| **OpenVPN** | Import the `.ovpn` file from your panel — real OpenVPN 2.6 engine, safe directives only |
| **Proxy** | SOCKS5, HTTP proxy |

### SSH, the injector way

The SSH editor looks like the tools you already know: Remarks, Address, Port, Username, Password, **Payload (HTTP Request Header)**, Response status, Response position, Proxy type (`none`/`http`), TLS type (`none`/`tls`), and Skip TLS verification at the end.

- **The payload alone decides WebSocket** — write a payload and WS is on by itself; leave it empty and there is no WS. No WS button, no WS path/Host fields to fight with.
- Payload, SNI and Host are **fully free-form** — any hostname, any domain.
- Payload placeholders: `[protocol]` `[method]` `[crlf]` `[cr]` `[lf]` `[host]` `[port]` `[host_port]` `[proxy_host]` `[proxy_port]` `[proxy_host_port]` `[split]`
- Response status / position are honoured for real, not faked.
- SSH host keys are pinned on first use; a changed key is refused.
- **UDP over SSH / SOCKS (UDPGW)** — game, voice and video UDP is relayed through badvpn-udpgw on your server (`127.0.0.1:7300` by default; change it in **Settings → UDPGW port**, applies to protocol SOCKS and SSH). The log probes it for real on connect: *"INFO: server support UDP…"* only appears when a UDP datagram round-trips.
- Panel server banners in the log render **in colour** (the HTML panels send is parsed safely — no WebView, no scripts).
- Share configs as `rexssh://` links.

## 🧰 Features & tools

- **Add configs any way** — paste a link, scan a QR, import a file, "Open with", or add a **subscription** (its own tab, pull to refresh). Anything arriving from a link or another app asks for confirmation first.
- **Auto reconnect** (on by default): retries every 3 s, reconnects in about a second when Wi-Fi ↔ mobile data changes, and by itself when the server stops answering. **Disconnect always stops every engine.**
- **🎮 Game mode** — low-ping settings in one tap (Mux / Fragment off, UDP never blocked, MTU 1400, live ping).
- **Ping** every config, or continuous ping (⚡) in the log. Live **speed + session data** in the notification.
- **Rules** — block ads / torrent, Saudi / Pakistan sites direct, plus your own direct / block / always-VPN site lists.
- **Per-app proxy**, connect on start, **Rex Toggle widget**, **Quick Settings tile**, app-icon shortcuts.
- **Proxy tethering** — share the tunnel over your hotspot/Wi-Fi, with a **Require password** on/off toggle (default off; the app warns you when the proxy is open to the hotspot — turn it on to require the generated login).
- Edit every field by hand; Host and SNI are free, NetMod / HTTP Custom style.

## 🔐 Locked configs (for providers)

Export a config with the server details hidden from normal users, and optionally lock it to a device, set an expiry, or block root / packet sniffers / virtual apps.

- Locked files are **version-based** (`rexv://`, format v2) and are only decrypted in the **original-signature** APK — the signing-certificate fingerprint is checked before decrypting, so a re-signed or modded build never sees the server details and connecting is refused.
- ReX Tunnel locked files (`rext://`) and old-version locked files do not run in ReX VPN — re-export them from this app.
- Honest note: this is obfuscation and access control, not strong secrecy — the key ships inside the APK, so a skilled reverse engineer can patch the checks. It keeps honest users honest; don't treat it as unbreakable.

## 🛡️ Security & privacy

- No ads, no analytics SDKs, no account, no tracking. See [PRIVACY.md](PRIVACY.md).
- Configs and subscription URLs are stored **encrypted** on the phone (Android Keystore AES-GCM); `allowBackup` is off and cleartext traffic is disabled.
- Local proxy ports stay closed unless proxy tethering is on. IPv6 is tunnelled or blocked, never leaked.
- Self-signed subscription panels ask you to confirm the certificate fingerprint before it is pinned — never silently trusted.
- OpenVPN configs are cleaned through a directive allowlist (external credential files and scripts are stripped).
- Release builds are obfuscated with R8; the mapping file is not published.
- Found a security issue? See [SECURITY.md](SECURITY.md).

## 🚀 For providers (ReXUI)

ReXUI panels hand these configs out ready-made — add your subscription link in the app and everything fills in. Any standard V2Ray subscription works too.

## 🛠️ Build from source

GitHub Actions builds the APK ([`.github/workflows/build.yml`](.github/workflows/build.yml)): it pulls the Xray core ([AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite)) and builds the DNS-tunnel engines (dnstt, VayDNS, Slipstream), the UDP Custom client and OpenVPN (with OpenSSL, Android build) from source. Unit tests run on every build.

- Every push to `main` → unit tests + APK as a run artifact (debug-signed if no signing secret is set).
- `[release]` commit → public release, version from the [`VERSION`](VERSION) file. A release build **fails** without the `SIGNING_KEY` secret (`password|base64(keystore)`, key alias `rexvpn` — ReX VPN has its own separate signing key, different from ReX Tunnel's, added by the repo owner in GitHub → Settings → Secrets). A debug-signed APK is never published as a release.

### SSH link format

`rexssh://<mode>/<user>:<pass>@<host>:<port>?proxy=<phost>:<pport>&path=/&host=<host-header>&sni=<sni>&payload=<url-encoded>&resp=<status>&rpos=pre_request&raw=1&insecure=1&hk=<SHA256:fingerprint>#<name>`

Modes: `ssh` (plain), `ws`, `wstls`, `tls`, `proxy`, `proxytls`, `wsproxy`, `wsproxytls`. `resp=` is the expected response status (e.g. `200 Connection established`); `rpos=pre_request` reads the response between `[split]` parts (default `post_request`). `raw=1` means plain SSH after the WebSocket upgrade headers (no WS framing), for servers that work that way. New SSH configs default to skip-TLS-verification ON (`insecure=1`); turn it off in the editor to verify the certificate against the SNI name.

### Roadmap (not yet implemented)

Smart connect (fastest server), failover to a backup server, kill switch, in-app IP/DNS leak test, Urdu/Arabic languages, encrypted config backup, subscription expiry reminders.

## 🤝 Contributing & bug reports

Found a bug or have an idea? Open an [**issue**](https://github.com/chaliraza777/ReXVPN/issues) — include your Android version, the protocol you used, and the app log if you can (**remove passwords and server details before posting**). Pull requests are welcome.

## 📄 License & credits

ReX VPN's own code is released under the [MIT License](LICENSE). Bundled engines keep their own licenses — see [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).

Xray core via [AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite) · [OpenVPN 2.6](https://github.com/OpenVPN/openvpn) with [OpenSSL](https://github.com/openssl/openssl) · DNS tunnels: [dnstt](https://www.bamsoftware.com/software/dnstt/), VayDNS, Slipstream · SSH via [JSch (mwiede)](https://github.com/mwiede/jsch) · Hysteria via [apernet/hysteria](https://github.com/apernet/hysteria)

> ReX VPN is a client for connecting to servers you own or are allowed to use. You are responsible for how you use it and for following the laws that apply to you.
