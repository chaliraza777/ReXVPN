# ReX VPN v1.0.37

- **Own tabs**: ⋮ → New tab. A config that you paste while your tab is open stays in it; in Default or in a subscription it goes to Default. Hold a tab to rename or delete it
- **Move tabs**: hold a tab and pull it left or right. The order stays
- **"No internet" is told**: when a config is connected but no website answers through it, the screen turns orange and says so, in the notification and the log too. Never only "Connected" any more
- **Subscriptions update through the VPN** while it is on. Your normal internet is asked only when the VPN does not reach the panel
- **Reconnect tries**: one try is one connection now. 10 means 10, not 30
- **Switching has no gap**: the VPN stays in place until the new config is ready, no app goes out without it in between
- **Network test**
  - With the VPN on the tests go through the VPN, without it over your Wi-Fi or mobile data. A button switches between both
  - Response shows every redirect, one after the other (301 → 302 → 200), and asks HTTP and HTTPS
  - Any saved config can be chosen for the test, and all results are in the five languages
  - A closed port is no longer called open in the SNI / TLS test
- **Ping all** no longer holds up updates and other tests, and can be stopped. OpenVPN over UDP is not counted as failed when its server only ignores pings
- **SlowDNS, VayDNS and V2Ray + DNS**: DoH and DoT work with a name too, like dns.google
- **Forms**: Skip TLS verification for VMess, SOCKS5 and HTTP proxy; "server:443" in the address box puts the port in its place; a window with a mistake stays open with what you typed
- **Flags**: a config behind Cloudflare no longer shows the USA. It shows the country of the server when the subscription or the connection tells it, else a cloud. WS, TLS or 50GB in a name is no longer taken for a country
- **Support group** on Telegram in the side menu
- Everything else is the same as in v1.0.36. Your configs and settings stay
