# ReX VPN — test pre-release

## New in this build: one SSH (WS/TLS/PROXY) entry + tighter locked configs

- **One SSH entry**: the protocol list now has a single **SSH (WS/TLS/PROXY)**. Inside, injector-style dropdowns pick the combination — **WebSocket** none/ws, **TLS type** none/tls, **Proxy type** none/http (none everywhere = plain SSH). Old saved configs and old `rexssh://` links load and edit with the dropdowns set correctly.
- **SNI / Host / Payload fully free** for all modes, NetMod / HTTP Custom style. Payload placeholders: `[protocol]` `[method]` `[crlf]` `[cr]` `[lf]` `[host]` `[port]` `[host_port]` `[proxy_host]` `[proxy_port]` `[proxy_host_port]` `[split]`.
- **Response status / Response position** dropdowns like the injector apps: expected status (101 / 200 Connection established / 200 OK / 302 / Any) is checked against the server response; `pre_request` reads the response between `[split]` payload parts, `post_request` after the whole payload.
- **Skip TLS verification is ON by default** for new SSH configs (toggle in the editor; existing configs keep their saved value). A warning is logged when verification is skipped.
- **Locked configs tightened**: a locked/exported config is only decrypted in the original-signature APK — the signing-certificate fingerprint is checked before decrypting, so a re-signed/modded build never sees the server details and connecting is refused. Locked configs also can't be created in a modded build, are never exported in plain form, and their server/credentials/payload are masked in logs. Honest note: client-side checks raise the bar; a skilled reverse engineer can still patch them.
- **Security pass**: sensitive clipboard flag for copied links, size caps on imported files/subscriptions/update check, update download link restricted to this repo, plus the existing protections (encrypted storage, no backup, cleartext off, protected toggle intents, authenticated proxy tethering, OpenVPN allowlist, IPv6 tunnelled or blocked).
- **Logo fix**: the side-panel (☰ menu) header logo no longer shows square corners sticking out of its rounded chip.

Please test the SSH dropdown combinations against a real server and report what works, especially WS framing vs the **raw** option and payload response handling.

## Included

- All ReX Tunnel protocols kept: VLESS, VMess, Trojan, Shadowsocks, Hysteria2, WireGuard, UDP Custom, SlowDNS/VayDNS/Slipstream, V2Ray + DNS, OpenVPN, subscriptions.
- Installs side-by-side with ReX Tunnel (`com.rex.vpn`), so your old app and configs stay untouched. Signed with the original key.

## Known limitations

- SSH combinations still need testing against real servers — that's what this pre-release is for. Expect rough edges.
- Old ReX Tunnel locked configs do not carry over to ReX VPN.
- This is a test pre-release, not a stable release.
