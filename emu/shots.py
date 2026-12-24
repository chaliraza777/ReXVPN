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
    subprocess.run(f"adb exec-out screencap -p > /tmp/out/{tag}.png; convert /tmp/out/{tag}.png -resize 50% -quality 72 /tmp/out/{tag}.jpg",shell=True)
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

def tapt(name,exact=True):
    x,_=texts()
    for m in re.finditer(r'<node[^>]*?(?:text|content-desc)="([^"]*)"[^>]*?>',x):
        g=re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',m.group(0)); d=re.search(r'content-desc="([^"]*)"',m.group(0)).group(1); q=re.search(r' text="([^"]*)"',m.group(0)).group(1)
        if g and (name in (d,q) if exact else (name in d or name in q)):
            a=list(map(int,g.groups())); sh(f"input tap {(a[0]+a[2])//2} {(a[1]+a[3])//2}"); time.sleep(2); return True
    say("   not found: "+name); return False
def back(): sh("input keyevent BACK"); time.sleep(1.5)
def home():
    sh("am force-stop com.rex.vpn"); sh("am start -n com.rex.vpn/.MainActivity"); time.sleep(6)
    if 'Later' in texts()[1]: tapt('Later')
subprocess.run("adb install -r -g /tmp/new.apk",shell=True); setup(); sh("cmd statusbar expand-notifications; cmd statusbar collapse")
sh("am start -n com.rex.vpn/.MainActivity"); time.sleep(6)
rx(do='add',id=k,b64=link); time.sleep(3); say(ask('sample',id=k)); say(ask('draw')); subprocess.run("adb pull /sdcard/Android/data/com.rex.vpn/files/draw.png /tmp/out/dr.png; convert /tmp/out/dr.png -quality 88 /tmp/out/draw.jpg",shell=True)
b=base64.b64encode(open("/tmp/out/draw.jpg","rb").read()).decode()
for i in range(0,len(b),3000): print(f"PIC draw {b[i:i+3000]}",flush=True)
for th,v in (("light","1"),("dark","0")):
    rx(do='flag',k='light',v=v); sh("cmd uimode night "+("no" if v=="1" else "yes")); home(); full(th+"-off")
    tapt('Menu'); full(th+"-drawer"); back(); tapt('More'); full(th+"-more"); back()
    tapt('Add config'); full(th+"-add"); tapt('Add manual config'); full(th+"-new"); 
    if th=="light":
        tapt('VLESS'); full("light-proto"); tapt('SSH (WS/TLS/PROXY)',False); full("light-ssh")
    back(); back()
    sh("su 0 am start -n com.rex.vpn/.SettingsActivity"); time.sleep(3); full(th+"-set1")
    for q in (2,3) if th=="dark" else (2,3,4,5): sh("input swipe 540 2000 540 500 500"); time.sleep(1.5); full(th+f"-set{q}")
    back(); home(); tapt('Menu'); tapt('Subscriptions'); full(th+"-subs"); back()
    rx(do='go',id=k); time.sleep(14); full(th+"-on"); net(6); time.sleep(3)
    sh("cmd statusbar expand-notifications"); time.sleep(3); full(th+"-notif"); sh("cmd statusbar collapse"); time.sleep(1)
    sh("input keyevent HOME"); sh("su 0 am start -n com.rex.vpn/.SwitchActivity"); time.sleep(3); full(th+"-switch"); back()
    if th=="light":
        sh("cmd connectivity airplane-mode enable"); time.sleep(8); sh("cmd statusbar expand-notifications"); time.sleep(3); full("light-lost"); sh("cmd statusbar collapse"); sh("cmd connectivity airplane-mode disable"); time.sleep(8)
        sh("cmd statusbar add-tile com.rex.vpn/.QuickTile"); sh("cmd statusbar expand-settings"); time.sleep(3); full("light-tile"); sh("cmd statusbar collapse"); time.sleep(1)
        sh("su 0 am start -n com.rex.vpn/.UsageActivity"); time.sleep(3); full("light-usage"); back()
    rx(do='stop'); time.sleep(4)
sh("font=1; settings put system font_scale 1.3"); home(); full("dark-bigfont"); sh("settings put system font_scale 1.0")
sh("wm size 720x1280; wm density 320"); time.sleep(3); home(); rx(do='go',id=k); time.sleep(12); full("dark-small"); sh("wm size reset; wm density reset")
sh("input keyevent HOME"); time.sleep(2); full("launcher")
check("no crash", not any('FATAL' in l for l in LAST)); say("===== FAILED: "+(', '.join(bad) or 'none'))
