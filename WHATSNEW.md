# ReX VPN v1.0.34

- **Updates work with every config, also OpenVPN**: the check and the download go through the VPN first, and by themselves over your normal internet when that is not possible
- **No wrong "you're on the latest version"**: GitHub allows only a few checks per hour for one server address, and everybody on the same VPN server shares it. Now the app also asks a small file in the release, which has no such limit
- The ad list is downloaded the same way
- **Smaller app**: about 61 MB instead of 69. The ad list is not in the app any more: it is downloaded by itself for Block ads (about 2 MB)
- **OpenVPN: websites open at once after connecting.** On some phones the VPN was connected, but no page opened for a while
