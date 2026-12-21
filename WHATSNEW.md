# ReX VPN v1.0.31 🔧

- **SSH WebSocket modes work again**: after the payload the app now sees whether the server speaks plain SSH or WebSocket and follows it; with a proxy the payload goes to the proxy first (CONNECT first only if the proxy refuses)
- **Updates go through the VPN** while it is connected, never around it; an older build is never offered (Test updates on = newest pre-release, off = newest public release); one download at a time; the file must carry ReX VPN's signature
- **Proxy tethering without a password**: turn it on, the SOCKS5 and HTTP addresses show below it, ports can be changed
- **Reconnect**: a dead server stops after Reconnect tries; after a subscription refresh the new config is used; "Connecting" no longer sticks while traffic runs; network changes reconnect on IPv6-only data too; faster server check; a wrong OpenVPN password stops with a clear message
- **Subscriptions**: refresh keeps your order and your chosen config, configs of one server never swap, deleted configs stay deleted, one refresh at a time
- **Switch**: the Default list shows every config when "All configs in Default" is on
- **Editor**: the Link line follows what you type, long payloads wrap downward, wrong numbers are refused
- **Fixes**: no crash from late background work, rotation keeps unsaved changes, correct log times, the speed test proxy always goes away, OpenVPN export keeps a saved login, WakeLock on by default, button names for screen readers, stronger original-app and signature checks
