# ReX VPN v1.0.38

- **DNS tunnels stay usable on mobile data and Wi-Fi**: every connection uses one UDP port, and the next one uses the same port again. Before, many ports were opened, until the network or the router had none left and no DNS tunnel connected until airplane mode
- **UDP Custom** lives through a moment without signal (a lift, a tunnel, Wi-Fi to mobile data): the same connection goes on
- **Lower ping during an upload** through VayDNS and the Fast engine
- **Parallel tunnels for UDP Custom and Slipstream** too, and up to 5 in every protocol that has them. Your choice stays when a subscription is updated. Tunnels of one phone carry the same random mark, so a panel that knows it counts one device; other panels count each one as a login
- **Parallel tunnels**: when one of them breaks, the others take over its connections and it comes back by itself, without a reconnect
- **Several DNS resolvers at once**: VayDNS and the Fast engine now send through all resolvers of your config together (4 at most), more through the better ones, and leave out one that stops answering. When a resolver allows only so many queries, two or three carry much more
- **A short check before the connection** shows which resolvers answer and how long a query may be in this network. If none of yours answers, another well known one is used, and the log says so
- **VayDNS 0.4.1** is the new engine for VayDNS and the Fast engine: pages open sooner during an upload
- **OpenVPN over TCP**: small packets (games, calls, chats) go out at once, for a much lower ping
- **V2Ray**: quiet connections (chats, notifications) stay open for 10 minutes, not 5
- **UDP Custom**: the download speed is 20 Mbps when you have not set your own
- **V2Ray + DNS**: the Fast engine uses query length 200 when you have not chosen one
- **Flags** are asked again with a ping after a day, no longer after 30: a wrong or old country corrects itself
- **Networks that drop long DNS names**: the query length is now found for links with 200 in them too, and the normal engine changes to the Fast engine there. 60 works with long domains as well (as short as the domain allows)
- **Ping of a DNS tunnel** looks at all resolvers and lengths, like a connection: no more "failed" for one that connects
- **Parallel tunnels with V2Ray + DNS**: one whose resolver falls silent is noticed and moves to the next resolver
- **IPv6 address** in a config: it can be saved again without brackets
- **Ping** of the connected OpenVPN UDP config no longer marks it as failed, and a wrong "Ping test URL" no longer restarts a working VPN when the phone wakes up
