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
    if not any(x in tag for x in ("-on","closed","data-125","switch")): return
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
sh("appops set com.rex.vpn ACTIVATE_VPN allow"); sh("settings put global stay_on_while_plugged_in 0"); sh("locksettings set-disabled true")
say("android "+sh("getprop ro.build.version.release")); say("no vpn, raw: "+sh(Q%(8,8),20)); ok0=net(8); say("no vpn, net: "+str(ok0))
if not ok0: say(sh("ping -c1 -W3 8.8.8.8; nc --help 2>&1 | head -20; dumpsys connectivity | grep -E 'NetworkAgentInfo' | head -5")); sys.exit(1)
sh("dumpsys deviceidle whitelist +com.android.shell")
sh("am start -n com.rex.vpn/.MainActivity"); time.sleep(6)
for k in ('v2','ssh','ovpn'):
    b=base64.b64encode(open(f'/tmp/srv/{k}.link').read().strip().encode()).decode(); rx(do='add',id=k,b64=b)
time.sleep(2)
only=os.environ.get('ONLY','v2,ssh,ovpn').split(',')
for k in only:
    say(f"===== {k} ====="); rx(do='watch'); rx(do='go',id=k); time.sleep(6)
    for _ in range(40):
        if vpn(): break
        time.sleep(1)
    if not check(k+" connect",vpn() and upto(40,label='first page')): continue
    say("notif "+notif()); x,t=shade(k+"-on"); closed(k+"-closed",x); close()
    if k!="v2":
        # five downloads that nobody takes (paused video): the rest must go on
        for _ in range(5): subprocess.Popen(["adb","shell","(printf 'GET /1GB.zip HTTP/1.0\\r\\nHost: speedtest.tele2.net\\r\\n\\r\\n'; sleep 40) | timeout 40 nc -4 -w 40 speedtest.tele2.net 80 | (sleep 40)"])
        time.sleep(6); o,n=run_during(20); check(f"{k} with paused downloads ({o}/{n})",o>=n-1); time.sleep(16)
    say("--- lock 15 s"); sh("input keyevent SLEEP"); time.sleep(10); o,n=run_during(12); check(f"{k} works while locked ({o}/{n})",o>=n-1)
    sh("input keyevent WAKEUP"); sh("wm dismiss-keyguard"); check(k+" after unlock",net(5))
    say("--- lock, battery restricted (Android's strictest)"); sh("cmd appops set com.rex.vpn RUN_ANY_IN_BACKGROUND ignore; am set-standby-bucket com.rex.vpn restricted; cmd battery unplug")
    sh("input keyevent HOME"); sh("input keyevent SLEEP"); time.sleep(10); o,n=run_during(20); check(f"{k} locked+restricted ({o}/{n})",o>=n-1)
    say("--- doze"); sh("cmd deviceidle force-idle deep"); time.sleep(3); say("  "+sh("cmd deviceidle get deep"))
    o,n=run_during(25); check(f"{k} doze ({o}/{n})",o>=n-1)
    sh("cmd deviceidle unforce; cmd battery reset"); sh("input keyevent WAKEUP"); sh("wm dismiss-keyguard"); check(k+" after doze",upto(8,label='after doze'))
    for name,off,on in (("data","svc wifi disable; svc data disable","svc data enable"),("airplane","cmd connectivity airplane-mode enable","cmd connectivity airplane-mode disable")):
        for sec in ((125,) if name=="data" else (6,30)):
            n0=len(LAST); say(f"--- {name} off {sec} s"); sh(off); time.sleep(5); t=card()
            check(f"{k} {name} {sec}s: notification says no internet","No internet" in t); check(f"{k} {name} {sec}s: log says connection lost",said("Connection lost: no internet",n0))
            if sec>100: shade(f"{k}-{name}-{sec}"); close()
            check(f"{k} {name}: VPN stays on",vpn())
            time.sleep(max(0,sec-10)); check(f"{k} {name} {sec}s: still on at the end",vpn())
            sh(on); s=time.time(); wait_ip(True); say(f"   network back after {time.time()-s:.0f}s"); check(f"{k} {name} {sec}s: goes on",upto(25,label='page'))
    say("--- data -> wifi"); sh("svc wifi enable"); time.sleep(12); check(k+" data to wifi",upto(20,label='page'))
    say("--- wifi -> data"); sh("svc wifi disable"); time.sleep(3); check(k+" wifi to data",upto(20,label='page'))
    say("--- app swiped away"); sh("am start -n com.rex.vpn/.MainActivity"); time.sleep(2); sh("input keyevent APP_SWITCH"); time.sleep(2); sh("input swipe 540 1200 540 100 150"); time.sleep(4); sh("input keyevent HOME"); check(k+" after swipe from recents",vpn() and net(5))
    say("--- the phone freezes the app while locked (what strict phones do), 20 s"); n0=len(LAST); pid=sh("pidof com.rex.vpn").split()[0]
    sh("input keyevent SLEEP"); time.sleep(3); sh(f"su 0 kill -STOP {pid}"); time.sleep(20); sh(f"su 0 kill -CONT {pid}"); sh("input keyevent WAKEUP"); sh("wm dismiss-keyguard")
    check(k+" after freeze",upto(12,label='page')); time.sleep(3); say("   freeze noticed: "+str(said("The phone stopped ReX VPN",n0)))
    check(k+" button Reconnect","tap Reconnect true" in card("Reconnect")); time.sleep(6); check(k+" after Reconnect",vpn() and upto(25,label='page'))
    sh("cmd statusbar expand-notifications"); time.sleep(2); sh("input tap 382 930"); time.sleep(3); top=sh("dumpsys activity activities | grep -m1 ResumedActivity"); check(k+" button Switch opens the list","SwitchActivity" in top); full("switchfull"); sh("input keyevent BACK"); close(); time.sleep(1); check(k+" still on after Switch window",vpn() and net(5))
    check(k+" button Stop","tap Stop true" in card("Stop")); time.sleep(4); check(k+" notification gone","notif NONE" in card()); check(k+" VPN off",not vpn()); check(k+" net without VPN",net(5))
say("--- first connect from the app: Android asks for the battery permission"); sh("cmd deviceidle whitelist -com.rex.vpn"); n0=len(LAST); rx(do='token'); time.sleep(1.5)
tok=[x.split('token ')[1] for x in LAST[n0:] if 'TEST token' in x]
if tok:
    sh(f"am start -n com.rex.vpn/.MainActivity -a com.rex.vpn.CONNECT --es rx_token {tok[0]}"); time.sleep(5); top=sh("dumpsys activity activities | grep -m1 ResumedActivity"); say("   top "+top[:150]); full("battery")
    check("battery window","IgnoreBattery" in top); sh("input keyevent BACK"); time.sleep(2); check("VPN on from the app",vpn() and upto(20,label='page')); full("main")
say("===== FAILED: "+(', '.join(bad) or 'none'))
subprocess.run("adb logcat -d -v time > /tmp/out/logcat.txt; adb shell dumpsys connectivity > /tmp/out/conn.txt",shell=True)
