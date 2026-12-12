<p align="center"><img src="https://raw.githubusercontent.com/chaliraza777/ReXVPN/main/docs/assets/logo.svg" alt="ReX VPN" width="96"></p>

# 🎉 ReX VPN v1.0.0 — first public release

One Android client for your own servers: ReXUI panels, any V2Ray panel, and classic SSH injector setups — now public for everyone.

## ⬇️ Install

Download **`ReXVPN-1.0.0.apk`** below and install it. Android 8.0+ · `arm64-v8a` / `armeabi-v7a`.

> ⚠️ Coming from a test build older than v0.1.16? Those were signed with a different key — **uninstall the old build first**, then install this one (configs/settings will need re-adding). On v0.1.16 or newer, this installs as a normal update, and **Check for update** inside the app will offer it.

## 🔌 Protocols

- **VLESS** (TCP / WS / gRPC / XHTTP / HTTPUpgrade / Reality / Vision / Encryption), **VMess**, **Trojan**, **Shadowsocks**
- **SSH (WS/TLS/PROXY)** — injector-style editor: free-form payload, SNI and Host; the payload alone decides WebSocket; response status/position; proxy & TLS dropdowns with `none`; all 8 combinations (plain, WS, WS TLS, TLS, Proxy, Proxy TLS, WS Proxy, WS Proxy TLS); host-key pinning; `rexssh://` links
- **Hysteria2** (port hopping + salamander), **WireGuard**, **UDP Custom**
- **DNS tunnels** — SlowDNS (DNSTT), VayDNS, Slipstream, V2Ray + DNS
- **OpenVPN** — real OpenVPN 2.6 engine, import `.ovpn` from your panel
- **SOCKS5** and **HTTP proxy**

## ✨ Highlights

- Subscriptions with data used / limit / days left, pull to refresh
- Locked configs for providers — version-based (`rexv://` v2), only decrypted in the original-signature app; device lock, expiry, root/sniffer/virtual-app blocking
- 🎮 Game mode, per-app proxy, rules (ads/torrent block, direct lists), proxy tethering with optional password
- Auto reconnect, ping + continuous ping, live speed/session data, widget + Quick Settings tile, light & dark theme
- No ads, no analytics, no account. Configs encrypted on the phone; IPv6 tunnelled or blocked
- Separate signing key for ReX VPN, obfuscated (R8) release build, 112 unit tests green

## 🐞 Known limitations

- Locked configs are obfuscation/access control, not unbreakable secrecy — a skilled reverse engineer can patch the checks.
- Shadowsocks SIP003 plugin configs import but cannot connect through the Xray core yet.
- Not on the Play Store — install the APK from here and allow "install unknown apps" if Android asks.

## 💬 Found a bug?

Please [open an issue](https://github.com/chaliraza777/ReXVPN/issues) with your Android version, the protocol you used, and the app log if possible — **remove passwords and server details before posting**. We'll fix bugs together. ❤️

*ReX VPN is a client for servers you own or are allowed to use. Please follow the laws that apply to you.*
