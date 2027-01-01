"""Patches the VayDNS client (client/udp.go): the engine opened a new UDP socket, so a new port, for every single DNS query. A download makes
hundreds of queries a second; after some minutes the port table of the mobile network or the router is full, and then no DNS tunnel of any
kind connects there. Now every worker keeps its socket: at most as many ports as workers. Usage: vay_udp.py <source dir>"""
import sys
p = sys.argv[1] + "/client/udp.go"
s = open(p).read()
def r(a, b):
    global s
    assert s.count(a) == 1, (a[:70], s.count(a))
    s = s.replace(a, b)
r("""	closed := c.Closed()

	for {
		var p []byte
""", """	closed := c.Closed()
	var conn net.PacketConn // kept between queries
	missed := 0
	defer func() {
		if conn != nil {
			conn.Close()
		}
	}()

	for {
		var p []byte
""")
r("		if err := c.sendRecv(p); err != nil {\n", """		if conn == nil {
			lc := net.ListenConfig{Control: c.dialerControl}
			if n, err := lc.ListenPacket(context.Background(), "udp", ""); err == nil {
				conn = n
			} else {
				log.Warnf("udp worker: ListenPacket: %v", err)
			}
		}
		err := net.ErrClosed
		if conn != nil {
			var sent bool
			sent, err = c.sendRecv(conn, p)
			if err == nil {
				missed = 0
			} else if missed++; !sent || missed >= 4 { // the network changed, or this port is dead
				conn.Close()
				conn = nil
				missed = 0
			}
		}
		if err != nil {
""")
a = s.index("func (c *UDPPacketConn) sendRecv("); b = s.index("	conn.SetReadDeadline(", a)
s = s[:a] + """func (c *UDPPacketConn) sendRecv(conn net.PacketConn, p []byte) (bool, error) {
	if _, err := conn.WriteTo(p, c.remoteAddr); err != nil {
		log.Warnf("udp worker: WriteTo: %v", err)
		return false, err
	}

""" + s[b:]
r("			return err\n		}\n\n		resp, err :=", "			return true, err\n		}\n\n		resp, err :=")
r("""		c.QueueIncoming(buf[:n], c.remoteAddr)
		return nil
""", """		c.QueueIncoming(buf[:n], c.remoteAddr)
		// a late answer to an earlier query is good data too, but go on waiting for the one to this query
		if len(p) >= 2 && buf[0] == p[0] && buf[1] == p[1] {
			return true, nil
		}
""")
r("outgoing DNS query is sent from a fresh socket with a random source port,", "worker sends its DNS queries from a socket of its own with a random source port,")
open(p, "w").write(s)
print("patched", p)
