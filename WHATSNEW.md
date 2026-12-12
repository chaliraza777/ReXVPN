# ReX VPN — test pre-release

## New in this build: full QA pass — har protocol, har setting check ki

Ali ne kaha tha: sab protocols sandbox mein chala kar check karo, har tool/settings, check-for-update, sab fix karke pre-release karo. Ye wohi build hai.

- **Check for update fixed**: pre-releases (v0.1.x) ab update check mein nazar aayengi — pehle GitHub ka `/releases/latest` unhein chhupa deta tha, is liye update kabhi offer hi nahi hota tha. Offline/error par ab "could not check" aayega, jhoota "latest version" nahi.
- **SSH**: LF-only server responses par hang fix, keyboard-interactive (PAM) login support, host-key fingerprint formats, IPv6 proxy/Host bracketing, SOCKS error replies, stop-during-login fix.
- **VLESS/VMess/Trojan/Shadowsocks/SOCKS/HTTP/Hysteria2/WireGuard/UDP/DNS/OpenVPN**: link parsing aur outbound generation Xray se validate kiye (45 configs), passwords/keys mein `+` aur special characters ab corrupt nahi hote, gRPC authority, Reality, SS plugin, Hysteria2 pin, WireGuard reserved/keepalive, OpenVPN inline username/password aur `<connection>` blocks — sab fix.
- **Settings/tools**: auto-reconnect OFF ab asal mein off rehta hai, per-app "only selected" khaali ho to galat tunnel nahi banta, subscription certificate probe token leak fix, rules/DNS/ports/MTU validation, encrypted storage migration, widget/tile/boot (app update ke baad bhi connect-on-start), ping-all race fix, subscription days-left fix.
- **Editor/import/locked**: har protocol ke fields save/load round-trip check kiye, VMess Reality aur Shadowsocks method wale silent-drop bugs fix, locked config ping/share/export bypass band, `ovpn://` deep link add.
- Tests: 47 se barh kar ab 108 unit tests, sab pass.

## Included

- All protocols: VLESS, VMess, Trojan, Shadowsocks, SOCKS5, HTTP proxy, Hysteria2, WireGuard, UDP Custom, SSH (WS/TLS/PROXY), SlowDNS/VayDNS/Slipstream, V2Ray + DNS, OpenVPN, subscriptions.
- Installs side-by-side with ReX Tunnel (`com.rex.vpn`). Signed with the original key. Locked configs only run in the original-signature APK.

## Please test (Ali)

Har protocol ek ek karke connect karo, settings ke toggles, check-for-update (Settings mein), locked config, aur 3-line menu wala logo. Jo na chale, screenshot/log bhej do.

## Known limitations

- Sandbox mein Android TUN/device nahi hota, is liye kuch cheezein (asal tunnel traffic, widget/tile delivery, Keystore) phone par hi confirm hongi.
- Old ReX Tunnel locked configs do not carry over to ReX VPN.
- This is a test pre-release, not a stable release.
