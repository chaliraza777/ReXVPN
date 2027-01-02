# Steps for every build

## 0. Before every push, about 5 minutes

1. **Newest code first**: `git fetch`, and read what others changed since the last time
2. **Read the whole change once more**, line by line, own fixes too: only what was needed, and what else uses the changed code
3. **Old users**: configs, the chosen config, logins and settings from the last public version still work. A changed way to save or read links needs a unit test
4. **Stop always wins**: a change to connecting, switching or the notification must never leave the VPN on, or show "Connected", after Stop
5. **No traffic beside the VPN**: DNS and IPv6 too, also while it reconnects
6. **No secrets**: no key, password, server address or names of people in the code, the notes or the app's log. No names of our other projects in the app
7. **A new fault gets a new step or unit test**, so it can not come back
8. **On a test branch first** (`test/steps`): all steps and the unit tests pass there, then `main`
9. **`[beta]` in the commit, never `[release]`**, unless the owner said "release"

## 1. Done by GitHub, every time

Every `[beta]` and `[release]` build must pass these on Android 14 and Android 16. One ❌ and the build is **not** published.
Three phones share the steps, so it takes about half an hour. They run next to the APK build ([`phone-check.yml`](../.github/workflows/phone-check.yml), [`tools/phone/check.py`](../tools/phone/check.py)).

| | Step |
|---|---|
| **Update** | Installs over the last public version · configs, data used and the chosen config are kept |
| **Every protocol** | SSH, SSH WebSocket, SSH WebSocket + TLS, SSH TLS, SSH through an HTTP proxy (with the fast and the classic engine), VLESS, VLESS Reality, VMess, Trojan, Shadowsocks, Hysteria2, WireGuard, UDP Custom, SlowDNS, VayDNS, V2Ray + DNS, OpenVPN (also inside SSL, WebSocket and both, each with and without an HTTP proxy), SOCKS5, HTTP proxy: connects and a website opens within 15 s · the update check answers |
| **Parallel tunnels** | UDP Custom, SlowDNS and V2Ray + DNS with 5: speed, one is killed and comes back, a dead resolver does not hold up the connection, a server that allows fewer logins, one phone for the server |
| **SSH, packed in every way** | 32 combinations of SSL, WS, WS TLS, HTTP proxy and payload (WebSocket frames or plain SSH, split payload, proxy that wants CONNECT or takes the payload), OpenSSH and Dropbear: connects, a website opens, 6 MB go there and back with every byte right · wrong password is told clearly · server drops the connection. The fast engine on Android 14, the classic one on 16 |
| **V2Ray with payload / HTTP proxy** | VLESS, VMess and Trojan over TCP, WebSocket, gRPC, XHTTP, HTTPUpgrade, TLS, Vision and Reality behind an HTTP proxy (with and without login), after a payload, and both: a page, 6 MB with every byte right, UDP · a wrong proxy login is told clearly · the form keeps everything |
| **DNS** | The servers from Settings are really asked (SSH, OpenVPN, V2Ray, WireGuard, Hysteria2, UDP Custom, SOCKS5, HTTP, SlowDNS) · a dead first one does not stop pages · the leak test gives no false alarm |
| **Network test** | Every tool of the page against the test servers |
| **Games and calls** | UDP through SSH, SSH WebSocket + TLS and VLESS · game mode with SSH: UDP, and every byte right |
| **Update download** | The whole APK through the VPN, and with OpenVPN over the normal internet · app swiped away while it downloads |
| **Staying connected** | Switch to another config and back · phone locked · airplane mode on and off · the server drops the connection |
| **Other apps** | An app that knocks on every local port does not disturb OpenVPN over SSL · with SSH all UDP works (QUIC only stops with its switch in Settings), also after a long pause |
| **OpenVPN files of the panel** | Certificate, or username and password without `<cert>` / `<key>`: plain, SSL, WebSocket `/ovpn`, WebSocket + SSL · a missing or wrong login is told clearly |
| **Notification** | The card says the protocol: "SSH · Connected" |
| **Server installed again** | New SSH key: connects at once (both engines). A link with its own key (hk) takes no other server and says why |
| **+ button, side bar** | + shows all protocols, one tap opens the form · SSH engine Fast / Classic in the side bar |
| **New config** | Changing the protocol and back keeps everything typed |
| **OpenVPN form** | The payload types connect · the payload box fills in from the file, saving without a change keeps the config |
| **Login boxes** | SSH, SOCKS5 and SlowDNS: username and password in two boxes, saving keeps the login and it connects |
| **Phone in Arabic** | The screen is not turned around, numbers stay readable, SSH, VLESS, WireGuard, OpenVPN and V2Ray + DNS connect |
| **Off means off** | Stop at any moment, also while connecting or switching: it stays off · Stop, then Start at once · the VPN is gone · the update check still works · no crash |

Unit tests, the signature and "every engine is in the APK" are checked by the build itself.

## 2. By hand on a real phone, about 5 minutes

Only what a test phone can not do. Install the beta, then:

1. **Update inside the app** with the VPN on: Settings → Check for updates
2. **Your own server**, one SSH and one V2Ray config: open a website and a video
3. **Wi-Fi off → mobile data**, and back: the internet goes on within seconds
4. **WhatsApp call or a game** for one minute
5. **Lock the phone for 10 minutes**: still connected when you open it
6. Slipstream (not in the steps above) and Game mode: only when that part was changed

## 3. Publish

- All good → a commit with `[release]`, the new number in `VERSION`, the news in `WHATSNEW.md` and in the README
- Something wrong → one fix, one new beta. Not a new build for every small thing
