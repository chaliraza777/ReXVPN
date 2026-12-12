<h1 align="center">ReX VPN</h1>

<p align="center">A simple, fast, open-source VPN client for <b>your own servers</b> — ReXUI panels and any V2Ray panel.<br>Light &amp; dark theme. Android 10+.</p>

<p align="center">
<a href="https://github.com/chaliraza777/ReXVPN/releases/latest"><img src="https://img.shields.io/github/v/release/chaliraza777/ReXVPN?label=download" alt="Latest release"></a>
</p>

---

## Download

Get the latest APK from the [**Releases**](https://github.com/chaliraza777/ReXVPN/releases/latest) page and install it. Works on Android 8 (SDK 26) and newer, `arm64-v8a` and `armeabi-v7a`.

## Protocols

Everything runs straight to **your own server**. Like NetMod / HTTP Custom, the Host header, SNI and payload are fully free-form: write any hostname you like, on any domain.

| Group | Types |
|-------|-------|
| V2Ray | VLESS (TCP / WS / gRPC / XHTTP / HTTPUpgrade / Reality / Vision / Encryption), VMess, Trojan, Shadowsocks |
| Proxy | SOCKS5, HTTP proxy |
| UDP | Hysteria2 (port hopping + salamander), WireGuard, UDP Custom |
| DNS tunnels | SlowDNS (DNSTT), VayDNS, Slipstream, V2Ray + DNS |
| OpenVPN | Import the `.ovpn` file from your panel and connect (real OpenVPN 2.6 engine; safe directives only — external credential files and scripts are stripped) |
| SSH | **SSH (WS/TLS/PROXY)** — one entry, injector-style editor (Remarks, Address, Username, Password, Payload, Response status/position, Proxy type none/http, TLS type none/tls, Skip TLS verification at the end). There is no WS button and no WS path/Host fields: **the payload alone decides WebSocket** — write a payload and WS is on by itself, leave it empty and there is no WS. Combinations: plain SSH, WS, WS TLS, TLS, Proxy, Proxy TLS, WS Proxy, WS Proxy TLS. Free SNI/Host/payload, response status/position, host-key pinning, `rexssh://` links |

## Features

- **Add any way** — paste a link, scan a QR, import a file, "Open with", or add a **subscription** (its own tab, pull to refresh). Configs arriving from links or other apps ask for confirmation before they are added.
- **Subscriptions** show data used / limit / days left; each config shows its own data usage.
- **Auto reconnect** (on by default): retries every 3 s, reconnects in about a second when Wi-Fi ↔ mobile data changes, and by itself when the server stops answering. **Disconnect always stops every engine.**
- **Rules**: block ads / torrent, Saudi / Pakistan sites direct, your own site lists (direct, block, always VPN).
- **Private by default**: local proxy ports are closed unless proxy tethering is on. Proxy tethering has a **Require password** on/off toggle in Settings (default off — anyone on your hotspot/Wi-Fi can then use the proxy, and the app warns about it; turn it on to require the generated login). Configs and subscription URLs are encrypted on the phone. IPv6 is tunnelled or blocked, never leaked.
- **🎮 Game mode**: low-ping settings in one tap (Mux / Fragment off, UDP never blocked, MTU 1400, live ping).
- **Rex Toggle widget** (looks like an app icon) to connect / stop from the home screen.
- **Ping** every config, or turn on continuous ping (⚡) in the log. Live **speed + session data** in the notification.
- **Quick Settings toggle** and app-icon shortcuts to connect/stop. **Per-app proxy**, connect on start, proxy tethering.
- **Locked config export** for providers: hide server details from normal users and optionally lock to a device, set an expiry, or block root / packet sniffers / virtual apps. Locked configs are version-based (`rexv://`, format v2) and are only decrypted in the original-signature APK (signing-certificate fingerprint checked before decrypting; a re-signed/modded build never sees the server details and connecting is refused). ReXTunnel locked files (`rext://`) and old-version locked files do not run in ReX VPN — re-export them from the new app. Honest note: this is obfuscation and access control, not strong secrecy — the key ships inside the APK, so a skilled reverse engineer can patch the checks and open a locked config.
- **SSH host keys** are pinned on first use (fingerprint shown in the log); a changed key is refused. Self-signed subscription panels ask you to confirm the certificate fingerprint before it is pinned.
- Edit every field by hand; Host and SNI are free — any hostname on any domain, NetMod / HTTP Custom style.

## For providers (ReXUI)

ReXUI panels hand these configs out ready-made — add your subscription link in the app and everything fills in. Works with any standard V2Ray subscription too.

## Build

GitHub Actions builds the APK ([`.github/workflows/build.yml`](.github/workflows/build.yml)): it pulls the Xray core ([AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite)) and builds the DNS-tunnel engines (dnstt, VayDNS, Slipstream), the UDP Custom client and OpenVPN (with OpenSSL, Android build) from source. Release builds are obfuscated (R8).

- Every push to `main` → unit tests + APK as a run artifact (debug-signed if no signing secret is set).
- `[release]` commit → real release, version from the `VERSION` file. A release build **fails** without the `SIGNING_KEY` secret (`password|base64(keystore)`, key alias `rexvpn` — ReX VPN has its own separate signing key, different from ReX Tunnel's, added by the repo owner in GitHub → Settings → Secrets) — a debug-signed APK is never published as a release.
- `[beta]` commit → test pre-release `v0.1.<run>`.

ReX VPN (`com.rex.vpn`) installs side-by-side with ReX Tunnel and is signed with its own separate key. Note: builds signed with the new key cannot update over builds signed with the old key — uninstall the old-signed build first. Locked configs made for ReX Tunnel or older ReX VPN versions do not run; only current-format (`rexv://` v2) locked files work.

### SSH link format

`rexssh://<mode>/<user>:<pass>@<host>:<port>?proxy=<phost>:<pport>&path=/&host=<host-header>&sni=<sni>&payload=<url-encoded>&resp=<status>&rpos=pre_request&raw=1&insecure=1&hk=<SHA256:fingerprint>#<name>`

Modes: `ssh` (plain), `ws`, `wstls`, `tls`, `proxy`, `proxytls`, `wsproxy`, `wsproxytls` — payload (WS) × TLS type × Proxy type combinations. In the editor the payload alone decides WS (written = WS on, empty = no WS); an old WS config with no payload shows its saved path/Host folded into a default payload so it stays WS until the payload is deleted. Payload placeholders: `[protocol]`, `[method]`, `[crlf]`, `[cr]`, `[lf]`, `[host]`, `[port]`, `[host_port]`, `[proxy_host]`, `[proxy_port]`, `[proxy_host_port]`, `[split]`. `resp=` = expected response status (e.g. `200 Connection established`), `rpos=pre_request` = read the response between `[split]` parts (default `post_request`). `raw=1` = plain SSH after the WebSocket upgrade headers (no WS framing), for servers that work that way. New SSH configs default to skip-TLS-verification ON (`insecure=1`); turn it off in the editor to verify the certificate against the SNI name.

### Roadmap (not yet implemented)

Smart connect (fastest server), failover to a backup server, kill switch, in-app IP/DNS leak test, Urdu/Arabic languages, encrypted config backup, subscription expiry reminders.

## Credits

Xray core via [AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite). [OpenVPN 2.6](https://github.com/OpenVPN/openvpn) with [OpenSSL](https://github.com/openssl/openssl). DNS tunnels: [dnstt](https://www.bamsoftware.com/software/dnstt/), VayDNS, Slipstream. SSH via [JSch (mwiede)](https://github.com/mwiede/jsch).

> ReX VPN is for connecting to servers you own or are allowed to use.
