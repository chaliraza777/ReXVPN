# ReX VPN — test pre-release

## New in this build: free Host / SNI

Host and SNI are now **completely free**, NetMod / HTTP Custom style. Write any hostname you like, on any domain — the old "Host and SNI can only be your own server" restriction is gone, for the six SSH modes and for VLESS / VMess / Trojan / SOCKS5 / HTTP proxy configs too.

- The SNI you type is sent exactly as entered, and the TLS certificate is verified against that SNI name.
- The Host header you type is sent exactly as entered in WebSocket modes.
- Only basic sanity is checked (a hostname without spaces), so links and headers can't break.

Please re-test the SSH modes with your own Host / SNI values against a real server and report what works. If your server speaks plain SSH right after the WebSocket upgrade instead of WebSocket framing, enable the **raw** option and mention which way worked.

## Included

- Six SSH modes: **SSH WS, SSH WS TLS, SSH TLS, SSH Proxy, SSH WS Proxy, SSH WS Proxy TLS** — username/password, proxy host/port, WebSocket path and Host header, SNI, optional payload (with `[crlf]`, `[host]`, `[port]`, `[host_port]`, `[proxy_host]`, `[proxy_port]`, `[split]` placeholders), SSH host-key pinning, and `rexssh://` share links.
- All ReX Tunnel protocols kept: VLESS, VMess, Trojan, Shadowsocks, Hysteria2, WireGuard, UDP Custom, SlowDNS/VayDNS/Slipstream, V2Ray + DNS, OpenVPN, subscriptions.
- Security fixes: subscription certificate fingerprint confirmation (no silent trust), deep-link import confirmation, protected VPN toggle, proxy tethering always needs a login, configs encrypted on the phone, OpenVPN directive allowlist, IPv6 tunnelled or blocked, temporary credential files deleted on disconnect, honest locked-config wording (obfuscation, not strong secrecy).
- Installs side-by-side with ReX Tunnel (`com.rex.vpn`), so your old app and configs stay untouched. Signed with the original key.

## Known limitations

- The six SSH modes still need testing against real servers — that's what this pre-release is for. Expect rough edges.
- Old ReX Tunnel locked configs do not carry over to ReX VPN.
- This is a test pre-release, not a stable release.
