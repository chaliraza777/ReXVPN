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

subprocess.run("adb install -g /tmp/new.apk",shell=True); setup()
sh("wm size 720x1600"); sh("wm density 280"); time.sleep(3)
sh("am start -n com.rex.vpn/.MainActivity"); time.sleep(6)
rx(do='add',id=k,b64=link); time.sleep(3); say(ask('groups',id=k,n='300')); time.sleep(3)
G=['V2','One','Three','Forty','Big']
def page():
    x,t=texts()
    for g in G[1:]:
        if any(re.fullmatch(g+r' server \d+',a) for a in t): return G.index(g)
    return 0
def many(where,y,ms):
    ok=n=0; p=page(); path=[p]
    for step in (1,1,1,1,-1,-1,-1,-1,1,1,1,1,-1,-1,-1,-1):
        a,b=(610,110) if step==1 else (110,610)
        sh(f"input swipe {a} {y} {b} {y} {ms}"); time.sleep(1.5); q=page(); path.append(q)
        want=min(4,max(0,p+step)); n+=want!=p; ok+=(q==want and want!=p); p=q
    say(f"{where} {ms} ms: {ok} of {n} slides | pages {path} | "+' | '.join(l.strip() for l in sh("dumpsys gfxinfo com.rex.vpn").splitlines() if re.search(r'Total frames|Janky frames:|50th percentile|90th percentile',l)))
    sh("dumpsys gfxinfo com.rex.vpn reset"); return ok,n
sh("am start -n com.rex.vpn/.MainActivity"); time.sleep(4); sh("dumpsys gfxinfo com.rex.vpn reset")

for _ in range(3):
    x,t=texts(); m=re.search(r'text="Later"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',x)
    if m: a=list(map(int,m.groups())); sh(f"input tap {(a[0]+a[2])//2} {(a[1]+a[3])//2}"); time.sleep(3)
say("home: "+' / '.join(texts()[1])[:200])
many("Home",900,120); many("Home",900,300)
sh("input keyevent HOME"); time.sleep(1); sh("su 0 am start -n com.rex.vpn/.SwitchActivity"); time.sleep(3)
r=[many("Switch",1470,120),many("Switch",1470,300)]
check("Switch slides", all(a>=b-1 for a,b in r)); full("sw-end")
# chips: tap each one
x,t=texts()
for g in ('Big','Default','Forty','One'):
    m=re.search(r'text="'+g+r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',x)
    if m: a=list(map(int,m.groups())); sh(f"input tap {(a[0]+a[2])//2} {(a[1]+a[3])//2}"); time.sleep(2); say(f"   chip {g}: page {G[page()]}"); x,t=texts()
for l in ("Big",):
    a=[int(v) for v in re.search(r'text="Big"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',x).groups()]; sh(f"input tap {(a[0]+a[2])//2} {(a[1]+a[3])//2}"); time.sleep(2); full("sw-big")
sh("input motionevent DOWN 610 1470"); [sh(f"input motionevent MOVE {c} 1470") for c in (560,480,420,360)]; time.sleep(1); full("sw-mid"); sh("input motionevent UP 360 1470")
time.sleep(2); say("after a half slide: "+G[page()])
sh("input keyevent BACK"); rx(do='go',id='Three2'); time.sleep(10); sh("am start -n com.rex.vpn/.MainActivity"); time.sleep(4); full("home"); 
sh("cmd uimode night no"); rx(do='light'); 
say("===== FAILED: "+(', '.join(bad) or 'none'))
