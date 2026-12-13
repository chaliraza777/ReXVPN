# Privacy

ReX VPN is a client for servers **you** choose. Short version: the app has no
ads, no analytics, no account, and no tracking of any kind.

## What the app stores, and where

- Your configs, subscriptions and settings are stored **only on your phone**,
  encrypted with Android Keystore (AES-GCM). Android backup of app data is
  disabled.
- Nothing is sent to the developer. There is no developer server.

## What the app connects to

- **Your VPN/proxy/SSH servers** — obviously, that's the tunnel you asked for.
  Your traffic goes to the server in the config you selected, under that
  server operator's policies. Choose servers you trust.
- **Subscription URLs** you add, to fetch your configs and usage info.
- **GitHub** (`api.github.com`), only when you tap *Check for update*, to see
  the latest release version.
- **Geo domain lists** for the routing rules, downloaded from their public
  GitHub releases when you enable/update them.
- **fast.com** (Netflix's speed test) opens inside the app only when you
  tap the speed-test icon, through your VPN tunnel when connected. Like any
  website, fast.com sees the IP address the test runs from; the app sends it
  nothing else, and its cookies/cache are cleared when you leave the page.
- DNS lookups go through the tunnel or the resolver you configure in the app.

## Permissions

- **VPN permission** — to create the tunnel (Android asks you first).
- **Camera** — only to scan QR codes, when you open the scanner.
- **Notifications** — connection status, speed and session data.
- **All-packages query** — only so the per-app proxy picker can list your apps.
  The list never leaves your phone.

## Locked configs

Locked configs hide server details from casual viewing and only open in the
original-signature app. This is obfuscation/access control, not unbreakable
secrecy (see the README). Providers: don't put anything in a locked config
that would be catastrophic if a skilled user extracted it.

## Contact

Questions: open an issue on
[GitHub](https://github.com/chaliraza777/ReXVPN/issues) — never post passwords
or private server details in a public issue.
