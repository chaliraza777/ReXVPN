# Steps for every build

## 1. Done by GitHub, every time

Every `[beta]` and `[release]` build must pass these on Android 14 and Android 16. One ❌ and the build is **not** published.
They run next to the APK build ([`phone-check.yml`](../.github/workflows/phone-check.yml), [`tools/phone/check.py`](../tools/phone/check.py)).

| | Step |
|---|---|
| **Update** | Installs over the last public version · configs, data used and the chosen config are kept |
| **Every protocol** | SSH, SSH WebSocket, SSH WebSocket + TLS, SSH TLS, SSH through an HTTP proxy (with the fast and the classic engine), VLESS, VLESS Reality, VMess, Trojan, Shadowsocks, Hysteria2, WireGuard, UDP Custom, SlowDNS, VayDNS, V2Ray + DNS, OpenVPN, SOCKS5, HTTP proxy: connects and a website opens within 15 s · the update check answers |
| **SSH, packed in every way** | 30 combinations of SSL, WS, WS TLS, HTTP proxy and payload (WebSocket frames or plain SSH, split payload, proxy that wants CONNECT or takes the payload), OpenSSH and Dropbear: connects, a website opens, 6 MB go there and back with every byte right · wrong password is told clearly · server drops the connection. The fast engine on Android 14, the classic one on 16 |
| **Games and calls** | UDP through SSH, SSH WebSocket + TLS and VLESS |
| **Update download** | The whole APK through the VPN, and with OpenVPN over the normal internet · app swiped away while it downloads |
| **Staying connected** | Switch to another config and back · phone locked · airplane mode on and off · the server drops the connection |
| **Off means off** | Stop: the VPN is gone · the update check still works · no crash |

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
