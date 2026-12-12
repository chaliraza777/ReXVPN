<p align="center"><img src="https://raw.githubusercontent.com/chaliraza777/ReXVPN/main/docs/assets/logo.svg" alt="ReX VPN" width="96"></p>

# ReX VPN v1.0.3 — UDP over SSH/SOCKS (UDPGW) + coloured panel banner 🎮

A proper public update (not a test build):

- **UDP for games, voice and video over SSH and SOCKS** — UDP traffic is relayed through badvpn-udpgw on your server, NetMod-style. New **Settings → UDPGW port** (default **7300**, applies to protocol SOCKS and SSH) if your server runs udpgw on another port.
- **Honest UDP log lines** — on connect the app probes udpgw for real (a DNS datagram round-trip) and logs *"INFO: server support UDP, suitable for connections such as game, voice/video call, etc"* only when it works; otherwise it says udpgw is unreachable on that port.
- **Panel server message in colour** — the HTML banner your panel sends (🚀 ReXUI Panel 🚀) now renders coloured in the log instead of showing raw `<font>` tags. Copying the log copies clean plain text.
- Configs without remarks now log their real name (SSH username / server) instead of "config".

Your server needs **badvpn-udpgw** listening on `127.0.0.1:7300` for SSH/SOCKS UDP (most SSH panels already run it). TCP works either way.

## ⬇️ Install / update

Download **`ReXVPN-1.0.3.apk`** below. Android 8.0+ · `arm64-v8a` / `armeabi-v7a`. On v0.1.16 or newer this installs as a normal update — **Check for update** inside the app will offer it too, and your configs and settings stay.

> ⚠️ Coming from a test build older than v0.1.16? Those were signed with a different key — **uninstall the old build first**, then install this one.

VLESS · VMess · Trojan · Shadowsocks · SSH (WS/TLS/PROXY) injector · Hysteria2 · WireGuard · OpenVPN · DNS tunnels · SOCKS5/HTTP · subscriptions · locked configs · per-app proxy · game mode. No ads, no analytics, no account.

## 💬 Found a bug?

Please [open an issue](https://github.com/chaliraza777/ReXVPN/issues) with your Android version, the protocol you used, and the app log if possible — **remove passwords and server details before posting**. We'll fix bugs together. ❤️

*ReX VPN is a client for servers you own or are allowed to use. Please follow the laws that apply to you.*
