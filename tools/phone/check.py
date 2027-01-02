#!/usr/bin/env python3
"""The steps every ReX VPN build must pass on a real Android (emulator) before it is released. About 4 minutes.
Each step says PASS or FAIL; one FAIL = no release. The list for people is in docs/RELEASE-STEPS.md."""
import base64, hashlib, json, os, re, socket, ssl as _ssl, subprocess, sys, threading, time, urllib.parse

T0 = time.time(); LOG = []; BAD = []; DONE = []
APK = os.environ["APK_URL"]
KINDS = [("ssh", "SSH"), ("sshws", "SSH WebSocket"), ("sshwst", "SSH WebSocket + TLS"), ("sshtls", "SSH TLS"), ("sshproxy", "SSH HTTP proxy"), ("v2", "VLESS"), ("ovpn", "OpenVPN"), ("ovtls", "OpenVPN SSL"), ("ovws", "OpenVPN WebSocket"), ("ovwsf", "OpenVPN WebSocket, frames"), ("ovwst", "OpenVPN WebSocket + SSL"),
         ("ovpx", "OpenVPN HTTP proxy"), ("ovpxt", "OpenVPN HTTP proxy + SSL"), ("ovpxw", "OpenVPN HTTP proxy + WebSocket"), ("ovpxwt", "OpenVPN HTTP proxy + WebSocket + SSL"),
         ("ovpay", "OpenVPN WebSocket, payload"), ("ovpayx", "OpenVPN HTTP proxy + WebSocket + SSL, payload"),
         ("vxh", "VLESS XHTTP"), ("vxht", "VLESS XHTTP + TLS"), ("vxhr", "VLESS XHTTP + Reality"), ("vgrpc", "VLESS gRPC + TLS"), ("vhu", "VLESS HTTPUpgrade"), ("vvis", "VLESS TLS Vision"), ("venc", "VLESS Encryption"), ("trojws", "Trojan WebSocket + TLS"), ("reality", "VLESS Reality"), ("vmess", "VMess"), ("trojan", "Trojan"), ("ss", "Shadowsocks"), ("hy2", "Hysteria2"), ("wg", "WireGuard"), ("udpc", "UDP Custom"),
         ("dnstt", "SlowDNS"), ("vay", "VayDNS"), ("v2dns", "V2Ray + DNS"), ("socks", "SOCKS5"), ("http", "HTTP proxy")]

def say(s): print(f"{time.time() - T0:6.0f} {s}", flush=True)
def sh(c, t=40):
    try: return subprocess.run(["adb", "shell", c], capture_output=True, text=True, timeout=t).stdout.strip()
    except subprocess.TimeoutExpired: return ""
def host(c): subprocess.run(c, shell=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=60)
def reader():
    p = subprocess.Popen(["adb", "logcat", "-v", "time", "-s", "REX:I", "AndroidRuntime:E"], stdout=subprocess.PIPE, text=True)
    for l in p.stdout: LOG.append(l.strip())
def do(what, wait=30, **k):
    """Tell the app to do something, give back its answer."""
    n = len(LOG); cmd = "am broadcast --receiver-foreground -a rx.TEST -n com.rex.vpn/.TestRx " + " ".join(f"--es {a} '{b}'" for a, b in {"do": what, **k}.items())
    # a question that only reads may be asked again: a busy test phone sometimes loses one
    for part in ((wait / 2, wait / 2) if what in ("full", "link", "list", "state", "subs", "num", "part") else (wait,)):
        sh(cmd); t = time.time()
        while time.time() - t < part:
            for l in LOG[n:]:
                if "TEST " + what in l: return l.split("TEST ", 1)[1][len(what):].strip()
            time.sleep(0.2)
    return "no answer"
def logged(text, since, wait):
    t = time.time()
    while time.time() - t < wait:
        if any(text in l for l in LOG[since:]): return True
        time.sleep(0.2)
    return False
def page(wait):
    """Seconds until a website opens by its name, None = it does not."""
    t = time.time()
    while time.time() - t < wait:
        if " 204" in sh("printf 'GET /generate_204 HTTP/1.0\\r\\nHost: connectivitycheck.gstatic.com\\r\\n\\r\\n' | timeout 4 nc -4 -w 4 connectivitycheck.gstatic.com 80 2>&1 | head -1", 12): return time.time() - t
        time.sleep(0.5)
    return None
def udp():
    """A packet to a "game server" that only the VPN server can reach, and its answer."""
    return any("pong hi" in sh("(echo hi; sleep 2) | timeout 4 nc -4 -u -w 2 44.128.0.7 5555", 8) for _ in range(3))
def knock():
    """Another app on the phone knocks on every local port: nobody but this app may get an answer."""
    ports = {int(l.split()[1].split(":")[1], 16) for l in sh("cat /proc/net/tcp /proc/net/tcp6").splitlines() if len(l.split()) > 3 and l.split()[3] == "0A"}
    for p in ports:
        if p > 1024: sh(f"(echo hello; sleep 0.2) | timeout 1 nc -w 1 127.0.0.1 {p} > /dev/null 2>&1 &")
    time.sleep(2); return len(ports)
def ping():
    """Round trips inside the VPN (10th/50th/90th percent): sent often, then with pauses."""
    return sh("/data/local/tmp/lat 44.128.0.7:5556", 40)
def data():
    """3 connections send 2 MB each and get it back; every byte must be right."""
    r = sh("/data/local/tmp/lat 44.128.0.7:5556 2", 40); return r.startswith("ok"), r
def tunnel(): return bool(sh("ip -o addr show | grep -E 'tun[0-9]'"))
def step(name, ok, more=""):
    DONE.append(name); say(("PASS  " if ok else "FAIL  ") + name + (f"  ({more})" if more else ""))
    if not ok:
        BAD.append(name)
        for l in LOG[-14:]: say("        " + l[6:220])
        if os.environ.get("GITHUB_REF", "") == "refs/heads/main":   # no beta comes out of this run any more: say it now, not after an hour
            say(f"===== stopped at step {len(DONE)}. FAILED: {name}"); sys.stdout.flush(); os._exit(1)
    return ok
def connect(k, limit=15):
    """Connect and open a page. The tunnel must be up in 20 s and the page there [limit] s later."""
    n = len(LOG); do("go", id=k); up = logged(": Connected", n, 20); s = page(limit) if up else None
    return s is not None, f"page after {s:.0f} s" if s is not None else ("connected, but no page opens" if up else "did not connect")
def off(): do("stop"); time.sleep(3)
def screen():
    sh("rm -f /sdcard/u.xml; uiautomator dump /sdcard/u.xml"); return sh("cat /sdcard/u.xml")
def tap(text, wait=20):
    """Tap the button with this text."""
    t = time.time()
    while time.time() - t < wait:
        m = re.search(r'text="[^"]*' + text + r'[^"]*"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', screen())
        if m: a = list(map(int, m.groups())); sh(f"input tap {(a[0] + a[2]) // 2} {(a[1] + a[3]) // 2}"); return True
    return False
def shot(name): open(f"/tmp/out/{name}.png", "wb").write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)
def tapd(d):
    m = re.search(r'content-desc="' + d + r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', screen())
    if m: a = list(map(int, m.groups())); sh(f"input tap {(a[0] + a[2]) // 2} {(a[1] + a[3]) // 2}"); time.sleep(1.5)
    return bool(m)
def swipe_away():
    """Like swiping the app away from the recent apps (the VPN goes on)."""
    m = re.search(r"taskId=(\d+): com\.rex\.vpn", sh("am stack list")); sh("am stack remove " + m.group(1)) if m else None; time.sleep(1.5); return bool(m)
def part():
    """The unfinished update file(s) of the app: {name: size}."""
    r = do("part"); return {a.split("=")[0]: int(a.split("=")[1]) for a in r.split(",") if "=" in a}
def update_window():
    """Open the app new so that it offers the public version, and tap Update now. Gives back the file it downloads into."""
    old = part(); do("fresh"); sh("appops set com.rex.vpn REQUEST_INSTALL_PACKAGES allow"); sh("am start -n com.rex.vpn/.MainActivity")
    if not tap("Update now", 40): return None
    for _ in range(40):
        new = {n: z for n, z in part().items() if z > 0 and n not in old}
        if new: return next(iter(new))
        time.sleep(0.5)
def install(apk):
    r = subprocess.run(["adb", "install", "-r", "-g", apk], capture_output=True, text=True); sh("appops set com.rex.vpn ACTIVATE_VPN allow"); sh("am start -n com.rex.vpn/.MainActivity"); time.sleep(6)
    return "Success" in r.stdout

threading.Thread(target=reader, daemon=True).start()
sh("dumpsys deviceidle whitelist +com.rex.vpn"); sh("locksettings set-disabled true"); sh("settings put system screen_off_timeout 1800000")

host("adb push /tmp/engines/lat /data/local/tmp/lat"); sh("chmod 755 /data/local/tmp/lat")
say("--- 1. update from the last public version")
install("/tmp/old.apk")
for k, _ in KINDS: do("add", id=k, b64=base64.b64encode(open(f"/tmp/srv/{k}.link").read().strip().encode()).decode())
connect("v2", 20); time.sleep(3); off(); before = do("list")
step("the new version installs over the last public one", install("/tmp/new.apk"))
after = do("list"); step("configs, data used and the chosen config are kept", before == after and all(k + ":" in after for k, _ in KINDS), "" if before == after else f"{before} -> {after}")

COVER = [l.split("|", 1) for l in open("/tmp/srv/cover.txt").read().strip().split("\n")]
for a, link in COVER: do("add", id=a[:3], b64=base64.b64encode(link.encode()).decode())
tj = "trojan://trpass@10.0.2.2:443?security=tls&type=tcp&sni=web&allowInsecure=1&proxy=10.0.2.2%3A20447"; PC_ = "CONNECT 127.0.0.1:443 HTTP/1.1[crlf]Host: 127.0.0.1:443[crlf][crlf]"; OWN = "GET /mine HTTP/1.1[crlf]Host: x.com[crlf][crlf]"; CP_ = "CONNECT [host_port] HTTP/1.1[crlf]Host: [host_port][crlf][crlf]"
for k, l in (("ppx1", tj + "&payload=" + urllib.parse.quote(PC_, safe="")), ("ppx2", tj + "&payload=" + urllib.parse.quote(CP_, safe="")), ("ppx3", tj.replace("proxy=10.0.2.2%3A20447", "proxy=10.0.2.9%3A3128") + "&payload=" + urllib.parse.quote(OWN, safe=""))): do("add", id=k, b64=base64.b64encode((l + "#" + k).encode()).decode())

def finish():
    step("no crash", not any("FATAL EXCEPTION" in l for l in LOG))
    say(f"===== {len(DONE) - len(BAD)} of {len(DONE)} steps passed" + (". FAILED: " + "; ".join(BAD) if BAD else ""))
    f = os.environ.get("GITHUB_STEP_SUMMARY")
    if f: open(f, "a").write("### Phone check, Android " + os.environ.get("API", "?") + "\n" + "\n".join(("- ❌ " if d in BAD else "- ✅ ") + d for d in DONE) + "\n")
    sys.stdout.flush(); os._exit(1 if BAD else 0)

# An hour is too long: GitHub gives every part its own phone, all at the same time (PART = 1, 2 or 3; without it everything runs here)
PART = os.environ.get("PART", "")
# A beta that only changes the DNS tunnels ("[quick]" in the commit message): those steps alone. A public release always runs everything.
if os.environ.get("QUICK") == "true":
    if PART not in ("", "1"): say("quick: part 1 does it"); finish()
    src = open(__file__).read(); exec(src[src.index('\ndef texts('):src.index('\nx = nettest("Test all"')])
    x = nettest("Host", Host="www.google.com", Port="443"); print("DBG", x[-200:], flush=True)
    q = src[src.index('\nif "wlan" in sh('):]; exec(q[:q.index('\n', q.index('    step("Network test: the card'))]); finish()
    for k in ("vay", "v2dns", "dnstt", "ssh", "v2"): ok, why = connect(k, 30); step("quick: " + k, ok, why); off()
    src = open(__file__, encoding="utf-8").read(); a = src.index("\n# DNS tunnels and UDP Custom: a moment"); exec(src[a:src.index('connect("dnstt")   # slow on purpose', a)].rsplit("\n", 1)[0]); finish()
if PART:
    src = open(__file__, encoding="utf-8").read(); cut = re.split(r"(?m)^# >>> part \d.*$", src); at = sum(len(c.split("\n")) - 1 for c in cut[:int(PART)])
    say(f"part {PART} of {len(cut) - 1}"); exec(compile("\n" * at + cut[int(PART)], __file__, "exec")); finish()

# >>> part 1
say("--- 2. every protocol: connect, a page opens, the update check answers")
for k, name in KINDS:
    n0 = len(LOG); ok, why = connect(k)
    if not ok: off(); ok, why = connect(k); why += ", second try"
    if k.startswith("ssh"): ok = ok and logged("SSH engine: fast", 0, 1) and not any("using the classic one" in l for l in LOG)
    # OpenVPN inside SSL never reads the server's certificate around its proxy (behind one the address is often 127.0.0.1)
    if k.startswith("ov") and any("server certificate" in l for l in LOG[n0:]): ok = False; why += ", it read the server certificate by itself"
    step(name + ": connects and a page opens", ok, why)
    if k in ("ssh", "sshwst", "v2", "udpc", "hy2", "wg", "vxht"): step(name + ": UDP (games, calls)", udp())
    if k in ("ssh", "sshwst", "v2"): say("      ping inside the VPN: " + ping())
    if k in ("ssh", "sshwst", "v2", "ovpn", "wg", "dnstt"): r = do("check", 60); step(name + ": update check", r.startswith("ok"), r)
    if k in ("ssh", "ovpn"): r = do("download", 180, u=APK); step(name + ": update download", r.startswith("ok"), r)
    off()

say("--- 3. SSH packed in every way: connect, a page, 6 MB there and back")
COMBOS = [l.split(" ", 1) for l in open("/tmp/srv/combos.txt").read().split("\n")]
for k in [c for c, _ in COMBOS] + ["bad1", "bad2", "bad3"]: do("add", id=k, b64=base64.b64encode(open(f"/tmp/srv/{k}.link").read().strip().encode()).decode())
full = os.environ.get("GITHUB_REF", "").startswith("refs/heads/test/")   # a release: the fast engine on one Android, the classic one on the other
for eng in ("Classic", "Fast"):
    if not full and (os.environ.get("API") == "34") != (eng == "Fast"): continue
    do("set", k="sshengine", v=eng)
    for k, name in COMBOS:
        for again in ("", ", second try"):   # the test phone's own network goes away for a moment now and then
            n = len(LOG); ok, why = connect(k); why += again
            good = ok and logged("SSH engine: " + eng.lower(), n, 1); d, r = data() if good else (False, "")
            if good and d: break
            off()
        step(f"{eng} engine, {name}", good and d, why + (", " + r if r else ""))
    connect("c21")   # the way with the most around it
    n = len(LOG); host("sudo pkill -x sshd-session"); s = page(45); step(f"{eng} engine, WS TLS Proxy: the server drops the connection: reconnects by itself", logged("Reconnected", n, 20) and s is not None)
    off()
    for k in ("bad1", "bad2", "bad3"):
        n = len(LOG); t = time.time(); do("go", id=k); ok = logged("wrong username or password", n, 35); t = time.time() - t; time.sleep(3); step(f"{eng} engine, wrong password is told clearly ({k})", ok and not tunnel(), f"after {t:.0f} s"); off()
do("set", k="sshengine", v="Fast")

do("add", id="udpbad", b64=base64.b64encode(open("/tmp/srv/udpbad.link").read().strip().encode()).decode())
n = len(LOG); do("go", id="udpbad"); ok = logged("wrong username or password", n, 35); time.sleep(3); step("UDP Custom, wrong password is told clearly", ok and not tunnel()); off()

say("--- 4. staying connected")
connect("ssh"); ok, why = connect("v2"); step("switch to another config while connected", ok, why)
ok, why = connect("ssh"); step("and back", ok, why); say("      ping inside the VPN: " + ping())
do("set", k="sshengine", v="Classic"); off(); n = len(LOG); ok, why = connect("sshtls"); step("SSH with the classic engine", ok and logged("SSH engine: classic", n, 1), why); say("      ping inside the VPN: " + ping()); off(); do("set", k="sshengine", v="Fast"); connect("ssh")
sh("input keyevent SLEEP"); time.sleep(25); s = page(10); sh("input keyevent WAKEUP"); sh("wm dismiss-keyguard"); step("phone locked for 25 s: still connected", s is not None)
sh("cmd connectivity airplane-mode enable"); time.sleep(12); t = tunnel(); sh("cmd connectivity airplane-mode disable"); s = page(60)
step("airplane mode: the VPN stays on and comes back by itself", t and s is not None, f"after {s:.0f} s" if s is not None else "does not come back")
n = len(LOG); host("sudo pkill -x sshd-session"); s = page(45); step("the server drops the connection: reconnects by itself", logged("Reconnected", n, 20) and s is not None)

# DNS tunnels and UDP Custom: a moment without signal, a broken tunnel, a blocked resolver
def link(k, i, change):
    l = change(open(f"/tmp/srv/{k}.link").read().strip()); do("add", id=i, b64=base64.b64encode(l.encode()).decode())
def drop(port, s):
    host(f"sudo iptables -I INPUT -p udp --dport {port} -j DROP"); time.sleep(s); host(f"sudo iptables -D INPUT -p udp --dport {port} -j DROP")
def again(n): return [l[6:120] for l in LOG[n:] if "econnect" in l or "SSH login OK" in l or "server lost" in l]
for k, name, port in (("udpc", "UDP Custom", 20011),):
    for _ in range(2):   # a second try: with the round trip of 0 ms here the engine's send window is tiny, and when it is full it waits for its next probe, up to as long as the signal was gone
        ok, why = connect(k); time.sleep(3); n = len(LOG); drop(port, 25); s = page(60); a = again(n); off()
        if ok and s is not None and not a: break
    step(name + ": 25 s without signal, the same connection goes on", ok and s is not None and not a, f"{why}, page after {s} s, {a[:3]}")
ok, why = connect("vay"); time.sleep(3); drop(5301, 25); s = page(60); step("VayDNS with any server: back soon after 25 s without signal", ok and s is not None, f"{why}, page after {s} s"); off()
link("v2dns", "v2dn", lambda l: l.replace("&fe=1", "")); ok, why = connect("v2dn", 30); step("V2Ray + DNS with the normal engine", ok and any("libdnstt" in l or "tunnel ready" in l for l in LOG), why); off()
link("v2dns", "v2dp", lambda l: l.replace("&fe=1", "&fe=1&par=3")); ok, why = connect("v2dp", 30); n = len(LOG); host("adb shell su 0 'kill -9 $(pidof libvaydns.so | cut -d\" \" -f1)'")
logged("starts again", n, 10); time.sleep(0.5); got = sh("for i in 1 2 3 4 5 6 7 8 9; do (printf 'GET /generate_204 HTTP/1.0\\r\\nHost: connectivitycheck.gstatic.com\\r\\n\\r\\n'; sleep 2) | timeout 4 nc -4 -w 3 connectivitycheck.gstatic.com 80 2>/dev/null | head -1 & done; wait", 20).count(" 204")
step("3 parallel DNS tunnels, one is down: new connections still all open", got == 9, f"{got} of 9")
back = logged("tunnel ready", n, 20); s = page(20); a = again(n); step("3 parallel DNS tunnels: one is killed, it comes back alone and the VPN goes on", ok and logged("starts again", n, 1) and back and s is not None and not a, f"{why}, {[l[6:120] for l in LOG[n:]][:6]}"); off()
link("vay", "vayr", lambda l: l.replace("5301", "5399,10.0.2.2:5301", 1)); n = len(LOG); ok, why = connect("vayr", 25)
step("the first of two DNS resolvers is dead: the other one is used at once", ok and logged("goes on with 10.0.2.2:5301", n, 1), f"{why}, {[l[6:120] for l in LOG[n:]][:8]}"); off()
def lossy(listen, to, part):
    """A resolver that loses this part of all queries."""
    l = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); l.bind(("127.0.0.1", listen)); m = {}
    def back(s, a):
        while True:
            try: l.sendto(s.recv(65536), a)
            except OSError: time.sleep(0.01)
    while True:
        d, a = l.recvfrom(65536)
        if os.urandom(1)[0] < 256 * part: continue
        if a not in m: m[a] = s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.connect(("127.0.0.1", to)); threading.Thread(target=back, args=(s, a), daemon=True).start()
        try: m[a].send(d)
        except OSError: pass
for p, t, x in ((5311, 5301, 0), (5321, 5301, 0.5), (5312, 5302, 0), (5322, 5302, 0.5)): threading.Thread(target=lossy, args=(p, t, x), daemon=True).start()
for k, name, p in (("vay", "VayDNS", 5301), ("v2dns", "V2Ray + DNS", 5302)):
    link(k, k + "3", lambda l: l.replace(str(p), f"{p},10.0.2.2:{p + 10},10.0.2.2:{p + 20}", 1)); one = lambda: sh("/data/local/tmp/lat 44.128.0.7:5556 1 60", 70)
    connect(k, 25); alone = one(); off(); ok, why = connect(k + "3", 25); r = one(); d = r.startswith("ok"); why += ", one good resolver alone: " + alone
    step(name + ": 3 resolvers together, one loses half of its queries: every byte right", ok and d, f"{why}, {r}"); off()

# a network that drops long DNS names, and a resolver that falls silent while the tunnel runs
SILENT = set(); RATE = {}
def strict(listen, to, most):
    l = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); l.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 4 << 20); l.bind(("127.0.0.1", listen)); m = {}
    def back(s, a):
        while True:
            try:
                d = s.recv(65536)
                if listen not in SILENT: l.sendto(d, a)
                if listen in RATE: time.sleep(len(d) / RATE[listen])
            except OSError: time.sleep(0.01)
    while True:
        d, a = l.recvfrom(65536); e = d.find(b"\0", 12)
        if listen in SILENT or e - 12 > most: continue
        if a not in m: m[a] = s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.connect(("127.0.0.1", to)); threading.Thread(target=back, args=(s, a), daemon=True).start()
        try: m[a].send(d)
        except OSError: pass
for k, name, p, c in (("vay", "VayDNS with 200 in its link", 5301, lambda l: re.sub("&ql=[0-9]+", "", l).replace("#", "&ql=200#")), ("dnstt", "SlowDNS, normal engine", 5300, lambda l: l.replace("&fe=1", "")), ("v2dns", "V2Ray + DNS", 5302, lambda l: l)):
    threading.Thread(target=strict, args=(p + 300, p, 125), daemon=True).start(); link(k, k + "s", lambda l: c(l).replace(str(p), str(p + 300))); n = len(LOG); ok, why = connect(k + "s", 30); off(); ms = do("ping", 60, id=k + "s")
    step(name + ": a network that drops long names", ok and re.match("[1-9]", ms) is not None, f"{why}, ping {ms}, {[l[32:190] for l in LOG[n:] if 'characters' in l][:3]}")
link("v2dns", "v2dz", lambda l: l.replace("5302", "5302,10.0.2.2:5333", 1).replace("&fe=1", "&fe=1&par=2")); threading.Thread(target=strict, args=(5333, 5302, 255), daemon=True).start()
sh("input keyevent KEYCODE_WAKEUP"); ok, why = connect("v2dz", 30); n = len(LOG); SILENT.add(5333); seen = logged("gets no answer, the others do", n, 150); back = logged("tunnel ready", n, 40); s = page(20)
step("2 parallel tunnels, the resolver of one falls silent: it moves to the other resolver", ok and seen and back and s is not None, f"{why}, {[l[32:150] for l in LOG[n:] if 'unnel' in l][:6]}"); off()
for p in (5343, 5363): RATE[p] = 12000; threading.Thread(target=strict, args=(p, 5302, 255), daemon=True).start()
link("v2dns", "v2dw", lambda l: l.replace("5302", "5343,10.0.2.2:5363", 1).replace("&fe=1", "&fe=1&par=2")); ok, why = connect("v2dw", 40); n = len(LOG)
t = time.time(); r = sh("for i in 1 2 3 4 5 6; do /data/local/tmp/lat 44.128.0.7:5556 1 150 & done; wait", 170); t = time.time() - t; bad = [l[32:150] for l in LOG[n:] if "gets no answer" in l or "ended, the others" in l]
step("2 parallel tunnels on a very slow line full of downloads: none is taken for dead", ok and not bad and t > 120, f"{why}, {t:.0f} s, {bad[:4]}"); off()
# five tunnels: UDP Custom (each has the speed of the settings, 20 Mbps down) and SSH over DNS; one that breaks comes back alone, a wrong password is said once
def fast(k): return sh("/data/local/tmp/lat 44.128.0.7:5556 " + ("4 20" if k == "udpc" else "1 60"), 70)
for k, name, lib, c in (("udpc", "UDP Custom", "libhy1.so", lambda l: l.replace("#", "?par=5#")), ("dnstt", "SlowDNS with SSH", "libvaydns.so libdnstt.so", lambda l: l.replace("#", "&par=5#"))):
    connect(k, 25); one = fast(k); off(); link(k, k + "5", c); ok, why = connect(k + "5", 40); up = sh(f"su 0 pidof {lib}").split(); five = fast(k); u = k != "udpc" or udp(); n = len(LOG)
    host(f"adb shell su 0 kill -9 {up[0] if up else 1}"); gone = logged("ended, the others go on", n, 15); time.sleep(8 if k == "udpc" else 20); now = len(sh(f"su 0 pidof {lib}").split()); s = page(20); a = again(n) if k == "udpc" else []
    step(f"{name}: 5 parallel tunnels, one is killed and comes back alone", ok and len(up) == 5 and five.startswith("ok") and u and gone and now == 5 and s is not None and not a, f"{why}, {len(up)} tunnels, one: {one}, five: {five}, after the kill {now}, {[l[6:110] for l in LOG[n:]][:5]}"); off()
# the server sees one phone: the same mark in every SSH login inside a DNS tunnel, and related conversation numbers of V2Ray + DNS; a plain SSH login has no mark
def srv(f): return subprocess.run(["sudo", "cat", f"/tmp/out/{f}.log"], capture_output=True, text=True, errors="replace").stdout
rx = re.findall("remote software version (.*)", srv("sshd")); mark = [x.strip() for x in rx if "rx=" in x]
step("SSH inside DNS tunnels: every login has the phone's mark, plain SSH has none", len(mark) >= 8 and len(set(mark)) == 1 and re.fullmatch("Go rx=[0-9a-f]{6}", mark[0]) is not None and any("rx=" not in x for x in rx), f"{len(mark)} logins with {set(mark)}, others {set(x.strip() for x in rx if 'rx=' not in x)}")
link("v2dns", "v2d5", lambda l: l.replace("#", "&par=5#")); old = len(srv("dnstt2")); ok, why = connect("v2d5", 30); do("ping", 60, id="v2dns"); n = len(LOG); host("adb shell su 0 'kill -9 $(pidof libvaydns.so | cut -d\" \" -f1)'"); back = logged("tunnel ready", n, 20); s = page(20); off(); again1, _ = connect("v2d5", 30); back = back and again1; time.sleep(2)
cv = [int(x, 16) for x in re.findall("begin session ([0-9a-f]{8})", srv("dnstt2")[old:])]; who = {(x >> 16) % 3810 * 65536 + (x & 65535) for x in cv}
step("V2Ray + DNS with 5 tunnels, a ping and a quick reconnect: one phone for the server", ok and back and s is not None and len(cv) >= 12 and len(set(cv[:7])) == 7 and len(who) == 1, f"{why}, {[x // (3810 * 65536) for x in cv]}, {len(who)} phone"); off()
# a server that cuts one tunnel again and again: the others go on, and that one stays off
connect("udpc5", 25); n = len(LOG); old = set(sh("su 0 pidof libhy1.so").split()); v = next(iter(old), "1")
for _ in range(3):
    host(f"adb shell su 0 kill -9 {v}"); old.discard(v); time.sleep(7); now = set(sh("su 0 pidof libhy1.so").split()); v = next(iter(now - old), "1"); old = now
ok = logged("is cut again and again", n, 5); time.sleep(8); now = len(sh("su 0 pidof libhy1.so").split()); s = page(20)
step("a tunnel that the server cuts three times stays off, the others go on", ok and now == 4 and s is not None and not again(n), f"{now} tunnels, {[l[32:150] for l in LOG[n:] if 'unnel' in l][:6]}"); off()
# the second of two DNS resolvers is dead: connected at once through the first one, the other tunnel joins soon through it too, and no website waits for it
for k, name, p, up in (("dnstt", "SlowDNS", "5300", "SSH login OK #2"), ("v2dns", "V2Ray + DNS", "5302", "#2 tunnel ready")):
    link(k, k + "d", lambda l: l.replace(p, p + "%2C10.0.2.2%3A5399", 1).replace("#", "&par=2#")); n = len(LOG); ok, why = connect(k + "d", 15); t = time.time()
    got = [page(5) for _ in range(12)]; late = logged(up, n, 60); t = time.time() - t; s = page(20)
    step(name + ": 2 parallel tunnels, the resolver of one is dead: no waiting for it, and it joins soon", ok and late and t < 45 and None not in got and s is not None, f"{why}, joined {late} after {t:.0f} s, 12 pages: {max(x or 99 for x in got):.1f} s at most, {[l[32:150] for l in LOG[n:] if 'unnel' in l][:5]}"); off()
# a UDP Custom server that allows fewer logins later on: the refused tunnels stay off, websites open all the time
import http.server   # only here
ALLOW = [99]
class Auth(http.server.BaseHTTPRequestHandler):
    def do_POST(self):
        self.rfile.read(int(self.headers.get("Content-Length") or 0)); ok = ALLOW[0] > 0; ALLOW[0] -= 1; b = json.dumps({"ok": ok, "msg": "" if ok else "too many"}).encode()
        self.send_response(200); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
    def log_message(self, *a): pass
threading.Thread(target=http.server.HTTPServer(("127.0.0.1", 8899), Auth).serve_forever, daemon=True).start()
cf = json.load(open("/tmp/srv/hy1.json")); cf["listen"] = ":20013"; cf["auth"] = {"mode": "external", "config": {"http": "http://127.0.0.1:8899/"}}; json.dump(cf, open("/tmp/out/hy1c.json", "w"))
subprocess.Popen("cd /tmp/srv; exec /tmp/engines/hy1-server -c /tmp/out/hy1c.json server > /tmp/out/hy1c.log 2>&1", shell=True); time.sleep(2)
link("udpc", "udpc5l", lambda l: l.replace("20011", "20013").replace("#", "?par=5#")); ok, why = connect("udpc5l", 20); had = len(sh("su 0 pidof libhy1.so").split()); n = len(LOG); ALLOW[0] = 2; drop(20013, 50); first = page(40); bad = 0; t = time.time()
while time.time() - t < 110 and sum("stays off" in l for l in LOG[n:]) < 3: bad += page(20) is None; time.sleep(1)
now = len(sh("su 0 pidof libhy1.so").split()); s = page(20)
step("UDP Custom, 5 tunnels and the server allows 2 later on: the others stay off, websites go on", ok and had == 5 and now == 2 and first is not None and bad <= 1 and s is not None, f"{why}, {had} then {now} tunnels, first page after {first} s, {bad} pages did not open, {[l[32:150] for l in LOG[n:] if 'unnel' in l][:9]}"); off()
ALLOW[0] = 2; n = len(LOG); ok, why = connect("udpc5l", 20); x = [l[32:150] for l in LOG[n:] if "unnel" in l]
step("UDP Custom, 5 tunnels and the server allows 2 from the start: not a word about a wrong password", ok and any("one more login" in l for l in x) and not any("wrong username" in l for l in LOG[n:]), f"{why}, {x}"); off()
# OpenVPN: addresses that the file keeps out of the VPN
cf = open("/tmp/srv/c.ovpn").read() + "\nroute 44.128.9.0 255.255.255.0 net_gateway\n"
do("add", id="ovgw", b64=base64.b64encode(("ovpn://" + base64.urlsafe_b64encode(cf.encode()).decode().rstrip("=") + "#GW").encode()).decode()); ok, why = connect("ovgw", 20); r = {x: sh(f"ip route get {x} uid 2000") for x in ("44.128.9.5", "44.128.8.255", "44.128.10.1", "9.9.9.9")}
step("OpenVPN: route ... net_gateway in the file goes beside the VPN, everything else through it", ok and "tun" not in r["44.128.9.5"] and " dev " in r["44.128.9.5"] and all("tun" in v for k, v in r.items() if k != "44.128.9.5"), f"{why}, {r}"); off()
link("udpbad", "udpbad5", lambda l: l.replace("#", "?par=5#")); n = len(LOG); do("go", id="udpbad5"); ok = logged("wrong username or password", n, 35); time.sleep(3); bad = [l[6:120] for l in LOG[n:] if "wrong username" in l]
step("UDP Custom with 5 tunnels: a wrong password is told once, not five times", ok and len(bad) <= 2 and not tunnel(), str(bad)); off()
step("the DNS check hears every tunnel server itself", not [l for l in LOG if "not take this tunnel's domain" in l], str([l[6:160] for l in LOG if "not take this tunnel's domain" in l][:3]))
# only the resolvers that are written in the config: a silent one and one that refuses are told, and nobody else is asked
def no(listen):
    l = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); l.bind(("127.0.0.1", listen))
    while True: d, a = l.recvfrom(4096); l.sendto(d[:2] + b"\x81\x82" + d[4:], a)
threading.Thread(target=no, args=(5398,), daemon=True).start()
for p, say1 in (("5399", "10.0.2.2:5399 does not answer in this network. Write another DNS resolver"), ("5398", "10.0.2.2:5398 answers, but does not take this tunnel's domain now")):
    link("dnstt", "dnso", lambda l: l.replace("5300", p, 1).replace("#", "&par=3#")); n = len(LOG); do("go", id="dnso"); ok = logged(say1, n, 30); time.sleep(6); x = [l[32:230] for l in LOG[n:] if "SlowDNS" in l and "TEST" not in l]
    step("DNS resolver " + ("that is silent" if p == "5399" else "that refuses the domain") + ": told once, and no other one is used", ok and sum(say1[:20] in l and "onfig" in l for l in LOG[n:]) == 1 and not any(" via " in l and p not in l for l in x) and not any(r in l for r in ("1.1.1.1:53", "8.8.8.8:53", "9.9.9.9:53") for l in x), str(x[:6])); off()
# a mobile network has room for a few UDP ports of this phone only: the same port must be used again, or the third connection finds no way out
def nat(listen, to, room):
    l = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); l.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 4 << 20); l.bind(("127.0.0.1", listen)); m = {}
    def back(s, a):
        while True:
            try: l.sendto(s.recv(65536), a)
            except OSError: time.sleep(0.01)
    while True:
        d, a = l.recvfrom(65536)
        if a not in m:
            if len(m) >= room: continue
            m[a] = s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.connect(("127.0.0.1", to)); threading.Thread(target=back, args=(s, a), daemon=True).start()
        try: m[a].send(d)
        except OSError: pass
for k, name, p in (("dnstt", "SlowDNS", 5300), ("vay", "VayDNS", 5301), ("v2dns", "V2Ray + DNS", 5302)):
    threading.Thread(target=nat, args=(p + 200, p, 2), daemon=True).start(); link(k, k + "n", lambda l: l.replace(str(p), str(p + 200))); r = []
    for i in range(5): r.append(connect(k + "n", 20)); off()
    step(name + ": connects 5 times in a network with room for 2 ports", all(x[0] for x in r), "; ".join(x[1] for x in r))

connect("dnstt")   # slow on purpose: the download must still run when the app is swiped away
swipe_away(); a = update_window(); gone = swipe_away(); time.sleep(4); p1 = part(); time.sleep(4); p2 = part()
step("update window: app swiped away, its download ends (the VPN stays on)", bool(a) and gone and tunnel() and p1.get(a) == p2.get(a), f"{a}: {p1.get(a)} -> {p2.get(a)} bytes")
b = update_window(); step("update window: Update now again downloads from the beginning", bool(b) and b != a, str(b)); swipe_away()

ok, why = connect("ovpn"); time.sleep(2); r = ping(); v = re.findall(r"/([\d.]+)/", r); step("OpenVPN over TCP: small packets do not wait", ok and bool(v) and float(v[0]) < 30, r); off()
ok, why = connect("ovwst"); d, r = data(); host("sudo ss -K '( sport = :20453 )' > /dev/null"); time.sleep(1); s = page(45)
step("OpenVPN WebSocket + SSL: 6 MB there and back, then the server drops the connection: goes on by itself", ok and d and s is not None, f"{r}, page after {s} s"); off()
ok, why = connect("ovtls"); n = len(LOG); k = knock(); d, r = data()
step("OpenVPN SSL: another app knocks on all local ports, the VPN goes on", ok and k > 0 and d and not any("Reconnect" in l or "does not answer" in l for l in LOG[n:]), f"{k} ports, {r}")
port = next((l.split("127.0.0.1:")[1].split()[0] for l in reversed(LOG) if "established with [AF_INET]127.0.0.1:" in l), ""); n = len(LOG)
sh(f"for i in $(seq 1 80); do (sleep 8) | timeout 9 nc 127.0.0.1 {port} > /dev/null 2>&1 & done"); time.sleep(3); d, r = data(); time.sleep(8)
step("OpenVPN SSL: 80 silent connections of another app at once, the VPN goes on", bool(port) and d and page(20) is not None and not any("Reconnect" in l or "does not answer" in l for l in LOG[n:]), f"port {port}, {r}"); off()
# UDP goes through SSH, QUIC (UDP 443) too; only the switch in Settings turns QUIC off, and games go on then
def quic(): return any("pong" in sh("(echo hi; sleep 1) | timeout 3 nc -4 -u -w 1 44.128.0.7 443", 8) for _ in range(3))
# VLESS, VMess and Trojan through an HTTP proxy and after a payload; the server is out of reach without them
for a, _ in COVER[:-1]:
    ok, why = connect(a[:3]); d, r = data(); u = udp() if a[:3] in ("cv1", "cv4", "cv5", "cv6") else True
    step(a[4:] + ": a page, every byte right" + (", UDP" if a[:3] in ("cv1", "cv4", "cv5", "cv6") else ""), ok and d and u, f"{why}, {r}" + ("" if u else ", no UDP"))
    if a[:3] == "cv4": say("      ping inside the VPN " + ping()); r = do("check", 60); step("HTTP proxy + payload: update check", r.startswith("ok"), r)
    off()
n = len(LOG); do("go", id="cvx"); ok = logged("wrong username or password", n, 40); time.sleep(3); step("Wrong login of the HTTP proxy is told clearly", ok and not tunnel() and "px:p" not in "".join(LOG)); off()
# The DNS servers from Settings are the ones that get asked, with every kind of config; a dead first one does not stop anything
c = 0
def look():
    global c; c += 1; t = time.time(); m = re.search(r"\(([\d.]+)\)", sh(f"ping -c 1 -W 1 a{c}.rexdns.test 2>&1 | head -1", 25)); return (m[1] if m else "nothing"), time.time() - t
DNSK = ("ssh", "ovpn", "v2", "wg", "hy2", "udpc", "http", "socks", "dnstt")
do("set", k="dns1", v="44.128.0.7"); do("set", k="dns2", v="44.128.0.8")
for k in DNSK: ok, why = connect(k); a, s = look(); step(f"DNS from Settings, {dict(KINDS)[k]}", ok and a == "44.128.7.7", f"{a} in {s:.1f} s, {why}"); off()
do("set", k="dns1", v="44.128.0.66")
for k in ("ssh", "ovpn", "v2", "hy2"): ok, why = connect(k); a, s = look(); a2, s2 = look(); step(f"The first DNS server is dead, {dict(KINDS)[k]}: the second answers soon", a == a2 == "44.128.8.8" and (s < 3 or s2 < 3 or k == "ovpn"), f"{a} {s:.1f} s, {a2} {s2:.1f} s"); off()
for x in ("dns1", "dns2"): do("set", k=x, v={"dns1": "1.1.1.1", "dns2": "1.0.0.1"}[x])
for k in ("ssh", "v2"): ok, why = connect(k); r = do("leak", 60); step(f"Leak test, {dict(KINDS)[k]}: no false alarm, the DNS part gets an answer, one's own address is a leak", "the server is in your own network" in r and "DNS" not in r.split(" dns=")[0] and "own=true other=false" in r, r); off()
do("flag", k="game", v="1")
for k in ("ssh", "sshwst"):
    ok, why = connect(k); time.sleep(3); w = "ReXVPN:game" in sh("dumpsys wifi | grep ReXVPN"); d, r = data(); step(f"Game mode, {dict(KINDS).get(k, k)}: UDP for games, every byte right", ok and udp() and d, f"{why}, {r}, Wi-Fi awake {w}")
    if k == "ssh": step("Game mode: Wi-Fi stays awake while connected", w)
    say("      ping inside the VPN " + ping())
off(); step("Game mode: Wi-Fi may sleep again after Stop", "ReXVPN:game" not in sh("dumpsys wifi | grep -A3 -i 'locks held'"))
do("flag", k="game", v="0")
do("flag", k="quic", v="1"); ok, why = connect("ssh"); step("SSH, Block QUIC on: UDP 443 is off, UDP for games works", ok and not quic() and udp()); off()
do("flag", k="quic", v="0"); ok, why = connect("ssh"); step("SSH: all UDP works, QUIC too", ok and quic() and udp())
time.sleep(50); d, r = data(); step("SSH: UDP was not used for 50 s (its line is closed to save battery), then a game starts", ok and udp() and d, r); off()
# Stop at any moment (while it connects, and in the middle of a switch): nothing may stay on, show "Connected" or come back
left = []
for i, w in enumerate((0, .1, .2, .3, .4, .5, .6, .8, 1, 1.3, 1.7, 2.2)):
    if i % 2:
        connect("v2"); do("go", id="ssh")
    else: do("go", id="v2" if i % 4 else "ssh")
    time.sleep(w); do("stop"); time.sleep(4); r = do("state")
    card = "com.rex.vpn" in "".join(l for l in sh("dumpsys notification --noredact").splitlines() if "NotificationRecord(" in l and " id=1 " in l)
    if tunnel() or "off was_on=false" not in r or card: left.append(f"{w}s: {r} tunnel={tunnel()} notification={card}")
step("Stop at any moment (connecting, switching): it stays off", not left, "; ".join(left))
do("go", id="ssh"); time.sleep(3); do("stop"); ok, why = connect("v2"); step("Stop, then Start at once: connects", ok, why)

# >>> part 2
say("--- 5. off means off")
r = do("check", 40); off(); time.sleep(2)
step("stop: the VPN is gone", not tunnel()); r = do("check", 40)
for _ in range(3):   # GitHub refuses a busy test machine for a moment (HTTP 429): the reason is in the log
    if r.startswith("ok"): break
    say("        " + " ".join(l[6:200] for l in LOG[-12:] if "Update check" in l)); time.sleep(30); r = do("check", 40)
step("update check with the VPN off", r.startswith("ok"), r)
# Every payload type of OpenVPN, as the app has them, in WebSocket + SSL
H_ = "[crlf]Host: [host][crlf]Upgrade: websocket[crlf]"; G_ = "GET /ovpn HTTP/1.1" + H_; U_ = "Connection: Upgrade[crlf]"
for name, p in (("Simple", G_ + "[crlf]"), ("Connection upgrade", G_ + U_ + "[crlf]"), ("Browser", G_ + U_ + "User-Agent: [ua][crlf][crlf]"),
                ("Full WebSocket", G_ + U_ + "Sec-WebSocket-Version: 13[crlf]Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==[crlf][crlf]"), ("Full address", "GET ws://[host]/ovpn HTTP/1.1" + H_ + U_ + "[crlf]")):
    conf = open("/tmp/srv/c.ovpn").read() + "# cover: wstls?addr=10.0.2.2&port=20453&insecure=1&sni=web&payload=" + urllib.parse.quote(p, safe="") + "\n"
    link = "ovpn://" + base64.urlsafe_b64encode(conf.encode()).decode().rstrip("=") + "#ovtype"
    do("add", id="ovtype" + name[:4].strip() + name[-3:], b64=base64.b64encode(link.encode()).decode()); ok, why = connect("ovtype" + name[:4].strip() + name[-3:]); step(f"OpenVPN payload type {name}", ok, why); off()
# OpenVPN files like the panel makes them: with a certificate, or with username and password and no <cert> / <key>
for k in ("pc0", "pc1", "pc2", "pc3", "pp0", "pp1", "pp2", "pp3", "ppno", "ppbad"): do("add", id=k, b64=base64.b64encode(open(f"/tmp/srv/{k}.link").read().strip().encode()).decode())
for a, login in (("pc", "certificate"), ("pp", "username and password")):
    for i, name in enumerate(("plain", "SSL", "WebSocket /ovpn", "WebSocket /ovpn + SSL")):
        ok, why = connect(f"{a}{i}"); d, r = data() if ok and i == 3 else (ok, ""); step(f"Panel file, {login}, {name}", ok and d, why + (", " + r if r else "")); off()
n = len(LOG); do("go", id="ppno"); step("Panel file without a login yet: says that it needs one", logged("needs a username and password", n, 30)); off()
n = len(LOG); do("go", id="ppbad"); ok = logged("wrong username or password", n, 40); time.sleep(3); step("Panel file, wrong password is told clearly", ok and not tunnel()); off()
# The form of an OpenVPN config in WebSocket: a payload box made from the file, no path and host; saving changes nothing
sh("am start -n com.rex.vpn/.MainActivity"); time.sleep(3); was = do("link", id="ovpxwt"); do("edit", id="ovpxwt"); time.sleep(4); xml = ""
for _ in range(3):
    xml = screen()
    if "Payload" in xml: break
    time.sleep(2)
shot("form-ovpn")
step("OpenVPN form: the payload box is filled in, no path and host", "Payload" in xml and "GET /ws HTTP/1.1[crlf]Host: [host]" in xml and 'text="Path"' not in xml and "Proxy port" in xml and "Payload type" in xml and "There is no /ovpn" in xml, was)
size = re.findall(r"(\d+)x(\d+)", sh("wm size"))[-1]; top = [(int(a), int(b), int(c), int(d)) for a, b, c, d in re.findall(r'clickable="true"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)]
save = max((t for t in top if t[1] < int(size[1]) // 6), key=lambda t: t[2], default=None)   # the tick at the top right
if save: sh(f"input tap {(save[0] + save[2]) // 2} {(save[1] + save[3]) // 2}"); time.sleep(3)
now = do("link", id="ovpxwt"); step("OpenVPN form: saving without a change changes nothing", bool(save) and "wsproxytls" in now and sorted(now.split("?")[1].split("&")) == sorted(was.split("?")[1].split("&")) and "Payload" not in screen(), now)
# V2Ray form: the two buttons, and saving without a change keeps proxy, login and payload
def same(l):
    """A link as its parts: how it is written (%3A or :, the order) does not matter."""
    import json, urllib.parse
    return {a: str(b) for a, b in json.loads(base64.b64decode(l[8:] + "===")).items() if str(b)} if l.startswith("vmess") else urllib.parse.unquote(l)
for k in ("cv4", "cv6"):
    was = do("full", id=k); do("edit", id=k); time.sleep(4); xml = ""
    for _ in range(3):
        xml = screen()
        if "Payload" in xml: break
        time.sleep(2)
    shot("form-" + k); top = [(int(a), int(b), int(c), int(d)) for a, b, c, d in re.findall(r'clickable="true"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)]
    save = max((t for t in top if t[1] < int(size[1]) // 6), key=lambda t: t[2], default=None)
    if save: sh(f"input tap {(save[0] + save[2]) // 2} {(save[1] + save[3]) // 2}"); time.sleep(3)
    now = do("full", id=k); step(f"Form of {was[:8]} with payload and proxy: all there, saving changes nothing", bool(save) and same(now) == same(was) and all(x in xml for x in ("Payload, on", "HTTP proxy, on", "CONNECT (for a proxy)", "Proxy address", "Proxy password", "20445" if k == "cv6" else "20446")), f"{was} -> {now}")
do("edit", id="v2"); time.sleep(4); was = do("full", id="v2"); a = screen(); ok = tapd("Payload, off"); b = screen(); ok = tapd("HTTP proxy, off") and ok; c = screen(); shot("form-both"); ok = tapd("Payload, on") and tapd("HTTP proxy, on") and ok; d = screen()
step("Payload and HTTP proxy buttons open and close their boxes", ok and "Payload type" not in a and "GET /v2 HTTP/1.1" in b and "Proxy address" not in b and "CONNECT [host_port]" in c and "Proxy address" in c and "Payload type" not in d and "Proxy address" not in d and do("full", id="v2") == was)
# Username and password in two boxes: filled in from the config, and saving without a change keeps the login
for k, name in (("ssh", "SSH"), ("socks", "SOCKS5"), ("dnstt", "SlowDNS")):
    do("edit", id=k); time.sleep(3); xml = ""
    for _ in range(3):
        xml = screen()
        if "assword" in xml: break
        time.sleep(2)
    shot("form-" + k); two = "sername" in xml and "assword" in xml and "sername:password" not in xml
    top = [(int(a), int(b), int(c), int(d)) for a, b, c, d in re.findall(r'clickable="true"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)]
    save = max((t for t in top if t[1] < int(size[1]) // 6), key=lambda t: t[2], default=None)
    def who():
        l = re.sub(r"[?#].*", "", do("full", id=k)).replace("socks5://", "socks://").rstrip("/"); m = re.match(r"(\w+://)([\w+/=-]+)@(.*)", l)   # some links have the login in base64
        try: return m[1] + base64.b64decode(m[2] + "===").decode() + "@" + m[3] if m else l
        except ValueError: return l
    was = who()
    if save: sh(f"input tap {(save[0] + save[2]) // 2} {(save[1] + save[3]) // 2}"); time.sleep(3)
    now = who(); ok, why = connect(k); step(f"{name} form: username and password in two boxes, saved right", two and now == was and ok, f"{was} -> {now}, {why}"); off()
# A new config: another protocol and back, what was typed is still there (also the other way round)
def pick(now, to): return tap(now) and (time.sleep(1) or tap(to)) and (time.sleep(1) or True)
do("edit"); time.sleep(3); ok = tap("vpn.example.com"); sh("input text typed.example.net"); time.sleep(1)
ok = pick("VLESS", "OpenVPN") and tap("if needed") and ok; sh("input text ovname7"); time.sleep(1)
ok = pick("OpenVPN .SSL", "VLESS") and ok; a = screen(); ok = pick("VLESS", "OpenVPN") and ok; b = screen()
step("New config: changing the protocol and back loses nothing", ok and "typed.example.net" in a and "ovname7" in b, f"{ok} {'typed.example.net' in a} {'ovname7' in b}")
sh("am start -n com.rex.vpn/.MainActivity --activity-clear-top"); time.sleep(3)
# The + button shows the protocols at once; the SSH engine can be changed in the side bar
ok = tapd("Add config"); a = screen(); shot("plus"); ok = tap("Trojan") and ok; time.sleep(2); b = screen()
step("The + button shows all protocols, one tap opens its form", ok and all(x in a for x in ("Subscription", "QR code", "File", "VLESS", "Hysteria2", "OpenVPN", "SSH", "UDP Custom", "Slipstream", "V2Ray DNS")) and "New config" in b and 'text="Trojan"' in b)
sh("am start -n com.rex.vpn/.MainActivity --activity-clear-top"); time.sleep(3)
ok = tapd("Menu"); a = screen(); shot("side"); ok = tap("Classic") and ok; time.sleep(1.5); a2 = screen(); shot("side-classic"); sh("input keyevent 4"); time.sleep(1); n = len(LOG); c, why = connect("ssh"); cl = logged("SSH engine: classic", n, 3); off()
ok = tapd("Menu") and ok; b = screen(); ok = tap("Fast") and ok; time.sleep(1.5); sh("input keyevent 4"); time.sleep(1); n = len(LOG); c2, why2 = connect("ssh"); fa = logged("SSH engine: fast", n, 3); off()
step("Side bar: SSH engine is Fast by itself, Classic and back with one tap", ok and "Full speed" in a and "The old one" in a2 and "The old one" in b and c and c2 and cl and fa, f"{ok} classic {bool(cl)} fast {bool(fa)} {why} {why2}")
# A config made while the VPN runs: the running one stays the chosen one
connect("ssh"); do("edit"); time.sleep(3); ok = pick("VLESS", "SOCKS5") and tap("vpn.example.com"); sh("input text kept.example.net"); sh("input keyevent 111"); time.sleep(1); ok = tap("Save") and ok; time.sleep(2)
sh("am start -n com.rex.vpn/.MainActivity --activity-clear-top"); time.sleep(3); ok = tapd("Menu") and ok; a = screen(); sh("input keyevent 4")
step("A new config made while connected does not take the place of the running one", ok and "● Connected" in a and "(SOCKS5)" not in a, f"{ok} {'● Connected' in a} {'(SOCKS5)' in a}"); off()
# Side bar -> Payload generator: the payload is made, tried with the real config, and put into its form
def usein(): sh("input swipe 500 1500 500 500 300"); time.sleep(1); return tap("Use in my config", 5)
def paygen(k, *taps):
    do("go", id=k); time.sleep(2); off(); sh("am start -n com.rex.vpn/.MainActivity --activity-clear-top"); time.sleep(3)
    tapd("Back")   # the Subscriptions page may still be open from the steps before
    if not (tapd("Menu") and tap("Payload generator", 8)):
        sh("am force-stop com.rex.vpn"); sh("am start -n com.rex.vpn/.MainActivity"); time.sleep(6)
        if not (tapd("Menu") and tap("Payload generator")): return "did not open"
    time.sleep(2)
    for t in taps: tap(t, 5); time.sleep(1)
    shot("pay-" + k); x = screen()
    for _ in range(4):
        if "Test with" in x or "Test again" in x: break
        sh("input swipe 500 1500 500 800 300"); time.sleep(1); x = screen()
    if not (tap("Test with", 3) or tap("Test again", 3)): return "no test button"
    end = time.time() + 45
    while time.time() < end:
        time.sleep(2); x = screen()
        if "It works" in x or "does not work" in x: break
    shot("pay-done-" + k); return re.sub(r"<[^>]*?text=\"([^\"]*)\"[^>]*>", r"\1 | ", x)
x = paygen("cv4"); step("Payload generator: CONNECT through the proxy of a VLESS config works", "It works" in x and "CONNECT" in x, x[-600:])
x = paygen("cv4", "Keep alive", "User agent"); step("Payload generator: CONNECT with keep alive and user agent works", "It works" in x and "Proxy-Connection" in x, x[-600:])
x = paygen("cv1", "My server"); step("Payload generator: VLESS to the own server goes to /v2 and works", "It works" in x and "GET /v2 HTTP" in x, x[-600:])
x = paygen("cv2", "CDN", "2 requests"); step("Payload generator: Trojan TLS with the CDN payload goes to /v2 and works", "It works" in x and "GET /v2 HTTP" in x and "cdn-cgi/trace" in x, x[-600:])
x = paygen("cvc", "My server"); ok = usein(); time.sleep(3); y = screen(); step("Payload generator: for the own server the old proxy goes out of the form", ok and "Edit config" in y and "GET /v2 HTTP" in y and "Proxy address" not in y, f"{ok} " + re.sub(r"<[^>]*?text=\"([^\"]*)\"[^>]*>", r"\1 | ", y)[-500:]); sh("am start -n com.rex.vpn/.MainActivity --activity-clear-top"); time.sleep(2)
x = paygen("sshws"); step("Payload generator: SSH WebSocket works, at /", "It works" in x and "GET / HTTP" in x and "websocket" in x, x[-600:])
x = paygen("sshws", "CDN"); step("Payload generator: the CDN payload works", "It works" in x and "Sec-WebSocket-Key" in x, x[-600:])
x = paygen("sshws", "CDN", "2 requests"); step("Payload generator: the CDN payload with 2 requests works", "It works" in x and "cdn-cgi/trace" in x, x[-600:])
ok = usein(); time.sleep(3); x = screen(); step("Payload generator: puts it into the config's form", ok and "Edit config" in x and "Sec-WebSocket-Key" in x and "CDN, 2 requests" in x, f"{ok} " + re.sub(r"<[^>]*?text=\"([^\"]*)\"[^>]*>", r"\1 | ", x)[-500:]); sh("am start -n com.rex.vpn/.MainActivity --activity-clear-top"); time.sleep(2)
# The panel took inbounds away: one tap on Update takes the new list, the chosen config stays chosen
def sublist(n):
    good = open("/tmp/srv/v2.link").read().strip().split("#")[0]
    l = [f"vless://11111111-2222-3333-4444-{i:012d}@10.9.0.{i}:443?encryption=none&security=none&type=tcp#Sub{i}" for i in range(1, n + 1)]
    if n > 2: l[2] = good + "#Sub3"
    host("sudo sh -c 'echo " + base64.b64encode("\n".join(l).encode()).decode() + " | base64 -d > /tmp/srv/sub.txt'")
def subs(): r = do("subs", id="s1"); return r.split(" ")[0].count("="), r.split("selected=")[-1].split(" ")[0], r
def subpage(): sh("am start -n com.rex.vpn/.MainActivity --activity-clear-top"); time.sleep(3); tapd("Back"); return tapd("Menu") and tap("Subscriptions", 8) and (time.sleep(2) or True)
def ask(): time.sleep(4); return screen()
pin = hashlib.sha256(_ssl.PEM_cert_to_DER_cert(open("/tmp/srv/web.crt").read())).hexdigest()
sublist(20); do("sub", id="s1", name="MyPanel", url="https://10.0.2.2:20457/sub", pin=pin); ok = subpage() and tapd("Update"); time.sleep(4); a = subs()
sel = re.search(r"([\w-]+)=Sub3\b", a[2]); sel = sel[1] if sel else ""; c, why = connect(sel); step("Subscription: 20 configs arrive, one of them connects", ok and a[0] == 20 and bool(sel) and c, f"{ok} {a[0]} {why}")
sublist(6); ok = subpage() and tapd("Update"); x = ask(); shot("sub-new"); b = subs(); step("Subscription: 6 in place of 20 are there after one Update, no question", ok and b[0] == 6 and "Use the new list" not in x, f"{ok} {b[0]}")
step("Subscription: the chosen config stays chosen and connected", b[1] == sel and page(15) is not None and do("state").startswith("on"), f"{sel} {b[1]}")
sublist(2); r = do("subauto", 30, id="s1"); b = subs(); step("Subscription: the automatic update is careful and keeps the old ones", "kept the old ones" in r and b[0] == 6, r)
sublist(0); ok = subpage() and tapd("Update"); time.sleep(4); b = subs(); step("Subscription: an empty answer keeps the old ones", ok and b[0] == 6, str(b[0]))
sublist(1); ok = subpage() and tap("Update all", 5); time.sleep(5); b = subs(); step("Subscription: Update all takes the new list too", ok and b[0] == 1, f"{ok} {b[0]}")
off()
# The panel's own HTTP proxy: only 127.0.0.1:443
c, why = connect("ppx1"); step("Trojan TLS through the panel's own proxy with its CONNECT type", c, why); off()
x = paygen("ppx1"); step("Payload generator: the panel's own proxy is seen by its address and works", "It works" in x and "CONNECT 127.0.0.1:443" in x and "port 3128" in x, x[-700:])
do("edit", id="ppx1"); time.sleep(3); x = screen(); shot("panel-form"); step("Panel proxy: the form shows its type and the note", "CONNECT (ReXUI panel proxy)" in x and "port 3128" in x and "OpenVPN must be on" in x)
was = do("full", id="ppx2"); do("edit", id="ppx2"); time.sleep(3); x = screen(); step("Panel proxy: a saved config with the same address opens as it was", "CONNECT (for a proxy)" in x and "ReXUI" not in x)
do("edit"); time.sleep(3); ok = tap("vpn.example.com"); sh("input text 10.0.2.2"); sh("input keyevent 111"); time.sleep(1); ok = tapd("HTTP proxy, off") and ok; ok = tap("proxy.example.com") and ok; sh("input text 10.0.2.2"); time.sleep(3); x = screen(); shot("panel-auto")
sh("input text 9"); time.sleep(3); y = screen(); sh("input keyevent 67"); time.sleep(3); z = screen()
step("Panel proxy: chosen by itself when both addresses are the same, and only then", ok and "ReXUI panel proxy" in x and "127.0.0.1:443" in x and "ReXUI" not in y and "10.0.2.29" in y and "ReXUI panel proxy" in z, f"{ok} {'ReXUI' in x} {'ReXUI' in y} {'10.0.2.29' in y} {'ReXUI' in z}")
do("edit", id="ppx3"); time.sleep(3); ok = tap("10.0.2.9"); sh("input keyevent 123"); sh("input keyevent 67"); sh("input text 2"); time.sleep(3); x = screen(); shot("panel-own"); step("Panel proxy: a payload of one's own is not touched", ok and "GET /mine" in x and "127.0.0.1:443" not in x and x.count("10.0.2.2") >= 2, f"{ok}")
sh("am start -n com.rex.vpn/.MainActivity --activity-clear-top"); time.sleep(2)
# The guide: from the side bar and from the form
sh("am start -n com.rex.vpn/.MainActivity --activity-clear-top"); time.sleep(3); tapd("Back"); ok = tapd("Menu") and tap("How to set up payloads", 8); time.sleep(2); x = screen(); shot("guide")
ok = tapd("SSH") and ok; sh("input swipe 500 1500 500 900 300"); time.sleep(1); y = screen(); step("Payload guide: opens from the side bar, the path follows the choice", ok and "Before you start" in x and "/v2" in x and "GET / HTTP/1.1" in y and "/v2" not in y and "Use Simple" not in y and "Copy Simple" in y, f"{ok} {'/v2' in x} {'GET / HTTP/1.1' in y} {'/v2' in y}")
was = do("full", id="ppx1"); do("edit", id="ppx1"); time.sleep(3); ok = tapd("How to set up payloads"); time.sleep(2); x = screen(); shot("guide-form"); sh("input swipe 500 1500 500 900 300"); time.sleep(1); ok = tapd("Use Browser") and ok; time.sleep(2); y = screen(); shot("guide-used")
step("Payload guide: Use puts it into the open form, nothing is saved yet", ok and "V2Ray, on" in x and "Edit config" in y and "GET /v2 HTTP/1.1" in y and "User-Agent: [ua]" in y and do("full", id="ppx1") == was, f"{ok} {'V2Ray, on' in x} {'GET /v2' in y}")
do("edit", id="ssh"); time.sleep(3); ok = tapd("How to set up payloads"); time.sleep(2); x = screen(); sh("input swipe 500 1500 500 900 300"); time.sleep(1); ok = tapd("Use Simple") and ok; time.sleep(2); y = screen(); step("Payload guide: from an SSH form it is SSH", ok and "SSH, on" in x and "GET / HTTP/1.1" in y, str(ok))
sh("am start -n com.rex.vpn/.MainActivity --activity-clear-top"); time.sleep(2)
# A config whose proxy address can not be read must not go straight to the server
do("add", id="badpx", b64=base64.b64encode((open("/tmp/srv/v2.link").read().strip().split("#")[0] + "&proxy=10.0.2.2%3A99999#BADPX").encode()).decode())
n = len(LOG); do("go", id="badpx"); time.sleep(4); told = logged("proxy address in this config is wrong", n, 10); up = logged(": Connected", n, 3)
step("A config with a wrong proxy address says so and does not go without the proxy", told and not up, f"told {told} connected {up}"); off()
# The panel is only reachable through the VPN: the update goes through it (straight it can not arrive)
sublist(5); do("sub", id="s2", name="FarPanel", url="https://44.128.0.7:20457/sub", pin=pin); c, why = connect("v2"); n = len(LOG); r = do("subauto", 90, id="s2"); got = do("subs", id="s2").split(" ")[0].count("="); t = logged("came through the VPN", n, 3)
step("Subscription: with the VPN on the update goes through the VPN", c and got == 5 and bool(t), f"{why} {got} {r}")
# Another config while connected: at no moment is there no VPN
do("list"); p = subprocess.Popen(["adb", "shell", "i=0; g=0; while [ $i -lt 500 ]; do ip -o addr show 2>/dev/null | grep -qE 'tun[0-9]' || g=$((g+1)); i=$((i+1)); done; echo gaps $g"], stdout=subprocess.PIPE, text=True)
c, why = connect("ssh"); g1 = p.communicate(timeout=90)[0].strip()
p = subprocess.Popen(["adb", "shell", "i=0; g=0; while [ $i -lt 500 ]; do ip -o addr show 2>/dev/null | grep -qE 'tun[0-9]' || g=$((g+1)); i=$((i+1)); done; echo gaps $g"], stdout=subprocess.PIPE, text=True)
c2, why2 = connect("ovpn", 25); g2 = p.communicate(timeout=90)[0].strip()
step("Switch: the VPN stays there while it changes to another config", c and c2 and g1 == "gaps 0" and g2 == "gaps 0", f"{g1} {g2} {why} {why2}"); off(); step("Switch, then Stop: the VPN is gone", not tunnel())
# A server that is not there: V2Ray says "connected", but the screen tells that nothing comes through. And one try is one try
do("add", id="deadv", b64=base64.b64encode(b"vless://11111111-2222-3333-4444-555555555555@10.0.2.2:20999?encryption=none&security=none&type=tcp#Dead").decode()); do("add", id="deads", b64=base64.b64encode(re.sub(r":\d+\?", ":20999?", do("full", id="ssh"), 1).encode()).decode())
sh("am start -n com.rex.vpn/.MainActivity --activity-clear-top"); time.sleep(2); n = len(LOG); do("go", id="deadv"); t = logged("No internet through this config", n, 60); x = ""
for _ in range(8):
    time.sleep(2); x = screen()
    if "No internet" in x: break
shot("no-internet"); sh("cmd statusbar expand-notifications"); time.sleep(2); y = sh("dumpsys notification --noredact | grep -A60 com.rex.vpn", 20); shot("no-internet-card"); sh("cmd statusbar collapse")
step("Connected without internet: the screen, the card and the log say it", bool(t) and 'text="No internet"' in x and "No internet through this config" in y, f"log {bool(t)} screen {'No internet' in x} card {'No internet through' in y}")
off(); n = len(LOG); do("go", id="deads"); logged("(try 3)", n, 40); l = LOG[n:]; off(); step("Reconnect tries: one try is one connection, not three", sum("Error: " in a for a in l) == 3 and not any(": Try " in a for a in l) and any("(try 3)" in a for a in l), str(l[-8:]))
c, why = connect("v2"); x = screen(); step("After that a good config shows Connected", c and 'text="Connected"' in x, why); off()
# An own tab: made in the menu, what comes in while it is open stays in it, held and moved, renamed
sh("am start -n com.rex.vpn/.MainActivity --activity-clear-top"); time.sleep(2); ok = tapd("More") and tap("New tab", 5); time.sleep(1); ok = tap("Tab name", 5) and ok; sh("input text Work"); time.sleep(1); shot("tab-new"); ok = tap("Create", 5) and ok; time.sleep(2); x = screen(); shot("tab-own")
sh("am start -a android.intent.action.VIEW -d 'vless://11111111-2222-3333-4444-555555555555@10.9.9.9:443?type=tcp#InTab' com.rex.vpn"); time.sleep(3); ok = tap(r'(?<=text=")(?i:add)(?=")', 5) and ok; time.sleep(3); y = screen(); shot("tab-with")
step("Own tab: made in the menu, a config that comes in stays in it", ok and "This tab is empty" in x and "InTab" in y and "Work" in y, f"{ok} {'This tab is empty' in x} {'InTab' in y}")
def tabs():
    size = re.findall(r"(\d+)x(\d+)", sh("wm size"))[-1]; x = screen(); return sorted((int(m[2]), m[1], (int(m[2]) + int(m[4])) // 2, (int(m[3]) + int(m[5])) // 2) for m in re.finditer(r'text="(Default|MyPanel|FarPanel|Work)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', x) if int(m[3]) < int(size[1]) // 3)
a = tabs(); w = [t for t in a if t[1] == "Work"]; f = [t for t in a if t[1] == "FarPanel"]
if w and f: sh(f"input draganddrop {w[0][2]} {w[0][3]} {f[0][2] - 60} {f[0][3]} 1500", 20); time.sleep(3)
b = tabs(); shot("tab-moved"); sh("am force-stop com.rex.vpn"); do("list"); sh("am start -n com.rex.vpn/.MainActivity --activity-clear-top"); time.sleep(4); d = tabs()
na, nb, nd = [[t[1] for t in l] for l in (a, b, d)]; step("Tabs: hold one and move it, the order stays after a restart", "Work" in na and "FarPanel" in nb and na.index("FarPanel") < na.index("Work") and nb.index("Work") < nb.index("FarPanel") and nd == nb, f"{na} {nb} {nd}")
w = [t for t in d if t[1] == "Work"]
if w: sh(f"input swipe {w[0][2]} {w[0][3]} {w[0][2]} {w[0][3]} 900"); time.sleep(2)
x = screen(); shot("tab-menu"); ok = tap("Delete", 4); time.sleep(1); y = screen(); ok = tap("(?i:Move them)", 4) and ok; time.sleep(2); z = tabs()
step("Own tab: hold and let go shows its menu, its configs can move to Default", ok and "Rename" in x and "Work" not in [t[1] for t in z], f"{ok} {'Rename' in x} {z}")
sh("am start -n com.rex.vpn/.MainActivity --activity-clear-top"); time.sleep(2); ok = tapd("Menu"); x = screen()
for _ in range(3): sh("input swipe 300 1500 300 500 300")
time.sleep(1); y = screen(); shot("side-end"); step("Side bar: the support group is there, no line under the list", ok and "Support group" in y and "own servers only" not in x + y); sh("input keyevent 4"); sh("am force-stop com.rex.vpn"); do("list")
# >>> part 3
# Side bar -> Network test, on the real network (the VPN is off, then on)
def texts(x): return [t for t in re.findall(r'text="([^"]+)"', x) if t.strip()]
def nettest(tool, wait=60, **boxes):
    """Open the page, choose the tool, fill the boxes, start; gives back the screen when it is done."""
    sh("am start -n com.rex.vpn/.MainActivity --activity-clear-top"); time.sleep(3)
    if not (tapd("Menu") and tap("Network test")):   # with traffic on the screen the phone's own reader sometimes gives nothing: once more from the start
        sh("am start -n com.rex.vpn/.MainActivity --activity-clear-task --activity-new-task"); time.sleep(4)
        if not (tapd("Menu") and tap("Network test")): return "did not open"
    time.sleep(2); tapd(tool); time.sleep(1)
    for label, text in boxes.items():
        xml = screen(); xml = xml[max(0, xml.find("open or not")):]; m = re.search(r'text="' + label.replace("_", " ") + r'[^"]*".*?class="android.widget.EditText"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml, re.S)
        if not m: return "no box " + label
        a = list(map(int, m.groups())); sh(f"input tap {a[2] - 30} {(a[1] + a[3]) // 2}"); time.sleep(.7); sh("input keyevent KEYCODE_MOVE_END"); sh("input keyevent " + "67 " * 60); sh(f"input text '{text}'")
    sh("input keyevent 111"); time.sleep(.5)
    if "Test again" not in screen() or boxes: tap("Start", 3) or tap("Test again", 3)
    end = time.time() + wait; xml = ""
    while time.time() < end:
        time.sleep(2); xml = screen()
        if "Test again" in xml and "Testing…" not in xml: break
    time.sleep(1); xml = screen(); shot("net-" + tool.split()[0].lower())
    for _ in range(3): sh("input swipe 500 1500 500 500 300"); time.sleep(1); xml += screen()   # the end of a long result
    return re.sub(r"<[^>]*?text=\"([^\"]*)\"[^>]*>", r"\1 | ", xml)
do("go", id="v2"); time.sleep(2); off()
x = nettest("Test all", 90, Host="10.0.2.2", Port="20001"); step("Network test, all: a config that works", "Open" in x and "It connects, and a website answers" in x, x[-700:])
x = nettest("Port", Host="10.0.2.2", Ports="20999"); step("Network test, port: a closed one is told, with the reason", "nothing listens on port 20999" in x, x[-400:])
x = nettest("SNI / TLS", Host="10.0.2.2", Port="20444", SNI="web"); step("Network test, TLS: handshake and certificate", "TLSv1.3" in x and "Certificate" in x, x[-500:])
x = nettest("Host", Host="www.google.com", Port="443"); step("Network test, host: HTTP and HTTPS answer", "HTTPS" in x and "200" in x, x[-400:])
if "wlan" in sh("ip route get 1.1.1.1"):   # the page stays open while the network changes; its card is at the top
    def top(): [sh("input swipe 500 700 500 1900 200") for _ in range(3)]; time.sleep(1); return texts(screen())
    a = top(); sh("svc wifi disable"); t = time.time()
    while time.time() - t < 25 and ("wlan" in sh("ip route get 1.1.1.1") or " dev " not in sh("ip route get 1.1.1.1")): time.sleep(1)
    time.sleep(3); tap("Test again", 5); time.sleep(6); b = top(); sh("svc wifi enable"); time.sleep(15); net = lambda l: [x for x in l if x == "Wi-Fi" or x.startswith("Mobile data")]
    step("Network test: the card shows the new network after a change", net(a) == ["Wi-Fi"] and len(net(b)) == 1 and net(b)[0].startswith("Mobile data"), f"{net(a)} then {net(b)}, {b[:8]}")
x = nettest("DNS"); step("Network test, DNS: times, and the fastest can be used", "fastest" in x and " in the app" in x, x[-500:])
connect("ssh"); x = nettest("DNSTT", 90, Tunnel_domain="t.test.lan", Resolvers="10.0.2.2:5300"); step("Network test, DNSTT: the tunnel answers, also with the VPN on", "DNSTT works on this network" in x, x[-400:]); off()
connect("v2"); x = nettest("Port", Host="44.128.0.7", Ports="20457,20999"); step("Network test with the VPN on: goes through it, open and closed are told right", "go through the VPN" in x and "1 of 2 open: 20457" in x, x[-600:])
x = nettest("Response", Address="google.com"); step("Response checker with the VPN on: every redirect is shown", "HTTP/1.1 301" in x and re.search(r"30\d → \d{3}", x) is not None, x[-900:])
x = nettest("Test all", 90, Host="www.google.com", Port="443"); step("Network test, all, through the VPN", "TLSv1.3" in x and "through the VPN" in x, x[-700:])
x = nettest("Speed", 60); step("Network test, speed through the VPN", len(re.findall(r"\d Mbps", x)) >= 2, x[-400:])
x = nettest("IPv6 / UDP"); step("Network test, UDP through the VPN", "Open through the VPN" in x, x[-400:]); off()
x = nettest("Response", Address="http://www.google.com/", Own_headers="X-Test:1"); step("Network test, response checker: status, times, headers and what was sent", "HTTP/1.1 200" in x and "Headers (" in x and "What was sent" in x and "X-Test:1" in x, x[-900:])
x = nettest("Port", Host="10.0.2.2", Ports="20001,20022,20999"); step("Network test, several ports: open, what it says, closed", "2 of 3 open" in x and "SSH-2.0" in x and "20999  closed" in x, x[-500:])
x = nettest("Route", 100, Host="10.0.2.2"); step("Network test, route: reaches the server", "Route to 10.0.2.2" in x and "the server" in x, x[-400:])
x = nettest("Speed", 60); step("Network test, speed: download and upload", "Download" in x and "Upload" in x and len(re.findall(r"\d Mbps", x)) >= 2, x[-400:])
x = nettest("Ping", Host="10.0.2.2"); step("Network test, ping: average, jitter and loss", "jitter" in x and "loss" in x, x[-400:])
x = nettest("IPv6 / UDP"); step("Network test, IPv6 and UDP", "UDP" in x and "QUIC" in x and "IPv6" in x, x[-400:])
# The same screens in the light theme, as pictures
if tapd("Menu") and tap("Light theme"):
    time.sleep(3); tapd("Add config"); shot("light-plus"); sh("input keyevent 4"); time.sleep(1); tapd("Menu"); shot("light-side"); sh("input keyevent 4")
    for k in ("ssh", "ovpxwt", "cv4", "cv6"): do("edit", id=k); time.sleep(3); shot("light-form-" + k)
    sh("am start -n com.rex.vpn/.MainActivity --activity-clear-top"); time.sleep(3); tapd("Menu"); tap("Dark theme"); time.sleep(3)
for k, want in (("ovtls", "OpenVPN SSL · Connected"), ("ssh", "SSH · Connected")):   # the text of the real card, drawn like Android draws it
    ok, why = connect(k); time.sleep(3); got = do("card"); step(f"The card in the notification bar says: {want}", ok and want in got, got); off()
# The server was installed again (new SSH keys): connects at once, with both engines
HUP = "; sudo kill -HUP $(cat /tmp/srv/sshd.pid); sleep 1"; NEW = "sudo rm -f /etc/ssh/ssh_host_*; sudo ssh-keygen -A" + HUP
n = len(LOG); ok, why = connect("ssh"); off(); first = next((l.split("Fingerprint: ")[1].strip() for l in LOG[n:] if "Fingerprint: " in l), "")
host("sudo mkdir -p /tmp/hk; sudo cp -p /etc/ssh/ssh_host_* /tmp/hk/")
for eng in ("Fast", "Classic"):
    do("set", k="sshengine", v=eng); host(NEW); n = len(LOG); ok, why = connect("ssh")
    step(f"{eng} engine, server installed again: connects at once and says it in the log", ok and logged("has a new SSH key", n, 2), why); off()
do("set", k="sshengine", v="Fast")
# a config with a key in its link: refused in clear words; with its first server it connects
link = open("/tmp/srv/ssh.link").read().strip(); a, _, name = link.partition("#"); a += ("&" if "?" in a else "?") + "hk=" + urllib.parse.quote(first, safe="")
do("add", id="sshhk", b64=base64.b64encode((a + "#withkey").encode()).decode())
n = len(LOG); do("go", id="sshhk"); no = logged("holds the key of another SSH server", n, 25); off(); step("A link with its own key takes no other server and says why", bool(first and no), first[:14])
host("sudo cp -p /tmp/hk/ssh_host_* /etc/ssh/" + HUP); ok, why = connect("sshhk"); step("…and connects to its own server", ok, why); off()
# A phone in Arabic: the screen must not be turned around, numbers stay readable, and connecting works
sh("cmd locale set-app-locales com.rex.vpn --locales ar-EG"); sh("am force-stop com.rex.vpn"); sh("am start -n com.rex.vpn/.MainActivity"); time.sleep(6)
arabic = do("num"); xml = ""
for _ in range(4):
    xml = screen()
    if "الرئيسية" in xml and "السجل" in xml: break
    time.sleep(3)
def left(t): m = re.search(r'text="' + t + r'"[^>]*bounds="\[(\d+),', xml); return int(m[1]) if m else -1
step("Arabic phone: the bar at the bottom is not turned around, no Arabic digits", "1.5" not in arabic and 0 <= left("الرئيسية") < left("السجل") and not re.search("[\u0660-\u0669]", xml), f"{arabic}, home {left('الرئيسية')}, logs {left('السجل')}")
for k, name in (("ssh", "SSH"), ("sshwst", "SSH WebSocket + TLS"), ("v2", "VLESS"), ("wg", "WireGuard"), ("ovpn", "OpenVPN"), ("v2dns", "V2Ray + DNS")):
    ok, why = connect(k); step(f"Arabic phone: {name}", ok, why)
off(); do("edit", id="ppx1"); time.sleep(4); x = screen(); shot("panel-arabic"); step("Arabic phone: the new words are in Arabic", "لبروكسي" in x and "3128" in x)
sh("cmd locale set-app-locales com.rex.vpn --locales ''")
# The languages of the app: every screen, and back to English
def see(name, act="MainActivity", menu=False, wait=3):
    sh("am start -n com.rex.vpn/.MainActivity --activity-clear-top"); time.sleep(wait)
    if act != "MainActivity": do("open", act=act); time.sleep(3)
    if menu: tapd(menu); time.sleep(1)
    x = screen(); shot(name); return x
WORD = {"ar": ("غير متصل", "الاشتراكات"), "fa": ("متصل نیست", "اشتراک‌ها"), "ru": ("Не подключено", "Подписки"), "zh": ("未连接", "订阅")}; MENU = {"ar": "Menu", "fa": "Menu", "ru": "Menu", "zh": "Menu"}
for lang, (off_, subs_) in WORD.items():
    do("set", k="lang", v=lang); sh("am force-stop com.rex.vpn"); x = see(f"lang-{lang}-main", wait=6); y = see(f"lang-{lang}-menu", menu=MENU[lang], wait=1); sh("input keyevent 4"); step(f"Language {lang}: main screen and menu", off_ in x and subs_ in y and "Not Connected" not in x, " | ".join(texts(x) + texts(y))[:300])
    do("edit"); time.sleep(3); shot(f"lang-{lang}-form"); x = texts(screen()); sh("input keyevent 4"); time.sleep(1); step(f"Language {lang}: the form", not {"Address", "Port", "Password", "Security", "Save"} & set(x), str(x)[:300])
do("set", k="lang", v="ar"); do("go", id="ssh"); time.sleep(8); x = see("lang-ar-on")
for _ in range(4):   # the numbers on the screen change every second, and then Android's tool may read nothing at all
    if texts(x): break
    time.sleep(2); x = screen()
step("Language ar: connected, in words of the language", "متصل" in x and do("state").startswith("on"), " | ".join(texts(x))[:300]); off()
do("set", k="lang", v=""); sh("am force-stop com.rex.vpn")
finish()
