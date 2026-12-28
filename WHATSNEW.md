# ReX VPN v1.0.36

- **VLESS, VMess and Trojan with payload and HTTP proxy.** Two new buttons in the config form: Payload, HTTP proxy, or both. Works with every TCP transport (TCP, WebSocket, gRPC, XHTTP, HTTPUpgrade), with TLS and Reality
- **Payload types** to choose from, now for SSH and V2Ray too: Simple, Connection upgrade, Browser, Full WebSocket, Full address, Split, CONNECT. Or write your own
- **Proxy login**: username and password for the HTTP proxy, also for SSH and OpenVPN. `user:pass@host:port` can be pasted into the address box
- **Shorter form**: Transport and Security side by side
- **Network test** in the side menu: host (HTTP, HTTPS), DNS speed, TCP and UDP ports, ping with loss and jitter, SNI and TLS with the certificate, DNSTT resolvers, MTU, IPv6. On your real Wi-Fi or mobile data, with the reason and what to do
- **DNS from Settings is now used with OpenVPN too**, a dead first server no longer makes pages hang, and the default is Cloudflare (1.1.1.1). Servers that you wrote yourself stay
- **Leak test**: no false alarm with SSH any more
- **Small fixes**: a config made while connected no longer takes the place of the running one at the next reconnect; a mistake in the form is told instead of saving a broken config; an unreadable pattern in Rules no longer stops the VPN from starting; no empty backup file when Android closed the app meanwhile
- Everything else is the same as in v1.0.35. Your configs and settings stay
