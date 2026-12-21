# ReX VPN v1.0.31 🔧

- **SSH WebSocket modes work again**: after the payload the app sees whether the server speaks plain SSH or WebSocket and follows it; if it had to guess and the server does not answer within a few seconds, it tries the other way at once (no long wait) and remembers what worked. With a proxy the payload goes to the proxy first (CONNECT first only if the proxy refuses)
- **Updates only through the VPN** while it is on (never around it); an older build is never offered, also when GitHub's update list can not be reached (Test updates on = newest pre-release, off = newest public release); one download at a time, with a size and time limit; the file must carry ReX VPN's signature
- **Kill switch removed**: a drop always ends cleanly, and nothing starts the VPN again after you stop it
- **Proxy tethering without a password**: turn it on, the SOCKS5 and HTTP addresses show below it, ports can be changed
- **Reconnect**: a dead server stops after Reconnect tries (network changes count too); after a subscription refresh the new config is used; "Connecting" no longer sticks while traffic runs; a wrong OpenVPN password stops with a clear message
- **Reconnect to apply**: change a connection setting while connected and a bar slides up from the bottom; tap Apply and the VPN reconnects with everything new (MTU, DNS and the app list included)
- **Subscriptions**: refresh keeps your order and chosen config; usage stays on the right config even when names are the same; deleted configs stay deleted
- **New look**: pure white / pure black backgrounds with black / white text, easy to read
- **Smoother logs** and **less battery**: fewer wake-ups with the screen off, lighter keep-alives
- **Every protocol in every build**: a build stops if any engine (Xray, UDP Custom, dnstt, VayDNS, Slipstream, OpenVPN) is missing; build tools and engines pinned to exact versions
- **Speed test removed**
- **Private logs**: the SSH username, password and TLS SNI never show in the log
- **Locked configs**: the end date can not be dodged by turning the phone clock back
- **Fixes**: per-app mode refuses when none of the chosen apps is installed, server flag lookups go through the VPN, locked configs need the real key, OpenVPN export keeps a saved login
