# ReX VPN — test build (pre-release) 🧪

This is a **test build for checking before the public update** — please only
install it if you were asked to test.

- **⚡ Speed test inside the app** — tap the speedometer icon in the top bar
  (or Menu → Tools → Speed test) and **fast.com opens inside ReX VPN**,
  through your VPN tunnel when connected, so it shows the real speed and IP
  of your config. The old Cloudflare speed test is removed. When the VPN is
  off, the page clearly says it is measuring your direct connection.
  (OpenVPN configs open fast.com in the browser instead, still through the
  VPN.) A speed test uses mobile data.
- **🛡 TLS pin mismatched fixed** — SSH WS/TLS/proxy configs that worked in
  other apps but failed here now connect: Skip TLS verification ON means the
  certificate is not checked at all, stale saved pins refresh themselves,
  and editing address/port/SNI clears the old pin.
- Capsule with 🎮 beside LOGS (from v1.0.23) kept as it was.

## ⬇️ Install / update

Download the **`ReXVPN-0.1.*.apk`** below. Android 8.0+ · `arm64-v8a` /
`armeabi-v7a`. It installs as a normal update over v0.1.16 or newer and
keeps your configs and settings — do not uninstall first.

## 💬 Found a bug?

Please [open an issue](https://github.com/chaliraza777/ReXVPN/issues) with
your Android version, the protocol you used, and the app log if possible —
**remove passwords and server details before posting**. We'll fix bugs
together. ❤️

*ReX VPN is a client for servers you own or are allowed to use. Please
follow the laws that apply to you.*
