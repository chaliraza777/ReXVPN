# ReX VPN v1.0.38

- **DNS tunnels stay usable on mobile data and Wi-Fi**: every connection uses one UDP port, and the next one uses the same port again. Before, many ports were opened, until the network or the router had none left and no DNS tunnel connected until airplane mode
- **UDP Custom** lives through a moment without signal (a lift, a tunnel, Wi-Fi to mobile data): the same connection goes on
- **Lower ping during an upload** through VayDNS and the Fast engine
- **Parallel DNS tunnels**: when one of them breaks, the others take over its connections and it comes back by itself, without a reconnect
- **Several DNS resolvers at once**: VayDNS and the Fast engine now send through all resolvers of your config together (4 at most), more through the better ones, and leave out one that stops answering. When a resolver allows only so many queries, two or three carry much more
- **A short check before the connection** shows which resolvers answer and how long a query may be in this network. If none of yours answers, another well known one is used, and the log says so
- **VayDNS 0.4.1** is the new engine for VayDNS and the Fast engine: pages open sooner during an upload
- **OpenVPN over TCP**: small packets (games, calls, chats) go out at once, for a much lower ping
- **V2Ray**: quiet connections (chats, notifications) stay open for 10 minutes, not 5
- **UDP Custom**: the download speed is 20 Mbps when you have not set your own
- **V2Ray + DNS**: the Fast engine uses query length 200 when you have not chosen one
- **Flags** are asked again with a ping after a day, no longer after 30: a wrong or old country corrects itself
