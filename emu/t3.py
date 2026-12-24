import subprocess, time, base64, threading, re, sys, os
T0=time.time(); R=open('/tmp/out/report.txt','w'); bad=[]
def say(s):
    l=f"{time.time()-T0:7.1f} {s}"; print(l,flush=True); R.write(l+"\n"); R.flush()
def sh(c,t=40):
    try: return subprocess.run(['adb','shell',c],capture_output=True,text=True,timeout=t).stdout.strip()
    except subprocess.TimeoutExpired: return 'TIMEOUT'
def rx(**k): return sh("am broadcast --receiver-foreground -a rx.TEST -n com.rex.vpn/.TestRx "+' '.join(f"--es {a} '{b}'" for a,b in k.items()))
lc=subprocess.Popen(['adb','logcat','-v','time','-s','REX:I','AndroidRuntime:E'],stdout=subprocess.PIPE,text=True)
LAST=[]
def logs():
    for l in lc.stdout:
        LAST.append(l.strip()); say("   | "+l.strip()[6:260])
def card(tap=None):
    """What the notification says (its real views); tap = press one of its buttons."""
    n=len(LAST); rx(do='notif',**({'tap':tap} if tap else {})); time.sleep(1.5)
    return ' '.join(x for x in LAST[n:] if 'TEST notif' in x or 'TEST tap' in x)
def said(t,since): return any(t in x for x in LAST[since:])
threading.Thread(target=logs,daemon=True).start()
Q="printf 'GET /generate_204 HTTP/1.0\\r\\nHost: connectivitycheck.gstatic.com\\r\\n\\r\\n' | timeout %d nc -4 -w %d connectivitycheck.gstatic.com 80 2>&1 | head -1"
def net(t=3): return ' 204' in sh(Q%(t,t),20)
def vpn():
    d=sh("ip -o addr show | grep -E 'tun[0-9]' | head -3"); return bool(d)
def notif():
    d=sh("dumpsys notification --noredact | grep -A60 'pkg=com.rex.vpn' | grep -E 'android.title=|android.text=|channel=' | head -4"); return ' '.join(d.split())[:260]
def shade(tag):
    """What the user really reads on the notification."""
    sh("cmd statusbar expand-notifications"); time.sleep(2)
    sh("uiautomator dump /sdcard/u.xml"); x=sh("cat /sdcard/u.xml")
    subprocess.run(f"adb exec-out screencap -p > /tmp/out/{tag}.png",shell=True)
    pic(tag)
    t=[a for a in re.findall(r'text="([^"]+)"',x)]
    say("   shade "+tag+": "+' / '.join(t)[:400]); return x,' / '.join(t)
def pic(tag):
    if True: return
    subprocess.run(f"convert /tmp/out/{tag}.png -crop 1080x1100+0+0 -resize 50% -quality 55 /tmp/out/{tag}.jpg",shell=True)
    b=base64.b64encode(open(f"/tmp/out/{tag}.jpg","rb").read()).decode()
    for i in range(0,len(b),3000): print(f"PIC {tag} {b[i:i+3000]}",flush=True)
def closed(tag,x):
    sh("input tap 964 642"); time.sleep(2)
    m=None if 1 else re.search(r'content-desc="Collapse"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',x)
    if m: a=list(map(int,m.groups())); sh(f"input tap {(a[0]+a[2])//2} {(a[1]+a[3])//2}"); time.sleep(2)
    subprocess.run(f"adb exec-out screencap -p > /tmp/out/{tag}.png",shell=True); pic(tag)
def full(tag):
    subprocess.run(f"adb exec-out screencap -p > /tmp/out/{tag}.png; convert /tmp/out/{tag}.png -resize 40% -quality 55 /tmp/out/{tag}.jpg",shell=True)
    b=base64.b64encode(open(f"/tmp/out/{tag}.jpg","rb").read()).decode()
    for i in range(0,len(b),3000): print(f"PIC {tag} {b[i:i+3000]}",flush=True)
def close(): sh("cmd statusbar collapse"); time.sleep(1)
def upto(n,want=True,label=''):
    s=time.time()
    while time.time()-s<n:
        if net()==want: say(f"   {label}: ok after {time.time()-s:.0f}s"); return True
    say(f"   {label}: NOT ok in {n}s"); return False
def check(name,ok): say(("PASS " if ok else "FAIL ")+name); bad.append(name) if not ok else None; return ok
def wait_ip(up):
    for _ in range(40):
        a='default' in sh("ip route show table all | grep -E 'wlan0|eth0|rmnet|radio0'")
        if a==up: return
        time.sleep(1)
def run_during(sec):
    s=time.time(); ok=n=0
    while time.time()-s<sec:
        n+=1; ok+=net(4); time.sleep(1)
    return ok,n

HZ=100
def procs():
    out={}
    for l in sh("ps -A -o PID,NAME,ARGS | grep com.rex.vpn | grep -v grep").splitlines():
        f=l.split(None,2)
        if f and f[0].isdigit(): out[f[0]]=f[1]
    return out
def ticks():
    t={}
    for p,n in procs().items():
        s=sh(f"su 0 cat /proc/{p}/stat")
        if ')' in s:
            f=s[s.rindex(')')+2:].split(); t[p+' '+n]=int(f[11])+int(f[12])
    return t
def threads():
    p=sh("pidof com.rex.vpn").split()[0]
    d={}
    for l in sh(f"su 0 sh -c 'for t in /proc/{p}/task/*; do cat $t/stat; done'").splitlines():
        if ')' in l:
            n=l[l.index('(')+1:l.rindex(')')]; f=l[l.rindex(')')+2:].split(); d[l.split()[0]+':'+n]=int(f[11])+int(f[12])
    return d
def mem():
    m=sh("dumpsys meminfo com.rex.vpn"); g=lambda k:(re.search(k+r":?\s+([\d]+)",m) or [0,0])[1]
    kids=0
    for p,n in procs().items():
        if p not in sh("pidof com.rex.vpn").split(): kids+=int((re.search(r"VmRSS:\s+(\d+)",sh(f"su 0 cat /proc/{p}/status")) or [0,0])[1])
    return f"PSS total {int(g('TOTAL PSS') or g('TOTAL'))//1024} MB | java {int(g('Java Heap'))//1024} | native {int(g('Native Heap'))//1024} | code {int(g('Code'))//1024} | graphics {int(g('Graphics'))//1024} | other {int(g('Private Other'))//1024} | helpers RSS {kids//1024} MB | threads {len(threads())}"
def measure(name,sec=45):
    a,ta,t0=ticks(),threads(),time.time(); time.sleep(sec); b,tb,dt=ticks(),threads(),time.time()-t0
    tot=sum(b[k]-a.get(k,0) for k in b)/HZ/dt*100
    top=sorted(((tb[k]-ta.get(k,0),k) for k in tb),reverse=True)[:7]
    say(f"PERF {name}: CPU {tot:.1f}% of one core | {mem()}"); say("     top: "+', '.join(f"{k.split(':')[1]} {v/HZ/dt*100:.1f}%" for v,k in top if v))

def logged(what,n):
    for _ in range(12):
        x=[l for l in LAST[n:] if what in l]
        if x: return x[-1].split('TEST ',1)[1]
        time.sleep(1)
    return 'NOTHING'
def ask(what,**k): n=len(LAST); rx(do=what,**k); return logged('TEST '+what,n)
def texts():
    sh("uiautomator dump /sdcard/u.xml"); x=sh("cat /sdcard/u.xml"); return x,[a for a in re.findall(r'text="([^"]+)"',x)]
k=os.environ.get('ONLY','v2'); link=base64.b64encode(open(f'/tmp/srv/{k}.link').read().strip().encode()).decode()
def setup():
    sh("appops set com.rex.vpn ACTIVATE_VPN allow"); sh("dumpsys deviceidle whitelist +com.rex.vpn"); sh("settings put global stay_on_while_plugged_in 0"); sh("locksettings set-disabled true"); sh("settings put system screen_off_timeout 1800000")
def heavy(tag):
    sh("am start -n com.rex.vpn/.MainActivity"); time.sleep(8)
    rx(do='go',id=k); time.sleep(10); say("page "+str(net(8))+" vpn "+str(vpn()))
    check(tag+" connected, a page opens", net(8) or net(8))
    measure(tag+" 344 configs, app open"); sh("input keyevent HOME"); time.sleep(6); measure(tag+" 344 configs, home screen",60)
    sh("input keyevent SLEEP"); time.sleep(8); measure(tag+" 344 configs, screen off",125); sh("input keyevent WAKEUP"); sh("wm dismiss-keyguard"); time.sleep(3)
say("##### old version"); subprocess.run("adb install -g /tmp/old.apk",shell=True); setup()
sh("am start -n com.rex.vpn/.MainActivity"); time.sleep(6)
rx(do='add',id=k,b64=link); time.sleep(3); say(ask('groups',id=k,n='300')); time.sleep(3)
if os.environ.get('OLD')=='1': heavy(k+" OLD")
else: sh("am start -n com.rex.vpn/.MainActivity"); rx(do='go',id=k); time.sleep(12); run_during(40)
rx(do='stop'); time.sleep(6); u1=ask('usage'); say(u1)
say("##### update to the new version"); subprocess.run("adb install -r -g /tmp/new.apk",shell=True); setup(); time.sleep(3)
u2=ask('usage'); say(u2)
used=lambda u: u.split('[')[1].split(']')[0] if '[' in u else u
check("data counters are the same after the update", used(u1)==used(u2) and len(used(u1))>5)
check("history is the same after the update", re.search(r'days=\d+ hist=\d+',u1).group(0)==re.search(r'days=\d+ hist=\d+',u2).group(0))
(heavy(k+" NEW") if os.environ.get('OLD')=='1' else (sh("am start -n com.rex.vpn/.MainActivity"),time.sleep(5),rx(do='go',id=k),time.sleep(12),run_during(35))); u3=ask('usage'); say(u3)
val=lambda u,i: int(used(u).split(', ')[0].split(':')[i])
check("counters go on counting", val(u3,1)>val(u2,1))
# the counters survive a kill and a change of the list
sh("am force-stop com.rex.vpn"); time.sleep(2); u4=ask('usage'); say(u4); check("counters survive a kill", val(u4,1)>=val(u3,1))
rx(do='add',id='zz',b64=link); time.sleep(2); u5=ask('usage'); check("counters stay after the list is saved", used(u5)==used(u4)); say(u5)
# who may use the ports inside the phone
sh("am start -n com.rex.vpn/.MainActivity"); time.sleep(5); rx(do='go',id=k); time.sleep(12); check("connected again", net(8) or net(8))
uid=sh("su 0 stat -c %u /data/data/com.rex.vpn").strip()
ports=[]
for l in (sh("su 0 cat /proc/net/tcp")+"\n"+sh("su 0 cat /proc/net/tcp6")).splitlines():
    f=l.split()
    if len(f)>7 and f[3]=='0A' and f[7]==uid: ports.append((f[1].split(':')[0],int(f[1].split(':')[1],16)))
say(f"ports of ReX VPN: {ports}")
for a,p in ports:
    r=sh(f"printf '\\x05\\x01\\x00' | timeout 4 nc -w 3 127.0.0.1 {p} | xxd -p",10); say(f"   port {p}, no login: answer '{r}'"); check(f"port {p} refuses other apps", r in ('05ff','') )
if k=='ssh': check("SSH has its local port", len(ports)>=2)
# Switch list
sh("input keyevent HOME"); time.sleep(1); sh("dumpsys gfxinfo com.rex.vpn reset")
n=len(LAST); t0=time.time(); say(sh("su 0 am start -W -n com.rex.vpn/.SwitchActivity")[:300]); time.sleep(2); full(k+"-sw1")
x,t=texts(); say("switch: "+' / '.join(t)[:300]); check("Switch opens on the running config", any('Connected' in a for a in t) and any(a=='Default' for a in t))
def slide(a,b,y=2180,ms=180): sh(f"input swipe {a} {y} {b} {y} {ms}"); time.sleep(1.2)
seen=[]
for name in ("One server 1","Three server 3","Forty server 2","Big server 2"):
    for _ in range(4):   # this phone is slow and loses some touches (Home too)
        slide(950,150,ms=300); x,t=texts()
        if name in t: break
    seen.append(name in t); say(f"   slide: {name} {name in t} | "+' / '.join(t)[:160])
    if name.startswith(("Three","Big")): full(k+"-sw-"+name.split()[0])
check("slide left goes through every group", all(seen))
for _ in range(3): sh("input swipe 540 2100 540 900 120")
time.sleep(1); x,t=texts(); say("   scrolled: "+' / '.join(t)[:200]); check("the big list scrolls", not 'Big server 1' in t)
for _ in range(8):
    slide(150,950,ms=300); x,t=texts()
    if 'Three server 3' in t: break
check("slide right goes back", 'Three server 3' in t); say("   back: "+' / '.join(t)[:160])
sh("input motionevent DOWN 950 2180"); [sh(f"input motionevent MOVE {c} 2180") for c in (900,800,650,500)]; full(k+"-sw-mid"); sh("input motionevent UP 500 2180"); time.sleep(1)
say("frames: "+' | '.join(l.strip() for l in sh("dumpsys gfxinfo com.rex.vpn").splitlines() if re.search(r'Total frames|Janky frames:|90th|99th',l)))
say(mem())
x,t=texts(); m=re.search(r'text="(One|Three|Forty) server (?:1|2|3)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',x)
if m:
    n=len(LAST); a=list(map(int,m.groups()[1:])); sh(f"input tap {(a[0]+a[2])//2} {(a[1]+a[3])//2}"); time.sleep(12)
    check("a tap in another group moves the VPN there", net(8) or net(8)); say(card())
else: check("a config to tap",False)
sh("am start -n com.rex.vpn/.MainActivity"); time.sleep(4); full(k+"-home"); x,t=texts(); say("home: "+' / '.join(t)[:500]); check("Home shows the page of the config chosen in Switch", any(re.fullmatch(r'(One|Three|Forty|Big) server \d+',a) for a in t)); check("the time is whole", any(re.fullmatch(r'\d\d:\d\d:\d\d',a) for a in t))
# old promises
say("airplane"); sh("cmd connectivity airplane-mode enable"); time.sleep(25); say(card()); sh("cmd connectivity airplane-mode disable"); check("comes back after airplane mode", upto(60,True,'back'))
dl=os.environ.get('DL','')
if dl:
    host,path=re.match(r'http://([^/]+)(/.*)',dl).groups()
    for i in range(2): subprocess.Popen(["adb","shell",f"printf 'GET {path} HTTP/1.0\\r\\nHost: {host}\\r\\n\\r\\n' | timeout 45 nc -4 -w 45 {host} 80 > /dev/null"])
    time.sleep(5); a=ask('usage'); measure(k+" download",25); say(card())
rx(do='stop'); time.sleep(4); check("stop: tunnel gone", not vpn()); check("no crash", not any('FATAL' in l for l in LAST))
say("===== FAILED: "+(', '.join(bad) or 'none'))
