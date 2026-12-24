# ReX VPN v1.0.32

- **New look**: a new purple icon, clearer icons and colours on every screen, smaller text and tighter spacing. Everything is still where it was; Settings are sorted into groups
- **A logo for each state** in the status bar: connecting, connected, reconnecting, no internet and game mode each have their own
- **Notification**: name, state, flag and three boxes for Proxy, Direct and Total, with Switch, Reconnect and Stop
- **New toggles**: the quick panel tile and the home screen toggle show the state, and there is a wide home screen toggle with the config name
- **Hold the app icon** for Connect, Switch and Game mode
- **Faster first page** with HTTP proxy, VLESS and Trojan configs on port 80
- **Your configs stay safe** when the phone's secure storage is busy: the list comes back by itself
- **Never gives up**: a VPN that worked stays on by itself. Without internet it waits, and it goes on within seconds when the internet is back, however long that took
- **Lock and unlock**: right after unlock the app checks the connection and repairs it at once. If the phone itself stopped the app, the log says so
- **Switching between Wi-Fi and mobile data** starts clean on the new network, so apps do not hang on old connections
- **Connect and Ping** never wait for a subscription update, and Update all is faster
- **VayDNS**: query length 200 by default (a value in the link or your own choice stays)
- **Closed notification** shows name, Proxy, Direct and total data too, and "No internet" when there is none
- **SSH and DNS tunnels**: a paused video or a slow download no longer stops every other website and app
- **HTTP proxy**: websites load every time, also when the answers arrive together on mobile data
- **Hysteria2** links with a self-signed certificate and no pin connect too
- **SSH and OpenVPN** try again when the server still counts the old session, instead of stopping with "wrong password"
- **Battery**: asks once to be allowed to run while the phone is locked
- **Switch list**: slide left or right for the next group, like on the main screen
- **Lighter**: with a long config list the app needs far less CPU and memory while connected, most of all with the screen off
- **Safer**: other apps on the phone can not use the VPN through its inner ports, and the hotspot ports answer only devices on your hotspot or Wi-Fi
- The main screen opens on the group you chose in Switch, and the connection time is always shown whole
- Usage on the cards counts every byte once; Ping all keeps its results when the list refreshes

# v1.0.31

- **Steadier connections**: OpenVPN stays up when you lock and unlock the phone, and small network changes no longer restart the VPN
- **WireGuard and HTTP proxy** configs connect and open websites
- **Subscriptions screen** with Update all, usage, sharing, and automatic updates
- **Smoother app**: config list, logs and Ping all

## Connections

- **Switching configs** shows "Switching…" until the new one is up; a tap on the connected config does nothing
- **STOP means stop**: nothing turns the VPN back on after you stopped it
- **Reconnect**: a dead server stops after your chosen number of tries; a wrong OpenVPN password stops with a clear message
- **SSH**: WebSocket modes follow what the server speaks; a silent server fails within 35 seconds with a reason
- **SOCKS5**: quiet connections such as chats and notifications stay open, and website names are looked up by the server
- **Games over SSH / SOCKS**: long sessions stay clean
- **VayDNS**: the query length is also read from links; **Slipstream** uses its engine's own keep-alive
- **Default DNS** is 8.8.8.8 and 8.8.4.4 (your own choice stays)

## Configs and subscriptions

- **Paste, QR and import** take you to what you added, and it blinks
- **Subscriptions** in the side bar: update, share, edit or delete each one; automatic update every 1440 minutes, or the time you set
- A refresh keeps your order, your chosen config and its usage; deleted configs stay deleted
- **Edit the connected config** or a connection setting, then tap **Apply** to reconnect with it

## App

- **Ping** in the bottom bar, on the card and in the log is the same number
- **Logs** start clean at every connection; OpenVPN shows each step
- **New look**: pure white and pure black themes
- **Updates** keep the APK in your Download folder, go on after a lost connection, and check the file before installing
- **Proxy tethering** shows its SOCKS5 and HTTP addresses, with ports you can change and no password
- **Less battery** with the screen off
- The kill switch and the speed test are gone; Android's own Always-on VPN setting is linked in Settings

## Privacy and safety

- Username, password and TLS SNI never show in the log
- Configs are always saved encrypted, with a message on the screen if the phone's secure storage has a problem
- The end date of a locked config follows real internet time
- Every build contains every protocol's engine, built from exact pinned versions
