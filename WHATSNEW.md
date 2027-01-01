# ReX VPN v1.0.38

- **DNS tunnels stay usable on mobile data and Wi-Fi**: VayDNS and the Fast engine opened a new port for every DNS query, until the network or the router had none left and no DNS tunnel connected any more. Now they use the same few ports
- **UDP Custom** lives through a moment without signal (a lift, a tunnel, Wi-Fi to mobile data): the same connection goes on
- **Lower ping during an upload** through VayDNS and the Fast engine
- **Parallel DNS tunnels**: when one of them breaks, the others go on and it comes back by itself, without a reconnect
- **DNS resolvers**: when the first one is blocked or stops answering, the next one of your list is used
- **OpenVPN over TCP**: small packets (games, calls, chats) go out at once, for a much lower ping
- **V2Ray**: quiet connections (chats, notifications) stay open for 10 minutes, not 5
- **UDP Custom**: the download speed is 20 Mbps when you have not set your own
- **V2Ray + DNS**: the Fast engine uses query length 200 when you have not chosen one
