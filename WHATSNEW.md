# ReX VPN v1.0.34

- **Update check through the VPN works every time**: GitHub allows only a few checks per hour for one server address, and everybody on the same VPN server shares it. The app then could say "you're on the latest version" although there was a newer one. Now it asks a small file in the release instead, which has no such limit
- If a check is not possible, the app says why (no internet, still connecting, or an OpenVPN config)
- The ad list is downloaded through the VPN too when it is on
