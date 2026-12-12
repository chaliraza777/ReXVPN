# ReX VPN v1.0.0

First release of ReX VPN, the successor to ReX Tunnel (installs side-by-side, `com.rex.vpn`).

- New SSH modes: **SSH WS, SSH WS TLS, SSH TLS, SSH Proxy, SSH WS Proxy, SSH WS Proxy TLS**, with optional payload, WebSocket path/Host, SNI, HTTP proxy, host-key pinning and `rexssh://` share links.
- All ReX Tunnel protocols kept: VLESS, VMess, Trojan, Shadowsocks, Hysteria2, WireGuard, UDP Custom, SlowDNS/VayDNS/Slipstream, V2Ray + DNS, OpenVPN, subscriptions.
- Security: subscription certificate fingerprint confirmation (no silent trust), deep-link import confirmation, protected VPN toggle, proxy tethering always needs a login, configs encrypted on the phone, OpenVPN directive allowlist, IPv6 tunnelled or blocked, temporary credential files deleted on disconnect, honest locked-config wording (obfuscation, not strong secrecy).
