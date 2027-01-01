"""The DNS tunnel clients send over one fixed UDP port that the app chooses (REX_PORT): a new connection goes out over the same port as
the one before. With a new port (or hundreds of them) each time, the port table of a mobile network fills up, and then no DNS tunnel
connects there until the phone gets a new address (airplane mode). VayDNS and dnstt also take several resolvers at once: rexport.go.
Usage: dns_port.py vay|dnstt|slip <source dir>"""
import os, re, sys
kind, d = sys.argv[1:3]
GO = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "rexport.go")).read()
def change(path, pattern, new):
    s = open(path).read(); s, n = re.subn(pattern, lambda m: new, s); assert n == 1, (path, pattern, n); open(path, "w").write(s)
if kind == "vay":
    open(d + "/client/rexport.go", "w").write(GO)
    change(d + "/client/client.go", r'lc := net\.ListenConfig\{Control: r\.DialerControl\}\n\s*conn, err := lc\.ListenPacket\(context\.Background\(\), "udp", ":0"\)', "conn, err := rexListen()")
    f = d + "/client/client.go"; s = open(f).read(); old = "conn.SetWindowSize(t.effectiveKCPWindowSize(), t.effectiveKCPWindowSize())"
    assert s.count(old) == 2; open(f, "w").write(s.replace(old, "rexWatch(conn, t.effectiveKCPWindowSize())"))
elif kind == "vay4":
    change(d + "/client/dial.go", r'return func\(ctx context\.Context\) \(net\.PacketConn, error\) \{\n\t\treturn lc\.ListenPacket\(ctx, "udp", ""\)', """return func(ctx context.Context) (net.PacketConn, error) {
		if port, _ := strconv.Atoi(os.Getenv("REX_PORT")); port > 0 { // ReX VPN: the same port for every connection, one more for each further resolver
			for i := range 8 {
				if c, err := lc.ListenPacket(ctx, "udp", ":"+strconv.Itoa(port+i)); err == nil {
					return c, nil
				}
			}
		}
		return lc.ListenPacket(ctx, "udp", "")""")
    f = d + "/client/dial.go"; s = open(f).read(); add = "".join('\t"%s"\n' % m for m in ("os", "strconv") if '\t"%s"\n' % m not in s)
    open(f, "w").write(s.replace("import (\n", "import (\n" + add, 1))
elif kind == "dnstt":
    open(d + "/dnstt-client/rexport.go", "w").write(GO.replace("package client", "package main", 1))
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
