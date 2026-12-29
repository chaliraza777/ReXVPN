"""SSH behind everything people put in front of it, for the phone check: TLS, WebSocket (with frames, or plain SSH after
the answer), payloads, HTTP proxies, in every order. One server looks at what comes and goes along with it.
20443/20080/20444: TLS + WebSocket frames, WebSocket with plain SSH, TLS. 20450: anything. 20445: a strict HTTP proxy (only CONNECT). 20451: a web front.
20446: the strict proxy with a login. 20455/20456: V2Ray (plain / TLS) that opens only after a payload.
20447: the panel's own proxy, it only opens the way to 127.0.0.1:443. 20457: a panel that sends /tmp/srv/sub.txt as subscription."""
import base64, hashlib, re, socket, ssl, struct, threading, time
SSH, DROPBEAR = 20022, 20023
CTX = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER); CTX.load_cert_chain('/tmp/srv/web.crt', '/tmp/srv/web.key')
def rd(s, n):
    b = b''
    while len(b) < n:
        d = s.recv(n - len(b))
        if not d: raise EOFError
        b += d
    return b
def end(*x):
    for s in x:
        try: s.shutdown(2)
        except OSError: pass
def copy(a, b):
    try:
        while 1:
            d = a.recv(65536)
            if not d: break
            b.sendall(d)
    except (OSError, ValueError): pass
    end(a, b)
def dial(port):
    s = socket.create_connection(('127.0.0.1', port)); s.setsockopt(6, 1, 1); return s
def plain(c, first, port):
    s = dial(port); s.sendall(first); threading.Thread(target=copy, args=(s, c), daemon=True).start(); copy(c, s)
def frames(c, port):
    s = dial(port)
    def down():
        try:
            while 1:
                d = s.recv(30000)
                if not d: break
                c.sendall((struct.pack('!BB', 130, len(d)) if len(d) < 126 else struct.pack('!BBH', 130, 126, len(d))) + d)
        except (OSError, ValueError): pass
        end(c, s)
    threading.Thread(target=down, daemon=True).start()
    try:
        while 1:
            a, b = rd(c, 2); n = b & 127
            if n == 126: n = struct.unpack('!H', rd(c, 2))[0]
            elif n == 127: n = struct.unpack('!Q', rd(c, 8))[0]
            m = rd(c, 4) if b & 128 else b'\0\0\0\0'; d = rd(c, n)
            if n: d = (int.from_bytes(d, 'big') ^ int.from_bytes((m * (n // 4 + 1))[:n], 'big')).to_bytes(n, 'big')
            if a & 15 == 8: break
            if a & 15 in (0, 1, 2): s.sendall(d)
    finally: end(c, s)
def v2(c, port):
    """A V2Ray server behind a web front: only after a request for /v2 with an upgrade is the way open. Without a payload: nothing."""
    if c.recv(1, socket.MSG_PEEK) != b'G': print('v2 front: no payload', flush=True); return
    h = b''
    while b'\r\n\r\n' not in h: h += rd(c, 1)
    if b'/cdn-cgi/trace' in h.split(b'\r\n')[0]: c.sendall(b'HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n10\r\nfl=1\nh=a.com\nx=1\r\n0\r\n\r\n'); return v2(c, port)   # like Cloudflare itself
    if b'/v2 ' not in h.split(b'\r\n')[0] or b'upgrade: websocket' not in h.lower(): c.sendall(b'HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n'); return
    c.sendall(b'HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n\r\n'); plain(c, b'', port)
def anything(c, only=''):
    login = only == 'proxylogin'
    if login: only = 'proxy'
    port = 20194 if only == 'ovpn' else SSH
    if only == 'tls': c = CTX.wrap_socket(c, server_side=True)
    while 1:
        # the first byte says what comes: TLS, a request, or SSH (a client that says nothing waits for the SSH server)
        c.settimeout(4); tls = isinstance(c, ssl.SSLSocket)
        try: b = c.recv(1) if tls else c.recv(1, socket.MSG_PEEK)
        except (TimeoutError, ssl.SSLWantReadError): b = None
        c.settimeout(None)
        if b == b'': return
        if b == b'\x16' and only != 'proxy': c = CTX.wrap_socket(c, server_side=True); continue
        if only != 'proxy' and (b is None or not re.match(rb'[A-RT-Z]', b)): return plain(c, b if tls and b else b'', port)
        h = b if tls and b else b''
        while b'\r\n\r\n' not in h: h += rd(c, 1)
        what, where = h.split(b' ')[:2]
        if what == b'CONNECT':
            if login and b'proxy-authorization: basic ' + base64.b64encode(b'pxu:px:p').lower() not in h.lower():
                c.sendall(b'HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic\r\nContent-Length: 0\r\n\r\n'); return
            c.sendall(b'HTTP/1.1 200 Connection established\r\n\r\n')
            if only == 'proxy': return plain(c, b'', int(where.rsplit(b':', 1)[1]))
            continue
        if only == 'proxy': c.sendall(b'HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n'); return
        if b'cdn-cgi/trace' in where: c.sendall(b'HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nTransfer-Encoding: chunked\r\n\r\n10\r\nfl=1\nh=a.com\nx=1\r\n0\r\n\r\n'); continue   # like Cloudflare itself
        if b'db' in where: port = DROPBEAR
        k = [l.split(b':', 1)[1].strip() for l in h.split(b'\r\n') if l.lower().startswith(b'sec-websocket-key')]
        a = base64.b64encode(hashlib.sha1((k[0] if k else b'') + b'258EAFA5-E914-47DA-95CA-C5AB0DC85B11').digest())
        if b'next' in where or b'ok' in where: c.sendall(b'HTTP/1.1 200 OK\r\n\r\n')
        else: c.sendall(b'HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ' + a + b'\r\n\r\n')
        if b'next' in where or b'tls' in where: continue
        if b'late' in where: return plain(c, c.recv(4096), port)   # like a server that looks at what the client says first
        if b'slow' in where: time.sleep(2)
        return frames(c, port) if b'ws' in where or only == 'frames' or (only == 'tlsframes') else plain(c, b'', port)
def front(c):
    """Like a web front that keeps the connection: answers every request, also the ones it refuses (with a page), and
    only the last one opens the way."""
    def line():
        b = b''
        while not b.endswith(b'\n'): b += rd(c, 1)
        return b.strip()
    while 1:
        first = line()
        if not first: continue
        head = []
        while 1:
            l = line()
            if not l: break
            head.append(l.lower())
        page = b'<html>\n<p>no</p>\n</html>'
        def no(s): c.sendall(b'HTTP/1.1 ' + s + b'\r\nContent-Length: %d\r\n\r\n' % len(page) + page)
        if first.count(b' ') != 2 or not first.endswith(b'HTTP/1.1'): no(b'400 Bad Request')
        elif b'host: bug.example.com' in head: no(b'403 Forbidden')
        elif b'upgrade: websocket' in head:
            c.sendall(b'HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n\r\n')
            return frames(c, SSH) if b'ws' in first else plain(c, b'', SSH)
        else: no(b'404 Not Found')
def panel(c):
    """OpenVPN in SSL / WebSocket like the panel: a request only counts with the path /ovpn, and without one the first bytes
    must be OpenVPN's."""
    if c.recv(1, socket.MSG_PEEK) == b'\x16': c = CTX.wrap_socket(c, server_side=True)
    d = c.recv(65536)
    if re.match(rb'[A-Z]{3,7} (?:\w{2,5}://[^/ \r]*)?/ovpn[/? ]', d):
        while b'\r\n\r\n' not in d: d += c.recv(65536)
        d = d.split(b'\r\n\r\n', 1)[1]; c.sendall(b'HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n')
    elif not (len(d) > 2 and d[0] == 0 and d[1] > 13 and d[2] >> 3 in (7, 10)): print('not OpenVPN', d[:60], flush=True); return
    plain(c, d, 20195)
def panelpx(c):
    h = b''
    while b'\r\n\r\n' not in h: h += rd(c, 1)
    if h.split(b' ')[:2] != [b'CONNECT', b'127.0.0.1:443']: c.sendall(b'HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n'); return
    c.sendall(b'HTTP/1.1 200 Connection established\r\n\r\n'); plain(c, b'', 20003)
def sub(c):
    c = CTX.wrap_socket(c, server_side=True); h = b''
    while b'\r\n\r\n' not in h: h += c.recv(4096)
    d = open('/tmp/srv/sub.txt', 'rb').read(); open('/tmp/srv/sub.count', 'a').write('x')
    c.sendall(b'HTTP/1.1 200 OK\r\nContent-Length: %d\r\nConnection: close\r\n\r\n' % len(d) + d)
def serve(p, only):
    l = socket.create_server(('0.0.0.0', p), backlog=50)
    def one(c):
        try: v2(c, int(only)) if only.isdigit() else front(c) if only == 'front' else panel(c) if only == 'panel' else panelpx(c) if only == 'panelpx' else sub(c) if only == 'sub' else anything(c, only)
        except Exception as e: print(p, 'end', repr(e)[:100], flush=True)
        end(c)
        try: c.close()
        except OSError: pass
    while 1:
        c, _ = l.accept(); c.setsockopt(6, 1, 1); threading.Thread(target=one, args=(c,), daemon=True).start()
for p, only in ((20443, 'tlsframes'), (20080, ''), (20444, 'tls'), (20445, 'proxy'), (20451, 'front'), (20452, ''), (20453, 'ovpn'), (20454, 'panel'), (20446, 'proxylogin'), (20455, '20010'), (20456, '20003'), (20447, 'panelpx'), (20457, 'sub')): threading.Thread(target=serve, args=(p, only), daemon=True).start()
if __name__ == '__main__': serve(20450, '')
