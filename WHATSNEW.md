# ReX VPN — test pre-release

## New in this build: separate signing key + locked-file version gate + proxy password toggle

- **Separate signing key**: ReX VPN now has its own signing key (alias `rexvpn`), bilkul alag ReXTunnel wali se. ⚠ New signature ki wajah se purani-signed build ke upar update install nahi hoga — pehle purani ReX VPN uninstall karo, phir ye install karo (app ke andar ke configs/settings chale jayenge, dobara add karne honge).
- **Locked files version-based hain**: sirf current ReX VPN locked format (`rexv://` v2) chalega. ReXTunnel ki locked file aur old-version locked file is mein nahi chalegi — owner ko nayi app se dobara export karna hoga. Jo locked file is build se bane gi, wo chalti rahe gi. Root/sniffer/virtual/expiry/device checks pehle ki tarah hain, aur locked file sirf original-signature APK mein khulti hai.
- **App obfuscated hai** (R8 minify + shrink + obfuscate, mapping file publish nahi hoti).
- **Proxy tethering password on/off**: Settings → Proxy tethering → **Require password** toggle. Default off hai — off ho to hotspot/Wi-Fi par mojood koi bhi bina password proxy use kar sakta hai (app warning dikhata hai). Zaroorat ho to on kar lena, phir generated login lagega.

## Included

- All protocols: VLESS, VMess, Trojan, Shadowsocks, SOCKS5, HTTP proxy, Hysteria2, WireGuard, UDP Custom, SSH (WS/TLS/PROXY), SlowDNS/VayDNS/Slipstream, V2Ray + DNS, OpenVPN, subscriptions.
- Installs side-by-side with ReX Tunnel (`com.rex.vpn`). Signed with the new separate ReX VPN key.

## Please test (Ali)

Purani build uninstall karke ye install karo, har protocol connect karo, ek locked config is build se bana kar chalao (aur purani/ReXTunnel locked file try karo — wo refuse honi chahiye), proxy tethering password on/off dono try karo. Jo na chale, screenshot/log bhej do.

## Known limitations

- This is a test pre-release, not a stable release.
