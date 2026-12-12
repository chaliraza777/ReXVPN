# ReX VPN — test pre-release

First test build of **ReX VPN**, the successor to ReX Tunnel. It installs side-by-side with ReX Tunnel (`com.rex.vpn`), so your old app and configs stay untouched. This APK is signed with the original key.

## Please test: new SSH modes

Six new SSH modes were added — please try them against a real server and report what works and what doesn't:

- **SSH WS** — SSH over WebSocket
- **SSH WS TLS** — SSH over WebSocket + TLS
- **SSH TLS** — SSH over TLS (stunnel-style, with SNI)
- **SSH Proxy** — SSH via HTTP proxy
- **SSH WS Proxy** — WebSocket through HTTP proxy
- **SSH WS Proxy TLS** — WebSocket + TLS through HTTP proxy

Each mode supports username/password, proxy host/port, WebSocket path and Host header, SNI, optional payload (with `[crlf]`, `[host]`, `[port]`, `[host_port]`, `[proxy_host]`, `[proxy_port]`, `[split]` placeholders), SSH host-key pinning, and `rexssh://` share links.

Note: if your server speaks plain SSH right after the WebSocket upgrade instead of WebSocket framing, enable the **raw** option in the config and test again — please mention which way worked for your server.

## Also included

- All ReX Tunnel protocols kept: VLESS, VMess, Trojan, Shadowsocks, Hysteria2, WireGuard, UDP Custom, SlowDNS/VayDNS/Slipstream, V2Ray + DNS, OpenVPN, subscriptions.
- Security fixes: subscription certificate fingerprint confirmation (no silent trust), deep-link import confirmation, protected VPN toggle, proxy tethering always needs a login, configs encrypted on the phone, OpenVPN directive allowlist, IPv6 tunnelled or blocked, temporary credential files deleted on disconnect, honest locked-config wording (obfuscation, not strong secrecy).

## Known limitations

- The six SSH modes have **not yet been tested against a real server** — that's exactly what this pre-release is for. Expect rough edges.
- Old ReX Tunnel locked configs do not carry over to ReX VPN.
- This is a test pre-release, not a stable release.
