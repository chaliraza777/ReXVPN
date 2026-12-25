# ReX VPN v1.0.33

- **Faster SSH**: the SSH window grows by itself to 8 MB while you download, so a far server is used at full speed (4 MB on phones with little memory). Before it was fixed at 1 to 4 MB
- All SSH connections together have a memory limit, so many open connections can not fill the phone
- **Reconnect never gets stuck**: with SSH and games or calls (UDP), and with SlowDNS, VayDNS and Slipstream, the app could wait for minutes to close a connection that was already dead. Now it goes on at once
- **Websites open at once after connecting** with SSH and the DNS tunnels. Sometimes the VPN was connected, but no page opened for about half a minute, because Android was still waiting for a DNS answer from outside the VPN. Your DNS servers in Settings work as before
