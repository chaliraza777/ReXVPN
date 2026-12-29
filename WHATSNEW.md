# ReX VPN v1.0.36

- **VLESS, VMess and Trojan with payload and HTTP proxy.** Two new buttons in the config form: Payload, HTTP proxy, or both. Works with every TCP transport (TCP, WebSocket, gRPC, XHTTP, HTTPUpgrade), with TLS and Reality
- **Payload types** to choose from, now for SSH and V2Ray too: Simple, Connection upgrade, Browser, Full WebSocket, Full address, Split, CONNECT. Or write your own
- **V2Ray payloads go to the path /v2**, like OpenVPN to /ovpn, so a server knows that VLESS or Trojan comes next. SSH stays at /, saved configs stay as they are
- **Payload generator** in the side menu: for an HTTP proxy (CONNECT), your own server or a CDN like Cloudflare. Choose what is in it, see what goes out, test it with your config, copy it or put it into the config. More ready CONNECT payloads and two CDN ones in the list
- **How to set up payloads**: a guide in the side menu and behind the "?" next to Payload type, for V2Ray, SSH and OpenVPN, with the CDN, with an HTTP proxy, and what the errors mean. Copy, or Use in the open config. In English, Persian, Russian, Chinese and Arabic
- **Subscription update**: one tap on Update takes exactly the list the panel has now, also when it is much shorter than before. The chosen config stays chosen. The automatic update still waits when a list is suddenly much shorter
- **CONNECT (ReXUI panel proxy)**: a new payload type for VLESS and Trojan through the panel's own HTTP proxy. It is chosen by itself when the proxy and the server have the same address; a payload of your own is not touched
- **Proxy login**: username and password for the HTTP proxy, also for SSH and OpenVPN. `user:pass@host:port` can be pasted into the address box
- **Shorter form**: Transport and Security side by side
- **Network test** in the side menu, on your real Wi-Fi or mobile data, with all details, the reason and what to do:
  - Response checker: any address, method, own headers, through an HTTP proxy; status, times, all headers
  - Host with its owner and country, DNS speed and records, one or many ports, ping with loss and jitter, SNI and TLS with the certificate
  - DNSTT resolvers, route hop by hop, MTU, download and upload speed, IPv6 and UDP
- **DNS from Settings is now used with OpenVPN too**, a dead first server no longer makes pages hang, and the default is Cloudflare (1.1.1.1). Servers that you wrote yourself stay
- **Leak test**: no false alarm with SSH any more
- **Small fixes**: a config made while connected no longer takes the place of the running one at the next reconnect; a mistake in the form is told instead of saving a broken config; an unreadable pattern in Rules no longer stops the VPN from starting; no empty backup file when Android closed the app meanwhile
- **Safer**: a config with a wrong proxy address no longer connects without its proxy; the login of an OpenVPN file stays only with a file that checks its server; no open port in the phone while a certificate is read; half a subscription list is not taken at once
- Everything else is the same as in v1.0.35. Your configs and settings stay
