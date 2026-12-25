# Test servers for tools/phone/check.py on the build machine: V2Ray, SSH (plain, WebSocket, WebSocket + TLS) and OpenVPN. Test logins only.
set -ex
mkdir -p /tmp/srv /tmp/out; cd /tmp/srv
apt-get install -y -q openvpn openssh-server > /dev/null
curl -fsSL -o x.zip https://github.com/XTLS/Xray-core/releases/download/v26.11.9/Xray-linux-64.zip; unzip -q -o x.zip
U=11111111-2222-3333-4444-555555555555
cat > x.json <<J
{"log":{"loglevel":"warning"},"inbounds":[{"listen":"0.0.0.0","port":20001,"protocol":"vless","settings":{"clients":[{"id":"$U"}],"decryption":"none"},"streamSettings":{"network":"ws","wsSettings":{"path":"/v"}}}],"outbounds":[{"protocol":"freedom"}]}
J
nohup ./xray run -c x.json > /tmp/out/xray.log 2>&1 &
echo "vless://$U@10.0.2.2:20001?encryption=none&security=none&type=ws&path=%2Fv#V2" > v2.link
useradd -m -s /bin/bash rexu || true; echo 'rexu:rexpass1' | chpasswd
mkdir -p /run/sshd; ssh-keygen -A
printf 'Port 20022\nPasswordAuthentication yes\nUsePAM yes\nAllowTcpForwarding yes\nPidFile /tmp/srv/sshd.pid\n' > sshd.conf
/usr/sbin/sshd -f /tmp/srv/sshd.conf -E /tmp/out/sshd.log
echo "rexssh://ssh/rexu:rexpass1@10.0.2.2:20022?insecure=1#SSH" > ssh.link
openssl req -x509 -newkey rsa:2048 -nodes -keyout web.key -out web.crt -days 30 -subj /CN=web 2>/dev/null
nohup python3 "$GITHUB_WORKSPACE/tools/phone/wsssh.py" > /tmp/out/wsssh.log 2>&1 &
echo "rexssh://wstls/rexu:rexpass1@10.0.2.2:20443?path=/&insecure=1#SSHWST" > sshwst.link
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
sleep 3; ss -lntp | grep -E '20001|20022|20194'; chmod -R a+rwX /tmp/srv /tmp/out
