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


subprocess.run("which tcpdump || sudo apt-get install -y -q tcpdump > /dev/null",shell=True)
eth=subprocess.run("ip route get 8.8.8.8 | grep -o 'dev [^ ]*' | cut -d' ' -f2",shell=True,capture_output=True,text=True).stdout.strip()
subprocess.Popen(f"sudo tcpdump -i tun9 -n -l -tttt 'tcp port 80 or udp port 53' > /tmp/out/tun9.txt 2>/dev/null",shell=True)
subprocess.Popen(f"sudo tcpdump -i {eth} -n -l -tttt 'tcp port 80 or udp port 53' > /tmp/out/eth.txt 2>/dev/null",shell=True)
def nlines(f): return sum(1 for _ in open(f,errors='ignore'))
def tail(f,a): return ''.join(open(f,errors='ignore').readlines()[a:][:25])
def rounds(tag,n):
    ok=0
    for r in range(n):
        sh("am force-stop com.rex.vpn"); time.sleep(2)
        sh("am start -n com.rex.vpn/.MainActivity"); time.sleep(5); rx(do='go',id=k); time.sleep(8)
        t0=time.time(); a=net(6); say(f"{tag} round {r}: page {a} in {time.time()-t0:.1f}s")
        if not a:
            x,y=nlines('/tmp/out/tun9.txt'),nlines('/tmp/out/eth.txt'); t0=time.time()
            say("   nc by address: "+sh("(printf 'GET / HTTP/1.0\\r\\n\\r\\n' | timeout 6 nc -4 -w 6 1.1.1.1 80 | head -1) 2>&1",10)+f" {time.time()-t0:.1f}s"); t0=time.time()
            say("   by name: "+sh("(printf 'GET /generate_204 HTTP/1.0\\r\\nHost: connectivitycheck.gstatic.com\\r\\n\\r\\n' | timeout 6 nc -4 -w 6 connectivitycheck.gstatic.com 80) 2>&1 | head -2",10).replace('\n',' ')+f" {time.time()-t0:.1f}s")
            time.sleep(1); say("   tun9:\n"+tail('/tmp/out/tun9.txt',x)); say("   eth:\n"+tail('/tmp/out/eth.txt',y))
            say("   resolver: "+sh("dumpsys dnsresolver | grep -iE 'NetId|8.8.8.8|timeout|SERVFAIL' | tail -12",10).replace('\n',' ; ')[:900])
            time.sleep(15); say(f"   later: {net(8)}")
        ok+=a
    return ok
tot={}
for q in range(4):
    for tag,apk in (("OLD","/tmp/old.apk"),("NEW","/tmp/new.apk")):
        subprocess.run("adb uninstall com.rex.vpn > /dev/null; adb install -g "+apk,shell=True); setup()
        sh("am start -n com.rex.vpn/.MainActivity"); time.sleep(6); rx(do='add',id=k,b64=link); time.sleep(3)
        tot[tag]=tot.get(tag,0)+rounds(tag,3)
say(f"===== good of 12: {tot}")
