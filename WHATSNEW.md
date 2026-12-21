# ReX VPN v1.0.31 🔧

- **SSH WebSocket modes work again**: after the payload the app sees whether the server speaks plain SSH or WebSocket and follows it; if it had to guess and the login fails, it tries the other way once and remembers what worked. With a proxy the payload goes to the proxy first (CONNECT first only if the proxy refuses)
- **Updates only through the VPN** while it is on (never around it); an older build is never offered (Test updates on = newest pre-release, off = newest public release); one download at a time; the file must carry ReX VPN's signature
- **Kill switch removed**: a drop always ends cleanly, and nothing starts the VPN again after you stop it
- **Proxy tethering without a password**: turn it on, the SOCKS5 and HTTP addresses show below it, ports can be changed
- **Reconnect**: a dead server stops after Reconnect tries (network changes count too); after a subscription refresh the new config is used; "Connecting" no longer sticks while traffic runs; a wrong OpenVPN password stops with a clear message
- **Settings apply at once**: connection settings reconnect the VPN straight away
- **Subscriptions**: refresh keeps your order and chosen config; usage stays on the right config even when names are the same; deleted configs stay deleted
- **New look**: pure white / pure black backgrounds with black / white text, easy to read
- **Smoother logs** and **less battery**: fewer wake-ups with the screen off, lighter keep-alives
- **Safer builds**: build tools and engines pinned to exact versions, test builds show the same version as their notes (1.0.31-beta)
- **Fixes**: per-app mode refuses when none of the chosen apps is installed, server flag lookups go through the VPN, locked configs need the real key, OpenVPN export keeps a saved login
