"""badvpn-udpgw for the phone check: UDP (games, calls) inside an SSH connection. 127.0.0.1:7300.
Frame: length (2, little endian), flags (1), connection (2, little endian), IPv4 (4), port (2, big endian), data."""
import socket, struct, threading
def rd(c, n):
    b = b''
    while len(b) < n:
        d = c.recv(n - len(b))
        if not d: raise EOFError
        b += d
    return b
def client(c):
    lock = threading.Lock(); con = {}
    def back(s, cid, ip, port):
        try:
            while 1:
                d = s.recv(65000); f = struct.pack('<BH', 0, cid) + socket.inet_aton(ip) + struct.pack('>H', port) + d
                with lock: c.sendall(struct.pack('<H', len(f)) + f)
        except OSError: pass
    try:
        while 1:
            f = rd(c, struct.unpack('<H', rd(c, 2))[0]); flags, cid = struct.unpack('<BH', f[:3])
            if flags & 9: continue   # keepalive, IPv6
            ip, port = socket.inet_ntoa(f[3:7]), struct.unpack('>H', f[7:9])[0]
            if con.get(cid, (0,))[0] != (ip, port):
                s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.connect((ip, port)); con[cid] = ((ip, port), s)
                threading.Thread(target=back, args=(s, cid, ip, port), daemon=True).start()
            con[cid][1].send(f[9:])
    except (EOFError, OSError): pass
    for _, s in con.values(): s.close()
def echo(port=5555):
    """A "game server": answers every packet."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try: s.bind(('0.0.0.0', port))
    except OSError as e: print('port', port, e, flush=True); return
    while 1: d, a = s.recvfrom(65000); s.sendto(b'pong ' + d, a)
def echo_tcp(c):
    try:
        while 1:
            d = c.recv(4096)
            if not d: break
            c.sendall(d)
    except OSError: pass
def serve_tcp():
    l = socket.create_server(('0.0.0.0', 5556), backlog=50)
    while 1: c, _ = l.accept(); c.setsockopt(6, 1, 1); threading.Thread(target=echo_tcp, args=(c,), daemon=True).start()
threading.Thread(target=echo, daemon=True).start(); threading.Thread(target=echo, args=(443,), daemon=True).start(); threading.Thread(target=serve_tcp, daemon=True).start()
l = socket.create_server(('127.0.0.1', 7300), backlog=50)
while 1: c, _ = l.accept(); c.setsockopt(6, 1, 1); threading.Thread(target=client, args=(c,), daemon=True).start()
