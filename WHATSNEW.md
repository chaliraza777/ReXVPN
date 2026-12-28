# ReX VPN v1.0.35

- **SSH: full speed on mobile data.** On a line that stops and jumps (4G, 5G) the fast engine gave only a part of your speed, and a chat next to a download took half of it. Now the line is full all the time
- **Game mode** is new inside: over SSH a game packet no longer waits behind a download or a video (in our test 124 ms instead of 334 ms on a full line, same speed), and Wi-Fi stays awake while you play
- **The + button** opens a small window with all protocols, SSH and OpenVPN first
- **SSH engine**: a Fast / Classic button in the side menu
- **Config forms**: username and password side by side, the important boxes in colour, clear borders
- **Smaller app**: the UDP Custom engine has only what the app uses
- **UDP Custom** always says when the username or password is wrong
- **OpenVPN**: the login of one server never goes into another server's file, and a proxy inside the file that is not used is told
- **Leak test**: says so when a part of it got no answer
- Everything else is the same as in v1.0.34. Your configs and settings stay
