set +e
sudo apt-get -qq update >/dev/null 2>&1; sudo apt-get -qq install -y openssh-server iproute2 linux-modules-extra-$(uname -r) >/dev/null 2>&1; sudo modprobe sch_netem || echo 'RESULT no netem'; sudo modprobe tcp_bbr sch_fq
curl -sSfLo jsch.jar https://repo1.maven.org/maven2/com/github/mwiede/jsch/0.2.20/jsch-0.2.20.jar
mkdir -p out; javac -cp jsch.jar -d out app/src/main/java/com/jcraft/jsch/FlowInput.java bench/Chain.java || exit 0
( cd bench/go && go mod init b >/dev/null 2>&1; go get golang.org/x/crypto/ssh@latest >/dev/null 2>&1; go mod tidy >/dev/null 2>&1; go build -o ../../bt . ) || { echo RESULT go build failed; exit 0; }
curl -fsSL -o x.zip https://github.com/XTLS/Xray-core/releases/download/v26.11.9/Xray-linux-64.zip; unzip -qo x.zip xray
sudo useradd -m -s /bin/bash rexbench; echo rexbench:rexbench | sudo chpasswd; sudo mkdir -p /run/sshd; sudo ssh-keygen -A
printf 'Port 2222\nPasswordAuthentication yes\nKbdInteractiveAuthentication no\nUsePAM no\nAllowTcpForwarding yes\nHostKey /etc/ssh/ssh_host_ed25519_key\nMaxSessions 100\n' | sudo tee /tmp/sshd.conf >/dev/null; ssh -V
# server (srv) -- router with the delay (rt) -- phone (ph)
for n in srv rt ph; do sudo ip netns add $n; sudo ip netns exec $n ip link set lo up; done
sudo ip link add s0 netns srv type veth peer name r0 netns rt; sudo ip link add p0 netns ph type veth peer name r1 netns rt
S="sudo ip netns exec srv"; R="sudo ip netns exec rt"; P="sudo ip netns exec ph"
$S ip addr add 10.1.0.1/24 dev s0; $S ip link set s0 up; $R ip addr add 10.1.0.2/24 dev r0; $R ip addr add 10.2.0.2/24 dev r1; $R ip link set r0 up; $R ip link set r1 up; $P ip addr add 10.2.0.1/24 dev p0; $P ip link set p0 up
$S ip route add default via 10.1.0.2; $P ip route add default via 10.2.0.2; $R sysctl -qw net.ipv4.ip_forward=1
$S tc qdisc replace dev s0 root fq; $S sysctl -qw net.ipv4.tcp_congestion_control=bbr net.ipv4.tcp_wmem="4096 65536 30000000" net.ipv4.tcp_notsent_lowat=${LOWAT:-4294967295}; $P sysctl -qw net.ipv4.tcp_rmem="2097152 6291456 16777216"
$R tc qdisc replace dev r1 root netem delay 50ms rate 300mbit limit 6000; $R tc qdisc replace dev r0 root netem delay 50ms rate 60mbit limit 3000
$S sysctl net.ipv4.tcp_congestion_control
$S /usr/sbin/sshd -f /tmp/sshd.conf; $S nohup ./bt servers >/dev/null 2>&1 &
sleep 1; J=$(which java); H=10.1.0.1
./engine/ssh/build.sh $PWD/rexssh amd64 | tail -1 || { echo RESULT engine build failed; exit 0; }
m() { timeout 70 $P ./bt measure "$@"; }
$P nohup ./bt go-ssh $H:2222 127.0.0.1:1081 >/dev/null 2>&1 &
$P nohup $J -cp out:jsch.jar Chain $H 2222 1082 8 > ch.log 2>&1 &
chmod 777 .; $P nohup ./bt rex $PWD/rexssh $H:2222 r1 direct 16777216 > r1.log 2>&1 &
$P nohup ./bt rex $PWD/rexssh $H:2222 r2 bridge 16777216 > r2.log 2>&1 &
sleep 4; echo "ports $(cat r1) $(cat r2)"
all() { m 127.0.0.1:1081 "$1 Go SSH like NetMod" $H $2; m 127.0.0.1:1082 "$1 our Java SSH (now)" $H $2; m 127.0.0.1:$(cat r1) "$1 NEW engine" $H $2; }
line() { $R tc qdisc replace dev r1 root netem delay $1 rate $2 limit $3; $R tc qdisc replace dev r0 root netem delay $1 rate $4 limit $5; }
echo "RESULT == 100 ms, 300/60 Mbps"; all "6 conns" 6; m 127.0.0.1:$(cat r2) "6 conns NEW engine, TLS/WS way" $H 6; all "1 conn " 1; all "20 conns" 20
line "50ms 8ms 25% distribution normal" 200mbit 6000 40mbit 3000; echo "RESULT == 100 ms, 200/40 Mbps, jumpy like 5G"; all "8 conns" 8; all "1 conn " 1
line "50ms loss 0.05%" 200mbit 6000 40mbit 3000; echo "RESULT == 100 ms, 200 Mbps, some loss"; all "8 conns" 8
echo "RESULT cpu seconds: $(ps -eo comm,time | grep -E ' ?(bt|java|rexssh)' | tr '\n' ' ')"; cat r1.log r2.log ch.log | tail -12 | sed 's/^/RESULT log /'
