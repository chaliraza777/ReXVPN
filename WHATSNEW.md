# ReX VPN v1.0.17 — websites that would not open, fixed 🌐

- **🌐 Some websites not opening — fixed.** A site could show `ERR_CONNECTION_CLOSED` ("unexpectedly closed the connection") through ReX VPN while the same config opened it in other clients. The phone was sending the server a resolved IP address; for CDN sites that could be an IPv6 or anycast address the server cannot reach, so the connection died mid-handshake. Now the domain name itself goes to the server and it resolves the name, like other clients do — and with IPv6 off, IPv6 destinations are refused fast so the browser falls back to IPv4 instead of hanging. No leak: IPv6 still stays inside the TUN.
- **⏻ Connect button a little bigger** — easier to press, with the status/speed text still centred in the Home | Connect | Logs capsule.

## ⬇️ Install / update

Download **`ReXVPN-1.0.17.apk`** below. Android 8.0+ · `arm64-v8a` / `armeabi-v7a`. On v0.1.16 or newer this installs as a normal update — **Check for update** inside the app will offer it too, and your configs and settings stay.

> ⚠️ Coming from a build older than v0.1.16? Those were signed with a different key — **uninstall the old build first**, then install this one.

VLESS · VMess · Trojan · Shadowsocks · SSH (WS/TLS/PROXY) injector · Hysteria2 · WireGuard · OpenVPN · DNS tunnels · SOCKS5/HTTP · subscriptions · locked configs · per-app proxy · game mode. No ads, no analytics, no account.

## 💬 Found a bug?

Please [open an issue](https://github.com/chaliraza777/ReXVPN/issues) with your Android version, the protocol you used, and the app log if possible — **remove passwords and server details before posting**. We'll fix bugs together. ❤️

*ReX VPN is a client for servers you own or are allowed to use. Please follow the laws that apply to you.*
