# Test servers for tools/phone/check.py on the build machine: every protocol the app has, but Slipstream. Test logins only.
set -ex
mkdir -p /tmp/srv /tmp/out; cd /tmp/srv
apt-get install -y -q openvpn openssh-server dropbear-bin > /dev/null
curl -fsSL -o x.zip https://github.com/XTLS/Xray-core/releases/download/v26.11.9/Xray-linux-64.zip; unzip -q -o x.zip
U=11111111-2222-3333-4444-555555555555
openssl req -x509 -newkey rsa:2048 -nodes -keyout web.key -out web.crt -days 30 -subj /CN=web -addext subjectAltName=DNS:web 2>/dev/null
key() { openssl genpkey -algorithm X25519 -out $1.pem 2>/dev/null; openssl pkey -in $1.pem -outform DER | tail -c 32 | base64 -w0 > $1.sec; openssl pkey -in $1.pem -pubout -outform DER | tail -c 32 | base64 -w0 > $1.pub; }
url() { tr '+/' '-_' < $1 | tr -d '='; }
key re; key wgs; key wgc
./xray vlessenc > enc.txt; DEC=$(grep -m1 decryption enc.txt | cut -d'"' -f4); ENC=$(grep -m1 '"encryption' enc.txt | cut -d'"' -f4); test -n "$DEC"; test -n "$ENC"
python3 - <<P > x.json
import json
u="$U"; tls={"network":"tcp","security":"tls","tlsSettings":{"certificates":[{"certificateFile":"/tmp/srv/web.crt","keyFile":"/tmp/srv/web.key"}]}}
def i(port,proto,settings,stream=None): return {"listen":"0.0.0.0","port":port,"protocol":proto,"settings":settings,**({"streamSettings":stream} if stream else {})}
print(json.dumps({"log":{"loglevel":"warning"},"outbounds":[{"protocol":"freedom"}],"inbounds":[
 i(20001,"vless",{"clients":[{"id":u}],"decryption":"none"},{"network":"ws","wsSettings":{"path":"/v"}}),
 i(20002,"vmess",{"clients":[{"id":u}]},{"network":"ws","wsSettings":{"path":"/m"}}),
 i(20003,"trojan",{"clients":[{"password":"trpass"}]},tls),
 i(20004,"shadowsocks",{"method":"aes-256-gcm","password":"sspass","network":"tcp,udp"}),
 i(20005,"socks",{"auth":"password","accounts":[{"user":"su","pass":"sp"}],"udp":True}),
 i(20006,"http",{"accounts":[{"user":"hu","pass":"hp"}]}),
 i(20007,"vless",{"clients":[{"id":u,"flow":"xtls-rprx-vision"}],"decryption":"none"},{"network":"tcp","security":"reality","realitySettings":{"dest":"www.cloudflare.com:443","serverNames":["www.cloudflare.com"],"privateKey":"$(url re.sec)","shortIds":["ab12"]}}),
 i(20009,"wireguard",{"secretKey":"$(cat wgs.sec)","peers":[{"publicKey":"$(cat wgc.pub)","allowedIPs":["0.0.0.0/0"]}],"mtu":1420}),
 i(20010,"vless",{"clients":[{"id":u}],"decryption":"none"}),
 i(20031,"vless",{"clients":[{"id":u}],"decryption":"none"},{"network":"xhttp","xhttpSettings":{"path":"/x"}}),
 i(20032,"vless",{"clients":[{"id":u}],"decryption":"none"},{**tls,"network":"xhttp","xhttpSettings":{"path":"/x"}}),
 i(20033,"vless",{"clients":[{"id":u}],"decryption":"none"},{**tls,"network":"grpc","grpcSettings":{"serviceName":"g"}}),
 i(20034,"vless",{"clients":[{"id":u}],"decryption":"none"},{"network":"httpupgrade","httpupgradeSettings":{"path":"/h"}}),
 i(20035,"vless",{"clients":[{"id":u,"flow":"xtls-rprx-vision"}],"decryption":"none"},tls),
 i(20036,"vless",{"clients":[{"id":u}],"decryption":"$DEC"}),
 i(20037,"vless",{"clients":[{"id":u}],"decryption":"none"},{"network":"xhttp","xhttpSettings":{"path":"/x"},"security":"reality","realitySettings":{"dest":"www.cloudflare.com:443","serverNames":["www.cloudflare.com"],"privateKey":"$(url re.sec)","shortIds":["ab12"]}}),
 i(20038,"trojan",{"clients":[{"password":"trpass"}]},{**tls,"network":"ws","wsSettings":{"path":"/t"}})]}))
P
nohup ./xray run -c x.json > /tmp/out/xray.log 2>&1 &
H=10.0.2.2
echo "vless://$U@$H:20001?encryption=none&security=none&type=ws&path=%2Fv#V2" > v2.link
echo "vmess://$(printf '{"v":"2","ps":"VMESS","add":"%s","port":"20002","id":"%s","aid":"0","scy":"auto","net":"ws","type":"none","host":"","path":"/m","tls":""}' $H $U | base64 -w0)" > vmess.link
echo "trojan://trpass@$H:20003?security=tls&type=tcp&sni=web&allowInsecure=1#TROJAN" > trojan.link
echo "ss://$(printf 'aes-256-gcm:sspass' | base64 -w0)@$H:20004#SS" > ss.link
echo "socks5://su:sp@$H:20005#SOCKS" > socks.link
echo "http://hu:hp@$H:20006#HTTP" > http.link
echo "vless://$U@$H:20007?encryption=none&security=reality&type=tcp&flow=xtls-rprx-vision&sni=www.cloudflare.com&fp=chrome&pbk=$(url re.pub)&sid=ab12#REALITY" > reality.link
V="vless://$U@$H"; T="encryption=none&security=tls&sni=web&allowInsecure=1&fp=chrome"
echo "$V:20031?encryption=none&security=none&type=xhttp&path=%2Fx#XH" > vxh.link
echo "$V:20032?$T&type=xhttp&path=%2Fx&mode=auto#XHTLS" > vxht.link
echo "$V:20033?$T&type=grpc&serviceName=g#GRPC" > vgrpc.link
echo "$V:20034?encryption=none&security=none&type=httpupgrade&path=%2Fh#HU" > vhu.link
echo "$V:20035?$T&type=tcp&flow=xtls-rprx-vision#VISION" > vvis.link
echo "$V:20036?encryption=$ENC&security=none&type=tcp#VENC" > venc.link
echo "$V:20037?encryption=none&security=reality&type=xhttp&path=%2Fx&sni=www.cloudflare.com&fp=chrome&pbk=$(url re.pub)&sid=ab12#XHREAL" > vxhr.link
echo "trojan://trpass@$H:20038?security=tls&type=ws&path=%2Ft&sni=web&allowInsecure=1#TROJWS" > trojws.link
# V2Ray through an HTTP proxy and / or after a payload. 127.0.0.1 = the server only exists behind the proxy, never from the phone itself
PX="proxy=$H:20445"; PL="proxy=$H:20446&pauth=pxu%3Apx%3Ap"; CP="payload=CONNECT%20%5Bhost_port%5D%20HTTP%2F1.1%5Bcrlf%5DHost%3A%20%5Bhost_port%5D%5Bcrlf%5D%5Bcrlf%5D"
GP="payload=GET%20%2Fv2%20HTTP%2F1.1%5Bcrlf%5DHost%3A%20%5Bhost%5D%5Bcrlf%5DUpgrade%3A%20websocket%5Bcrlf%5D%5Bcrlf%5D"; SP="payload=GET%20%2Fv2%20HTTP%2F1.1%5Bcrlf%5DHost%3A%20%5Bhost%5D%5Bcrlf%5D%5Bsplit%5DUpgrade%3A%20websocket%5Bcrlf%5D%5Bcrlf%5D"
W="vless://$U@127.0.0.1"; N="encryption=none&security=none"
{ echo "cv1 VLESS, payload|vless://$U@$H:20455?$N&type=tcp&$GP#cv1"
  echo "cv2 Trojan TLS, payload in two parts|trojan://trpass@$H:20456?security=tls&type=tcp&sni=web&allowInsecure=1&$SP#cv2"
  echo "cv3 VLESS WebSocket, HTTP proxy|$W:20001?$N&type=ws&path=%2Fv&$PX#cv3"
  echo "cv4 VLESS, HTTP proxy with login + payload|$W:20010?$N&type=tcp&$PL&$CP#cv4"
  echo "cv5 Trojan TLS, HTTP proxy with login|trojan://trpass@127.0.0.1:20003?security=tls&type=tcp&sni=web&allowInsecure=1&$PL#cv5"
  echo "cv6 VMess WebSocket, HTTP proxy + payload|vmess://$(printf '{"v":"2","ps":"cv6","add":"127.0.0.1","port":"20002","id":"%s","aid":"0","scy":"auto","net":"ws","type":"none","host":"","path":"/m","tls":"","proxy":"%s","payload":"CONNECT [host_port] HTTP/1.1[crlf]Host: [host_port][crlf][crlf]"}' $U $H:20445 | base64 -w0)"
  echo "cv7 VLESS Vision TLS, HTTP proxy|$W:20035?$T&type=tcp&flow=xtls-rprx-vision&$PX#cv7"
  echo "cv8 VLESS Reality, HTTP proxy|$W:20007?encryption=none&security=reality&type=tcp&flow=xtls-rprx-vision&sni=www.cloudflare.com&fp=chrome&pbk=$(url re.pub)&sid=ab12&$PX#cv8"
  echo "cv9 VLESS XHTTP TLS, HTTP proxy|$W:20032?$T&type=xhttp&path=%2Fx&mode=auto&$PX#cv9"
  echo "cva VLESS gRPC TLS, HTTP proxy + payload|$W:20033?$T&type=grpc&serviceName=g&$PX&$CP#cva"
  echo "cvb VLESS HTTPUpgrade, HTTP proxy|$W:20034?$N&type=httpupgrade&path=%2Fh&$PX#cvb"
  echo "cvc VLESS, payload behind the HTTP proxy|$W:20455?$N&type=tcp&$PX&$GP#cvc"
  echo "cvd SSH, HTTP proxy with login|rexssh://proxy/rexu:rexpass1@127.0.0.1:20022?proxy=$H:20446&pauth=pxu%3Apx%3Ap&insecure=1#cvd"
  echo "cvx wrong proxy login|$W:20010?$N&type=tcp&proxy=$H:20446&pauth=a%3Ab#cvx"; } > cover.txt
enc() { python3 -c 'import sys,urllib.parse;print(urllib.parse.quote(open(sys.argv[1]).read(),safe=""))' $1; }
echo "wireguard://$(enc wgc.sec)@$H:20009?publickey=$(enc wgs.pub)&address=10.9.0.2%2F32&mtu=1420#WG" > wg.link
# Hysteria2, and UDP Custom (Hysteria v1 with HTTP Custom's obfs)
curl -fsSL -o hy2 https://github.com/apernet/hysteria/releases/download/app%2Fv2.9.3/hysteria-linux-amd64; chmod +x hy2
printf 'listen: :20008\ntls:\n  cert: /tmp/srv/web.crt\n  key: /tmp/srv/web.key\nauth:\n  type: password\n  password: hypass\n' > hy2.yaml
nohup ./hy2 server -c hy2.yaml > /tmp/out/hy2.log 2>&1 &
echo "hysteria2://hypass@$H:20008/?insecure=1&sni=web#HY2" > hy2.link
printf '{"listen":":20011","protocol":"udp","cert":"/tmp/srv/web.crt","key":"/tmp/srv/web.key","obfs":"2023@ePro.Dev.Team","alpn":"h3","up_mbps":200,"down_mbps":200}' > hy1.json
nohup /tmp/engines/hy1-server -c hy1.json server > /tmp/out/hy1.log 2>&1 &
echo "udpcustom://$H:20011@uu:pp#UDPC" > udpc.link
sed 's/20011/20012/; s/^{/{"auth":{"mode":"passwords","config":["nope"]},/' hy1.json > hy1b.json   # says no to everybody
nohup /tmp/engines/hy1-server -c hy1b.json server > /tmp/out/hy1b.log 2>&1 &
echo "udpcustom://$H:20012@uu:pp#UDPCBAD" > udpbad.link
# DNS tunnels: the server is asked directly, without a public resolver
dns() { $1 -gen-key -privkey-file $2.key -pubkey-file $2.pub > /dev/null; }
dns /tmp/engines/dnstt-server d1; dns /tmp/engines/vaydns-server d2
nohup /tmp/engines/dnstt-server -udp :5300 -privkey-file d1.key t.test.lan 127.0.0.1:20022 > /tmp/out/dnstt.log 2>&1 &
nohup /tmp/engines/dnstt-server -udp :5302 -privkey-file d1.key v.test.lan 127.0.0.1:20010 > /tmp/out/dnstt2.log 2>&1 &
nohup /tmp/engines/vaydns-server -udp :5301 -privkey-file d2.key -domain y.test.lan -upstream 127.0.0.1:20022 > /tmp/out/vay.log 2>&1 &
echo "rexdns://dnstt/rexu:rexpass1@t.test.lan?ns=t.test.lan&res=$H%3A5300&pubkey=$(cat d1.pub)#SLOWDNS" > dnstt.link
nohup /tmp/engines/vaydns-server -udp :5303 -privkey-file d2.key -domain y.test.lan -upstream 127.0.0.1:20022 -idle-timeout 60s -keepalive 5s > /tmp/out/vay60.log 2>&1 &
echo "rexdns://vay/rexu:rexpass1@y.test.lan?ns=y.test.lan&res=$H%3A5301&pubkey=$(cat d2.pub)#VAYDNS" > vay.link
echo "rexdns://v2dns/$U@v.test.lan?ns=v.test.lan&res=$H%3A5302&pubkey=$(cat d1.pub)&fe=1#V2DNS" > v2dns.link
useradd -m -s /bin/bash rexu || true; echo 'rexu:rexpass1' | chpasswd
mkdir -p /run/sshd; ssh-keygen -A
printf 'Port 20022\nPasswordAuthentication yes\nUsePAM yes\nPerSourcePenalties no\nAllowTcpForwarding yes\nPidFile /tmp/srv/sshd.pid\n' > sshd.conf
/usr/sbin/sshd -f /tmp/srv/sshd.conf -E /tmp/out/sshd.log
dropbearkey -t ed25519 -f db1 > /dev/null; dropbearkey -t ecdsa -f db2 > /dev/null; dropbear -r db1 -r db2 -p 20023 -E 2> /tmp/out/dropbear.log
python3 "$GITHUB_WORKSPACE/tools/phone/combos.py" /tmp/srv
echo "rexssh://ssh/rexu:rexpass1@10.0.2.2:20022?insecure=1#SSH" > ssh.link
nohup python3 "$GITHUB_WORKSPACE/tools/phone/wsssh.py" > /tmp/out/wsssh.log 2>&1 &
sudo ip addr add 44.128.0.8/32 dev lo; (sleep 2; exec sudo python3 -u "$GITHUB_WORKSPACE/tools/phone/dnsd.py") > /tmp/out/dnsd.log 2>&1 &
sudo ip addr add 44.128.0.7/32 dev lo   # only reachable through a VPN server on this machine
nohup python3 "$GITHUB_WORKSPACE/tools/phone/udpgw.py" > /tmp/out/udpgw.log 2>&1 &
echo "rexssh://wstls/rexu:rexpass1@10.0.2.2:20443?path=/&insecure=1#SSHWST" > sshwst.link
echo "rexssh://tls/rexu:rexpass1@10.0.2.2:20444?insecure=1&sni=web#SSHTLS" > sshtls.link
echo "rexssh://proxy/rexu:rexpass1@10.0.2.2:20022?proxy=10.0.2.2:20445&insecure=1#SSHPROXY" > sshproxy.link
echo "rexssh://ws/rexu:rexpass1@10.0.2.2:20080?path=/&insecure=1#SSHWS" > sshws.link
# OpenVPN TCP
openssl req -x509 -newkey rsa:2048 -nodes -keyout ca.key -out ca.crt -days 30 -subj /CN=ca 2>/dev/null
for n in server client; do openssl req -newkey rsa:2048 -nodes -keyout $n.key -out $n.csr -subj /CN=$n 2>/dev/null
 printf "keyUsage=critical,digitalSignature,keyEncipherment\nextendedKeyUsage=${n}Auth\n" > e; openssl x509 -req -in $n.csr -CA ca.crt -CAkey ca.key -CAcreateserial -out $n.crt -days 30 -extfile e 2>/dev/null; done
cat > s.conf <<J
port 20194
proto tcp-server
dev tun9
ca ca.crt
cert server.crt
key server.key
dh none
topology subnet
server 10.77.0.0 255.255.255.0
push "redirect-gateway def1"
push "dhcp-option DNS 8.8.8.8"
keepalive 10 60
duplicate-cn
verb 3
J
sysctl -qw net.ipv4.ip_forward=1; iptables -P FORWARD ACCEPT; iptables -t nat -A POSTROUTING -s 10.77.0.0/24 -j MASQUERADE
nohup openvpn --config s.conf > /tmp/out/ovpn-server.log 2>&1 &
{ printf 'client\ndev tun\nproto tcp\nremote 10.0.2.2 20194\nnobind\npersist-key\npersist-tun\nremote-cert-tls server\n<ca>\n'; cat ca.crt; printf '</ca>\n<cert>\n'; cat client.crt; printf '</cert>\n<key>\n'; cat client.key; printf '</key>\n'; } > c.ovpn
echo "ovpn://$(base64 -w0 c.ovpn | tr '+/' '-_' | tr -d '=')#OVPN" > ovpn.link
for w in "ovtls tls?" "ovws ws?path=%2Fraw&" "ovwsf ws?path=%2Fws&" "ovwst wstls?path=%2Fraw&" "ovpay ws?payload=GET%20%2Fovpn%20HTTP%2F1.1%5Bcrlf%5DHost%3A%20%5Bhost%5D%5Bcrlf%5DUpgrade%3A%20websocket%5Bcrlf%5D%5Bcrlf%5D&" "ovpayx wsproxytls?payload=GET%20%2Fovpn%20HTTP%2F1.1%5Bcrlf%5DHost%3A%20%5Bhost%5D%5Bcrlf%5DUpgrade%3A%20websocket%5Bcrlf%5D%5Bcrlf%5D&proxy=10.0.2.2&pport=20445&" "ovpx proxy?proxy=10.0.2.2&pport=20445&" "ovpxt proxytls?proxy=10.0.2.2&pport=20445&" "ovpxw wsproxy?path=%2Fraw&proxy=10.0.2.2&pport=20445&" "ovpxwt wsproxytls?path=%2Fws&proxy=10.0.2.2&pport=20445&"; do
  { cat c.ovpn; echo "# cover: ${w#* }addr=$(case "$w" in *proxy=*) echo 127.0.0.1 ;; *) echo 10.0.2.2 ;; esac)&port=$([ "$w" = "${w#ovpx }" ] && echo 20453 || echo 20194)&insecure=1&sni=web"; } > w.ovpn
  echo "ovpn://$(base64 -w0 w.ovpn | tr '+/' '-_' | tr -d '=')#${w%% *}" > "${w%% *}.link"
done
# The same like a panel does it: a certificate or a username and password (then the file has no <cert> and <key>), tls-crypt,
# and SSL / WebSocket on 20454, where only the path /ovpn leads to OpenVPN
openvpn --genkey secret tc.key
printf '#!/bin/sh\n{ read -r u; read -r p; } < "$1"\n[ -z "$u" ] && exit 0\n[ "$u" = ovuser ] && [ "$p" = "ov pass&1" ]\n' > login.sh; chmod 755 login.sh
sed 's/20194/20195/; s/tun9/tun8/; s/10.77/10.78/; s/^verb 3/verb 3\ntls-crypt tc.key\nremote-cert-tls client\nverify-client-cert optional\nauth-user-pass-verify \/tmp\/srv\/login.sh via-file\nauth-user-pass-optional\nscript-security 2\ntls-version-min 1.2\ndata-ciphers AES-256-GCM:AES-128-GCM:CHACHA20-POLY1305:AES-256-CBC\ndata-ciphers-fallback AES-256-CBC/' s.conf > s2.conf
iptables -t nat -A POSTROUTING -s 10.78.0.0/24 -j MASQUERADE
nohup openvpn --config s2.conf > /tmp/out/ovpn-server2.log 2>&1 &
pfile() { # cover line or nothing, cert or pw, saved login or nothing
  echo '# ReXUI OpenVPN · TCP'; [ -z "$1" ] || echo "# cover: $1"
  printf 'client\ndev tun\nproto tcp\nremote 10.0.2.2 %s\nresolv-retry infinite\nnobind\npersist-key\npersist-tun\nremote-cert-tls server\ncipher AES-256-GCM\nconnect-retry 3 10\nverb 3\n<ca>\n' "$([ -z "$1" ] && echo 20195 || echo 20454)"; cat ca.crt; echo '</ca>'
  if [ "$2" = pw ]; then printf 'auth-user-pass\nsetenv CLIENT_CERT 0\n'; else echo '<cert>'; cat client.crt; printf '</cert>\n<key>\n'; cat client.key; echo '</key>'; fi
  echo '<tls-crypt>'; cat tc.key; echo '</tls-crypt>'; [ -z "$3" ] || printf '<auth-user-pass>\novuser\n%s\n</auth-user-pass>\n' "$3"
}
plink() { pfile "$2" "$3" "$4" > p.ovpn; echo "ovpn://$(base64 -w0 p.ovpn | tr '+/' '-_' | tr -d '=')#$1" > "$1.link"; }
A="addr=10.0.2.2&port=20454"; TLS="tls?$A&sni=bug.example.com&insecure=1"; WS="ws?$A&host=bug.example.com&path=/ovpn"; WST="wstls?$A&sni=bug.example.com&host=bug.example.com&path=/ovpn&insecure=1"
plink pc0 '' cert ''; plink pp0 '' pw 'ov pass&1'
plink pc1 "$TLS" cert ''; plink pc2 "$WS" cert ''; plink pc3 "$WST" cert ''
plink pp1 "$TLS" pw 'ov pass&1'; plink pp2 "$WS" pw 'ov pass&1'; plink pp3 "$WST" pw 'ov pass&1'
plink ppno "$WST" pw ''; plink ppbad "$WST" pw 'wrong'
sleep 3; ss -lntp | grep -E '20001|20022|20194'; ss -lntp | grep 20195; ss -lnup | grep -E '5300|5301|5302|20008|20009|20011'; chmod -R a+rwX /tmp/srv /tmp/out
