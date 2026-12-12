# ReX VPN — test pre-release

## New in this build: payload decides WS (no WS button, no path/Host fields)

- **SSH editor, injector layout**: Remarks, Address + Port, Username, Password, **Payload (HTTP Request Header)**, Response status, Response position, Proxy type (none/http), TLS type (none/tls, SNI field when tls), and **Skip TLS verification at the very end** (ON by default for new configs).
- **No WS button**: payload likho to WebSocket khud on ho jata hai; payload empty rakho to WS nahi hoga. The payload alone decides WS.
- **No WS path / Host header fields** anymore — the payload is the visible way to control the WS request. Old saved WS configs and old `rexssh://` links still load and connect; opening an old WS config with no payload shows its saved path/Host folded into a default payload, so it stays WS until you delete the payload.
- Free SNI/payload, response status/position, locked-config original-signature gate and all previous security stay as in v0.1.11.

Please test: write a payload and confirm WS connects by itself, clear the payload and confirm plain/TLS/proxy SSH still connects, and open an old WS config to check the default payload appears.

## Included

- All ReX Tunnel protocols kept: VLESS, VMess, Trojan, Shadowsocks, Hysteria2, WireGuard, UDP Custom, SlowDNS/VayDNS/Slipstream, V2Ray + DNS, OpenVPN, subscriptions.
- Installs side-by-side with ReX Tunnel (`com.rex.vpn`), so your old app and configs stay untouched. Signed with the original key.

## Known limitations

- SSH combinations still need testing against real servers — that's what this pre-release is for. Expect rough edges.
- Old ReX Tunnel locked configs do not carry over to ReX VPN.
- This is a test pre-release, not a stable release.
