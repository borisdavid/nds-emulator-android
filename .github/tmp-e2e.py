import subprocess,time,re,sys
PKG="io.github.borisdavid.ndsemu"
A,B="emulator-5554","emulator-5556"
def adb(d,*a):
    r=subprocess.run(["adb","-s",d,*a],capture_output=True,text=True,timeout=90); return r.stdout+r.stderr
def log(d,n=60): return "\n".join(adb(d,"logcat","-d","-s","E2E:*","DirectLink:*","AndroidRuntime:E").splitlines()[-n:])
def wait(d,rx,t):
    end=time.time()+t
    while time.time()<end:
        if re.search(rx,log(d,400)): return True
        time.sleep(1)
    return False
for d in (A,B):
    print(d,adb(d,"install","-r","app.apk"))
    for p in ("NEARBY_WIFI_DEVICES","POST_NOTIFICATIONS","ACCESS_FINE_LOCATION"): print(adb(d,"shell","pm","grant",PKG,"android.permission."+p).strip()[-150:])
    print(adb(d,"shell","getprop","ro.build.version.sdk"),adb(d,"shell","pm","list","features").count("wifi.direct"),adb(d,"shell","ip","-4","addr"))
def start(d,host,code): print(adb(d,"shell","am","start","-S","-n",PKG+"/.TmpDirectActivity","--ez","host",str(host).lower(),"--es","code",code))
print("=== session directe"); 
for d in (A,B): adb(d,"logcat","-c")
start(A,True,"0427"); hostok=wait(A,"players=1",60); print("HOST OK",hostok)
start(B,False,"0427"); print("JOIN OK",wait(B,"players=2",70),"HOST SEES",wait(A,"players=2",10)); time.sleep(12)
for d in (A,B): print(d,log(d)); print(adb(d,"shell","ip","-4","addr")[-600:])
adb(B,"shell","am","force-stop",PKG); print("LEFT SEEN",wait(A,r"players=2(.|\n)*players=1",15))
print("=== mauvais code"); adb(B,"logcat","-c"); start(B,False,"9999"); print("BAD CODE OK",wait(B,"closed: Tél",80)); print(log(B))
for d in (A,B): adb(d,"shell","am","force-stop",PKG)
print("=== interface")
def dump(d):
    adb(d,"shell","uiautomator","dump","/sdcard/u.xml"); return adb(d,"shell","cat","/sdcard/u.xml")
def texts(d): return [t[:160] for t in re.findall(r' text="([^"]+)"',dump(d))]
def tap(d,rx,t=25):
    end=time.time()+t
    while time.time()<end:
        for m in re.finditer(r'<node[^>]* text="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',dump(d)):
            if re.search(rx,m[1]):
                x=(int(m[2])+int(m[4]))//2;y=(int(m[3])+int(m[5]))//2; adb(d,"shell","input","tap",str(x),str(y)); print("tap",m[1]); time.sleep(1.5); return True
        time.sleep(1)
    print("NOT FOUND",rx,texts(d)); return False
for d in (A,B):
    for p in ("NEARBY_WIFI_DEVICES","ACCESS_FINE_LOCATION","ACCESS_COARSE_LOCATION"): adb(d,"shell","pm","revoke",PKG,"android.permission."+p)
    adb(d,"root"); time.sleep(3); adb(d,"shell","settings","put","secure","immersive_mode_confirmations","confirmed"); adb(d,"shell","settings","put","global","hide_error_dialogs","1"); adb(d,"logcat","-c")
    adb(d,"push","mini.nds","/data/local/tmp/mini.nds"); adb(d,"shell","chmod","644","/data/local/tmp/mini.nds")
    print(adb(d,"shell","am","start","-n",PKG+"/.ui.EmulatorActivity","--eu","rom_uri","file:///data/local/tmp/mini.nds","--es","rom_name","mini.nds")); time.sleep(6)
    adb(d,"shell","input","keyevent","4"); time.sleep(2); print(texts(d)); tap(d,"Jeu sans box")
tap(A,"(?i)Héberger"); print(texts(A)); tap(A,"^(Allow|While using the app)$"); time.sleep(12); t=texts(A); print(t)
m=re.search(r"code (\d{4})"," ".join(t))
tap(B,"(?i)Rejoindre"); tap(B,"^(Allow|While using the app)$"); print(texts(B))
if m:
    adb(B,"shell","input","text",m[1]); time.sleep(1); print(texts(B)); tap(B,"(?i)^Rejoindre$"); time.sleep(25); print("UI JOINED",texts(B)); print("UI HOST",texts(A))
for d in (A,B): print(d,log(d))
