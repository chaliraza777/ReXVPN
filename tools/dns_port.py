"""DNS tunnels use one fixed UDP port that the app chooses (REX_PORT): a new connection goes out over the same port as the one before.
With a new port (or hundreds of them) each time, the port table of a mobile network fills up, and then no DNS tunnel connects there
until the phone gets a new address (airplane mode). VayDNS takes several resolvers: each gets a port of its own, the next ones. Usage: dns_port.py vay|dnstt|slip <source dir>"""
import re, sys
kind, d = sys.argv[1:3]
# The app cannot see if the resolver still answers: on a slow line full of downloads the tunnel can bring nothing for half a minute and yet live.
# So the engine writes REX-HEARD when good answers come in, every 5 seconds at most.
HEARD = '''package PACKAGE

import (
	"fmt"
	"net"
	"sync/atomic"
	"time"
)

var rexLast atomic.Int64

// rexHeard tells the app about good DNS answers.
type rexHeard struct{ net.PacketConn }

func (c rexHeard) ReadFrom(p []byte) (int, net.Addr, error) {
	n, a, err := c.PacketConn.ReadFrom(p)
	if err == nil && n > 12 && p[2]&0x80 != 0 && p[3]&15 == 0 {
		now, last := time.Now().Unix(), rexLast.Load()
		if now-last >= 5 && rexLast.CompareAndSwap(last, now) {
			fmt.Println("REX-HEARD")
		}
	}
	return n, a, err
}
'''
GO = '''package main

import (
	"errors"
	"net"
	"os"
	"strconv"
)

// rexListen opens the port the app asks for; if it is taken, any other.
func rexListen() (net.PacketConn, error) {
	port, _ := strconv.Atoi(os.Getenv("REX_PORT"))
	c, err := net.ListenUDP("udp", &net.UDPAddr{Port: port})
	if err != nil && port != 0 {
		c, err = net.ListenUDP("udp", nil)
	}
	if err != nil {
		return nil, err
	}
	c.SetReadBuffer(4 << 20)
	return rexHeard{rexConn{c}}, nil
}

// rexConn: a query that could not be sent (no signal for a moment) is a lost packet, not the end of the tunnel.
type rexConn struct{ *net.UDPConn }

func (c rexConn) WriteTo(p []byte, a net.Addr) (int, error) {
	n, err := c.UDPConn.WriteTo(p, a)
	if err != nil && !errors.Is(err, net.ErrClosed) {
		return len(p), nil
	}
	return n, err
}
'''
# V2Ray + DNS: the app chooses the KCP conversation number (REX_CONV), so that a server sees one phone and not five. Several, with commas:
# every further session of this engine takes the next one, because a server mixes up two sessions with the same number.
CONV = '''package PACKAGE

import (
	"net"
	"os"
	"strconv"
	"strings"
	"sync/atomic"

	"github.com/xtaci/kcp-go/v5"
)

var rexSessions atomic.Uint32

func rexKCP(a net.Addr, c net.PacketConn) (*kcp.UDPSession, error) {
	l := strings.Split(os.Getenv("REX_CONV"), ",")
	if n, err := strconv.ParseUint(l[int(rexSessions.Add(1)-1)%len(l)], 10, 32); err == nil {
		return kcp.NewConn3(uint32(n), a, nil, 0, 0, c)
	}
	return kcp.NewConn2(a, nil, 0, 0, c)
}
'''
def change(path, pattern, new):
    s = open(path).read(); s, n = re.subn(pattern, lambda m: new, s); assert n == 1, (path, pattern, n); open(path, "w").write(s)
if kind == "vay":
    open(d + "/client/rexheard.go", "w").write(HEARD.replace("PACKAGE", "client"))
    open(d + "/client/rexconv.go", "w").write(CONV.replace("PACKAGE", "client"))
    change(d + "/client/client.go", r'kcp\.NewConn2\(tr\.remoteAddr, nil, 0, 0, ', "rexKCP(tr.remoteAddr, ")
    change(d + "/client/dial.go", r'return func\(ctx context\.Context\) \(net\.PacketConn, error\) \{\n\t\treturn lc\.ListenPacket\(ctx, "udp", ""\)', """return func(ctx context.Context) (net.PacketConn, error) {
		if port, _ := strconv.Atoi(os.Getenv("REX_PORT")); port > 0 { // ReX VPN: the same port for every connection, one more for each further resolver
			for i := range 8 {
				if c, err := lc.ListenPacket(ctx, "udp", ":"+strconv.Itoa(port+i)); err == nil {
					return rexHeard{c}, nil
				}
			}
		}
		return lc.ListenPacket(ctx, "udp", "")""")
    f = d + "/client/dial.go"; s = open(f).read(); add = "".join('\t"%s"\n' % m for m in ("os", "strconv") if '\t"%s"\n' % m not in s)
    open(f, "w").write(s.replace("import (\n", "import (\n" + add, 1))
elif kind == "dnstt":
    open(d + "/dnstt-client/rexheard.go", "w").write(HEARD.replace("PACKAGE", "main"))
    open(d + "/dnstt-client/rexport.go", "w").write(GO)
    open(d + "/dnstt-client/rexconv.go", "w").write(CONV.replace("PACKAGE", "main"))
    change(d + "/dnstt-client/main.go", r'kcp\.NewConn2\(remoteAddr, nil, 0, 0, ', "rexKCP(remoteAddr, ")
    open(d + "/dnstt-client/main.go", "a").write("\nvar _ = kcp.NewConn2 // the import is still needed\n")
    change(d + "/dnstt-client/main.go", r'net\.(ListenUDP\("udp", nil\)|ListenPacket\("udp", ":?0?"\))', "rexListen()")
else:
    change(d + "/crates/slipstream-client/src/runtime/setup.rs", r'pub\(crate\) async fn bind_udp_socket\(\) -> Result<TokioUdpSocket, ClientError> \{\n', '''pub(crate) async fn bind_udp_socket() -> Result<TokioUdpSocket, ClientError> {
    let port = std::env::var("REX_PORT").ok().and_then(|p| p.parse::<u16>().ok()).unwrap_or(0);
    if port != 0 {
        if let Ok(socket) = bind_udp_port(port).await {
            return Ok(socket);
        }
    }
    bind_udp_port(0).await
}

async fn bind_udp_port(port: u16) -> Result<TokioUdpSocket, ClientError> {
''')
    change(d + "/crates/slipstream-client/src/runtime/setup.rs", r'"::",\n\s*0,', '"::",\n        port,')
print("patched", kind)
