# ReX VPN v1.0.38

**DNS tunnels (SlowDNS, VayDNS, Slipstream, V2Ray + DNS)**

- **They connect again and again**, on mobile data and Wi-Fi. Before, the network had no room left after one or two connections, and only airplane mode helped
- **A short check before the connection** finds which DNS resolvers of your config answer and how long a query may be in your network. Only the ones written in the config are used; when none of them answers, the log says so
- **New DNS configs** start with two resolvers, 1.1.1.1 and 9.9.9.9. Your saved configs keep their own
- **Several resolvers at once**: VayDNS and the Fast engine send through all resolvers of your config together (4 at most), and leave out one that stops answering
- **Networks that drop long DNS names**: a length that gets through is found by itself
- **Lower ping during an upload**, and pages open sooner (new VayDNS engine 0.4.1)
- **Ping** checks the same way as a connection: no more "failed" for a config that connects
- One connection at the server for each tunnel, not two: a busy server refuses fewer logins

**Parallel tunnels**

- New for **UDP Custom** and **Slipstream**, and up to **5** in every protocol that has them (in the config, "Parallel tunnels"). The normal number stays 1
- When one tunnel breaks, the others take over and it comes back by itself, without a reconnect
- Connecting no longer waits for a tunnel with a dead resolver (up to 50 seconds before)
- A tunnel that the server refuses stays off, the others go on, and the log says that the user has no more connections left
- Your choice stays when a subscription is updated
- Panels that know it count all tunnels of a phone as one device. Other panels count each tunnel as a login

**Also better**

- **UDP Custom** lives through a moment without signal (a lift, a tunnel, Wi-Fi to mobile data). The download speed is 20 Mbps when you have not set your own
- **OpenVPN over TCP**: much lower ping in games and calls. "route ... net_gateway" lines of a file are followed
- **V2Ray**: quiet connections (chats, notifications) stay open for 10 minutes, not 5
- **Flags**: a wrong or old country corrects itself after a day
- **IPv6 address** in a config can be saved again without brackets
- **Stop while it is still connecting** could close the app in rare cases. Not any more
- **Network test** shows the right network after a change between Wi-Fi and mobile data
- **Ping** of the connected OpenVPN config no longer marks it as failed
- Everything else is the same as in v1.0.37. Your configs and settings stay
