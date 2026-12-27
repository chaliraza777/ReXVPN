# ReX VPN v1.0.34

- **Sorry for the trouble with the last versions.** Too many updates, and each one fixed only a part. This version is made to stay: every build must now pass more than 70 steps on a real Android 14 and 16 first, with every kind of config
- **SSH has a new, faster engine.** More speed on far servers, and games, calls and pages stay quick while something downloads or uploads. It works with SSL, WS, WS TLS, HTTP proxy and payload. Settings → SSH engine → Classic brings the old one back
- **SSH WS connects faster** on servers that wait for the app to speak first, and the log shows refused answers only when connecting fails
- **SSH payloads work like in other tunnel apps**: `[instant_split]`, `[delay_split]`, `[random=…]`, `[rotate=…]` and more words, and payloads with several requests, where the first answers are 403 or 400
- **OpenVPN over SSL, WebSocket and WebSocket + SSL**, with 5 ready payload types: New config → OpenVPN, or hold a config → Edit → Connection
- **Username and password have their own boxes** in every form
- **Phones in Arabic and Urdu**: the screen no longer turns around with buttons on top of each other
- **Videos do not stop any more with SSH**: they use the fast way, and a line that died without a word is noticed after 20 seconds and connected again
- **Less battery with the screen off**: far fewer signals to the server while the phone sleeps, and the connection stays just as safe
- **The notification says the protocol** before "Connected"
- **Stop always means stop**, also in the middle of connecting or switching: the VPN can not show "Connected" or come back by itself
- **Subscriptions are safer**: your chosen server stays chosen when its address or name changes, a broken answer from a panel no longer deletes your configs, and a renewed panel certificate can be confirmed with one tap
- Shadowsocks Reality and VMess XHTTP links with extra settings work, IPv6 stays inside the VPN with every OpenVPN server that carries all traffic, and locked configs never show the server address in the log
- **Updates work with every config**, also OpenVPN. The check and the download go through the VPN first, and over your normal internet when that is not possible. No wrong "you're on the latest version" any more
- **Much smaller app**: about 31 MB instead of 69. It is for 64-bit phones now (almost every phone of the last years); old 32-bit phones stay on v1.0.33. The ad list is downloaded by itself for Block ads (about 2 MB)
- **V2Ray + DNS is many times faster**, and new configs use the fast engine. For a config you already have: Edit, then turn on Fast engine
- **OpenVPN: websites open at once after connecting.** On some phones the VPN was connected, but no page opened for a while
- **Update window**: when the app is swiped away during an update, that download ends, and the next "Update now" starts from the beginning
