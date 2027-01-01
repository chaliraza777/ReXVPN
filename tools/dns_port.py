"""DNS tunnels use one fixed UDP port that the app chooses (REX_PORT): a new connection goes out over the same port as the one before.
With a new port (or hundreds of them) each time, the port table of a mobile network fills up, and then no DNS tunnel connects there
until the phone gets a new address (airplane mode). Usage: dns_port.py vay|dnstt|slip <source dir>"""
import re, sys
kind, d = sys.argv[1:3]
GO = '''package %s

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
	return rexConn{c}, nil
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
def change(path, pattern, new):
    s = open(path).read(); s, n = re.subn(pattern, lambda m: new, s); assert n == 1, (path, pattern, n); open(path, "w").write(s)
if kind == "vay":
    open(d + "/client/rexport.go", "w").write(GO % "client")
    change(d + "/client/client.go", r'lc := net\.ListenConfig\{Control: r\.DialerControl\}\n\s*conn, err := lc\.ListenPacket\(context\.Background\(\), "udp", ":0"\)', "conn, err := rexListen()")
elif kind == "dnstt":
    open(d + "/dnstt-client/rexport.go", "w").write(GO % "main")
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
