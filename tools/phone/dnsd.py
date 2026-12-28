"""DNS servers for the phone check, only reachable from the VPN server's side. Every name under rexdns.test has the address
that tells which server was asked: .7 -> 44.128.7.7, .8 -> 44.128.8.8. Everything else is looked up for real."""
import socket, struct, threading, sys
def answer(q, ip, how):
    i, p = 12, []
    while q[i]: p.append(q[i + 1:i + 1 + q[i]].decode('latin1')); i += q[i] + 1
    name = '.'.join(p).lower(); typ = struct.unpack('!H', q[i + 1:i + 3])[0]; end = i + 5; a = None
    print(ip[-1], how, typ, name, flush=True)
    if typ == 1:
        if name.endswith('rexdns.test'): a = '44.128.7.7' if ip.endswith('7') else '44.128.8.8'
        else:
            try: a = socket.gethostbyname(name)
            except OSError: a = None
    r = b'\xc0\x0c' + struct.pack('!HHIH', 1, 1, 30, 4) + socket.inet_aton(a) if a else b''
    return q[:2] + b'\x81\x80' + struct.pack('!HHHH', 1, 1 if a else 0, 0, 0) + q[12:end] + r
def udp(ip):
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.bind((ip, 53))
    while 1:
        q, w = s.recvfrom(2000)
        threading.Thread(target=lambda q=q, w=w: s.sendto(answer(q, ip, 'udp'), w), daemon=True).start()
def tcp(ip):
    l = socket.create_server((ip, 53))
    def one(c):
        try:
            while 1:
                n = c.recv(2, socket.MSG_WAITALL)
                if len(n) < 2: break
                q = c.recv(struct.unpack('!H', n)[0], socket.MSG_WAITALL); r = answer(q, ip, 'tcp'); c.sendall(struct.pack('!H', len(r)) + r)
        except OSError: pass
        c.close()
    while 1: threading.Thread(target=one, args=(l.accept()[0],), daemon=True).start()
for ip in ('44.128.0.7', '44.128.0.8'): threading.Thread(target=udp, args=(ip,)).start(); threading.Thread(target=tcp, args=(ip,)).start()
