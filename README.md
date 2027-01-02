<p align="center">
  <img src="docs/assets/banner.svg" alt="ReX VPN" width="100%">
</p>

<p align="center">
  <a href="https://github.com/chaliraza777/ReXVPN/releases/latest"><img src="https://img.shields.io/github/v/release/chaliraza777/ReXVPN?label=latest%20release&color=5B43E0" alt="Latest release"></a>
  <a href="https://github.com/chaliraza777/ReXVPN/releases"><img src="https://img.shields.io/github/downloads/chaliraza777/ReXVPN/total?color=5EEAD4&label=downloads" alt="Downloads"></a>
  <a href="https://github.com/chaliraza777/ReXVPN/actions/workflows/build.yml"><img src="https://github.com/chaliraza777/ReXVPN/actions/workflows/build.yml/badge.svg" alt="Build status"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-7C5CF2" alt="License: GPL-3.0"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 8.0+">
</p>

<p align="center"><b>A fast, open-source Android VPN client for servers you own or are allowed to use</b> —<br>
any V2Ray panel and classic SSH injector setups, all in one small app.<br>
Light &amp; dark theme · No ads · No analytics · No account needed<br>
<b>Android 8.0 or newer</b></p>

---

## ⬇️ Download

Get the latest signed APK from the [**Releases**](https://github.com/chaliraza777/ReXVPN/releases/latest) page and install it. The in-app **Check for update** offers new public versions as they are published, and updates install normally over any v0.1.16-or-newer build — your configs and settings stay.

- Android 8.0 (SDK 26) or newer · 64-bit phones (`arm64-v8a`), about 28 MB
- Old 32-bit phones: stay on [v1.0.33](https://github.com/chaliraza777/ReXVPN/releases/tag/v1.0.33), the last version for them
- Package `com.rex.vpn`
- Questions, bugs and ideas: [support group on Telegram](https://t.me/ReXUI_Support)

> Note: very old builds before v0.1.16 were signed with a different key — uninstall those first, then install the current release (in-app configs/settings will need re-adding).

## 📱 Screenshots

<p align="center">
  <img src="docs/screenshots/home-light.jpg" width="19%" alt="Home, light theme">
  <img src="docs/screenshots/home-dark.jpg" width="19%" alt="Home, dark theme">
  <img src="docs/screenshots/notification.jpg" width="19%" alt="Notification with Proxy, Direct and Total">
  <img src="docs/screenshots/switch.jpg" width="19%" alt="Switch list">
  <img src="docs/screenshots/settings.jpg" width="19%" alt="Settings">
</p>

## 🆕 What's new in v1.0.38

- 📶 **DNS tunnels connect again and again** — on mobile data and Wi-Fi, without airplane mode in between
- 🚀 **Parallel tunnels** — now for UDP Custom and Slipstream too, up to 5: more speed, and when one breaks the others go on
- 🔎 **A check before the connection** — finds which DNS resolvers of your config answer, and the query length your network lets through
- 🧩 **Several resolvers together** — VayDNS and the Fast engine use all resolvers of a config at once
- 🎮 **Lower ping** — in OpenVPN over TCP, and in DNS tunnels during an upload
- 🛗 **UDP Custom** lives through a moment without signal
- 🏳️ **Flags** that were wrong or old correct themselves

Everything in this version: [release notes](https://github.com/chaliraza777/ReXVPN/releases/latest)

## ✨ Highlights

- **Every major protocol in one app** — no juggling five different clients
- **Injector-style SSH** like NetMod / HTTP Custom: free-form payload, SNI and Host — write anything, on any domain
- **Subscriptions** with data used / limit / days left, a screen for all of them, **Update all** and automatic updates
- **Country flag** on every config row, and **detailed connection logs** (SSL/TLS, WebSocket payload, server banner, UDP and proxy-tethering info)
- **Locked configs** for providers, bound to the original app signature and format version
- **Fast SSH** — its own engine that follows the speed of your line, fast ciphers first, and one slow app never holds up the others
- **UDP over SSH/SOCKS (UDPGW)** for games and calls, with a configurable port in Settings
- **Parallel tunnels** for DNS tunnels and UDP Custom: up to 5 at once, one that breaks comes back by itself
- **Game mode**, per-app proxy, proxy tethering, rules, home screen toggles, Quick Settings tile, Switch popup
- **IP + DNS leak test**, **network test** and **payload generator** built in
- **Five languages**: English, Arabic, Persian, Russian and Chinese
- **Private by default** — configs encrypted on the phone, IPv6 tunnelled or blocked, no trackers

## 🔌 Protocols

Everything runs straight to **your own server**.

| Group | Types |
|-------|-------|
| **V2Ray** | VLESS (TCP / WS / gRPC / XHTTP / HTTPUpgrade / Reality / Vision / Encryption), VMess, Trojan, Shadowsocks |
| **SSH** | **SSH (WS/TLS/PROXY)** — one entry, injector-style editor. Plain SSH, WS, WS TLS, TLS, Proxy, Proxy TLS, WS Proxy, WS Proxy TLS |
| **UDP** | Hysteria2 (port hopping + salamander), WireGuard, UDP Custom |
| **DNS tunnels** | SlowDNS (DNSTT), VayDNS, Slipstream, V2Ray + DNS |
| **OpenVPN** | Import any `.ovpn` file, plain or inside SSL, WebSocket or both, login can be edited and saved — real OpenVPN 2.6 engine, safe directives only |
| **Proxy** | SOCKS5, HTTP proxy |

### SSH, the injector way

The SSH editor looks like the tools you already know: Remarks, Address, Port, Username, Password, **Payload (HTTP Request Header)**, Response status, Response position, Proxy type (`none`/`http`) and TLS type (`none`/`tls`) with SNI.

- **The payload alone decides WebSocket** — write a payload and WS is on by itself; leave it empty and there is no WS. No WS button, no WS path/Host fields to fight with.
- Payload, SNI and Host are **fully free-form** — any hostname, any domain.
- Payload placeholders: `[protocol]` `[method]` `[crlf]` `[cr]` `[lf]` `[host]` `[port]` `[host_port]` `[proxy_host]` `[proxy_port]` `[proxy_host_port]` `[split]` `[instant_split]` `[delay_split]` `[random=…]` `[rotate=…]`
- Response status / position are honoured for real, not faked.
- A server with a new SSH key (installed again) is accepted, and the log says so. To accept only one key, put it in the link: `hk=SHA256:…`
- **UDP over SSH / SOCKS (UDPGW)** — game, voice and video UDP is relayed through badvpn-udpgw on your server (`127.0.0.1:7300` by default; change it in **Settings → UDPGW port**, applies to protocol SOCKS and SSH). The log probes it for real on connect: *"INFO: server support UDP…"* only appears when a UDP datagram round-trips.
- Panel server banners in the log render **in colour** (the HTML panels send is parsed safely — no WebView, no scripts).
- Share configs as `rexssh://` links.

## 🧰 Features & tools

- **Add configs any way** — paste a link, scan a QR, import a file, "Open with", or add a **subscription** (its own tab, pull to refresh). The app opens what you added and it blinks. Anything arriving from a link or another app asks for confirmation first.
- **Auto reconnect** (on by default): retries every 3 s, reconnects in about a second when Wi-Fi ↔ mobile data changes, and by itself when the server stops answering. Without internet it stays on and waits. Locking the phone does not touch a working connection. **Disconnect always stops every engine.**
- **🎮 Game mode** — low-ping settings in one tap (over SSH a game packet does not wait behind a download, Wi-Fi stays awake, Mux / Fragment off, UDP never blocked, MTU 1400, live ping).
- **Reconnect to apply** — change a setting while connected and one tap on **Apply** uses it.
- **Ping** every config, or continuous ping (⚡) in the log. Live **speed + session data** in the notification: Proxy, Direct and Total.
- **Rules** — block ads / torrent, Saudi / Pakistan sites direct, plus your own direct / block / always-VPN site lists.
- **Per-app proxy**, connect on start, **Rex Toggle** for the home screen (small or wide), **Quick Settings tile**, and Connect / Switch / Game mode when you hold the app icon.
- **Proxy tethering** — share the tunnel over your hotspot/Wi-Fi, as SOCKS5 and HTTP, with ports you can change. There is no password: turn it on only on a hotspot you trust.
- **Update inside the app** — works with every config: through the VPN first, over your normal internet when that is not possible. The download goes on after a lost connection, is checked before installing, and the APK stays in your Download folder.
- Edit every field by hand; Host and SNI are free, NetMod / HTTP Custom style.

## 🔐 Locked configs (for providers)

Export a config with the server details hidden from normal users, and optionally lock it to a device, set an expiry, or block root / packet sniffers / virtual apps.

- Locked files are **version-based** (`rexv://`, format v2) and are only decrypted in the **original-signature** APK — the signing-certificate fingerprint is checked before decrypting, so a re-signed or modded build never sees the server details and connecting is refused.
- Old-version locked files (`rext://`) do not run in ReX VPN — re-export them from this app.
- Honest note: this is obfuscation and access control, not strong secrecy — the key ships inside the APK, so a skilled reverse engineer can patch the checks. It keeps honest users honest; don't treat it as unbreakable.

## 🛡️ Security & privacy

- No ads, no analytics SDKs, no account, no tracking. See [PRIVACY.md](PRIVACY.md).
- Configs and subscription URLs are stored **encrypted** on the phone (Android Keystore AES-GCM); `allowBackup` is off and cleartext traffic is disabled.
- The VPN's inner ports need a random login that changes, so other apps can not use them. The proxy tethering ports are open only while you turn it on, and answer only devices on your hotspot or Wi-Fi. IPv6 is tunnelled or blocked, never leaked.
- Self-signed subscription panels ask you to confirm the certificate fingerprint before it is pinned — never silently trusted.
- OpenVPN configs are cleaned through a directive allowlist (external credential files and scripts are stripped).
- Release builds are obfuscated with R8; the mapping file is not published.
- Found a security issue? See [SECURITY.md](SECURITY.md).

## 🚀 For providers

Add your subscription link in the app and everything fills in. Any standard V2Ray subscription works.

## 🛠️ Build from source

GitHub Actions builds the APK ([`.github/workflows/build.yml`](.github/workflows/build.yml)): it pulls the Xray core ([AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite)) and builds the DNS-tunnel engines (dnstt, VayDNS, Slipstream), the UDP Custom client and OpenVPN (with OpenSSL, Android build) from source. Unit tests run on every build.

- Every push to `main` → unit tests + APK as a run artifact (debug-signed if no signing secret is set).
- `[release]` commit → public release, version from the [`VERSION`](VERSION) file. A release build **fails** without the `SIGNING_KEY` secret (`password|base64(keystore)`, key alias `rexvpn` — added by the repo owner in GitHub → Settings → Secrets). A debug-signed APK is never published as a release.

### SSH link format

`rexssh://<mode>/<user>:<pass>@<host>:<port>?proxy=<phost>:<pport>&path=/&host=<host-header>&sni=<sni>&payload=<url-encoded>&resp=<status>&rpos=pre_request&raw=1&insecure=1&hk=<SHA256:fingerprint>#<name>`

Modes: `ssh` (plain), `ws`, `wstls`, `tls`, `proxy`, `proxytls`, `wsproxy`, `wsproxytls`. `resp=` is the expected response status (e.g. `200 Connection established`); `rpos=pre_request` reads the response between `[split]` parts (default `post_request`). `raw=1` means plain SSH after the WebSocket upgrade headers (no WS framing), for servers that work that way. New SSH configs default to skip-TLS-verification ON (`insecure=1`); a link with `insecure=0` verifies the certificate against the SNI name.

### Roadmap (not yet implemented)

Smart connect (fastest server), failover to a backup server, Urdu/Arabic languages, encrypted config backup, subscription expiry reminders.

## 🤝 Contributing & bug reports

Found a bug or have an idea? Open an [**issue**](https://github.com/chaliraza777/ReXVPN/issues) — include your Android version, the protocol you used, and the app log if you can (**remove passwords and server details before posting**). Pull requests are welcome.

## 🧩 ReX family

<p align="center">
<a href="https://github.com/chaliraza777/ReXUI"><img src="https://img.shields.io/badge/ReXUI%20Panel-server%20panel-16a34a?style=for-the-badge&logo=linux&logoColor=white" alt="ReXUI Panel"></a>
<a href="https://github.com/chaliraza777/ReXUI-App"><img src="https://img.shields.io/badge/ReXUI%20App-manage%20panels-6d3df0?style=for-the-badge&logo=android&logoColor=white" alt="ReXUI App"></a>
<a href="https://github.com/chaliraza777/ReXVPN"><img src="https://img.shields.io/badge/ReX%20VPN-Android%20VPN%20app-0284c7?style=for-the-badge&logo=android&logoColor=white" alt="ReX VPN"></a>
</p>

<p align="center"><b>ReXUI Panel</b>: one-file panel for your own VPS.<br><b>ReXUI App</b>: all your ReXUI servers in one Android app.<br><b>ReX VPN</b>: this app, it connects to your server.</p>

## 📄 License

Copyright (C) 2026 Ali (chaliraza777) — free and open-source software under the [**GNU GPL v3.0**](LICENSE). Credit terms are in [NOTICE](NOTICE).

Use it, study it, improve it and share it. Keep the source open and the credit in place. 🌱

## 💜 Thanks

ReX VPN stands on the work of other open-source projects. The full list with their licenses is in [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).

> ReX VPN is a client for connecting to servers you own or are allowed to use. You are responsible for how you use it and for following the laws that apply to you.
