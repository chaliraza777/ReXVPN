# SSH behind a web server: TLS or not, WebSocket frames or plain SSH after the answer
import socket,ssl,threading,struct,hashlib,base64,sys
def rd(s,n):
    b=b''
    while len(b)<n:
        d=s.recv(n-len(b))
        if not d: raise EOFError
        b+=d
    return b
def one(c,frames,ctx):
    try:
        if ctx: c=ctx.wrap_socket(c,server_side=True)
        h=b''
        while b'\r\n\r\n' not in h: h+=rd(c,1)
        k=[l.split(b':',1)[1].strip() for l in h.split(b'\r\n') if l.lower().startswith(b'sec-websocket-key')]
        a=base64.b64encode(hashlib.sha1((k[0] if k else b'')+b'258EAFA5-E914-47DA-95CA-C5AB0DC85B11').digest())
        c.sendall(b'HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: '+a+b'\r\n\r\n')
        s=socket.create_connection(('127.0.0.1',20022)); s.setsockopt(6,1,1); print('login frames=%s tls=%s'%(frames,bool(ctx)),flush=True)
        def down():
            try:
                while 1:
                    d=s.recv(30000)
                    if not d: break
                    if frames: c.sendall((struct.pack('!BB',130,len(d)) if len(d)<126 else struct.pack('!BBH',130,126,len(d)))+d)
                    else: c.sendall(d)
            except Exception: pass
            for x in (c,s):
                try: x.shutdown(2)
                except Exception: pass
        threading.Thread(target=down,daemon=True).start()
        while 1:
            if not frames:
                d=c.recv(65536)
                if not d: break
            else:
                a,b=rd(c,2); n=b&127
                if n==126: n=struct.unpack('!H',rd(c,2))[0]
                elif n==127: n=struct.unpack('!Q',rd(c,8))[0]
                m=rd(c,4) if b&128 else b'\0\0\0\0'; d=rd(c,n)
                if n: d=(int.from_bytes(d,'big')^int.from_bytes((m*(n//4+1))[:n],'big')).to_bytes(n,'big')
                if a&15==8: break
                if a&15 not in(0,1,2): continue
            s.sendall(d)
        s.shutdown(2)
    except Exception as e: print('end',repr(e)[:80],flush=True)
def serve(p,frames,ctx):
    l=socket.create_server(('0.0.0.0',p),backlog=50)
    while 1:
        c,_=l.accept(); c.setsockopt(6,1,1); threading.Thread(target=one,args=(c,frames,ctx),daemon=True).start()
def splice(c,ctx,proxy):
    """SSH straight inside TLS ("SSH SSL"), or behind an HTTP proxy that is asked with CONNECT."""
    try:
        if ctx: c=ctx.wrap_socket(c,server_side=True)
        if proxy:
            h=b''
            while b'\r\n\r\n' not in h: h+=rd(c,1)
            if not h.startswith(b'CONNECT '): return
            c.sendall(b'HTTP/1.1 200 Connection established\r\n\r\n')
        s=socket.create_connection(('127.0.0.1',20022)); s.setsockopt(6,1,1)
        def go(a,b):
            try:
                while 1:
                    d=a.recv(65536)
                    if not d: break
                    b.sendall(d)
            except Exception: pass
            for x in (a,b):
                try: x.shutdown(2)
                except Exception: pass
        threading.Thread(target=go,args=(s,c),daemon=True).start(); go(c,s)
    except Exception as e: print('end',repr(e)[:80],flush=True)
def serve2(p,ctx,proxy):
    l=socket.create_server(('0.0.0.0',p),backlog=50)
    while 1:
        c,_=l.accept(); c.setsockopt(6,1,1); threading.Thread(target=splice,args=(c,ctx,proxy),daemon=True).start()
x=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER); x.load_cert_chain('/tmp/srv/web.crt','/tmp/srv/web.key')
threading.Thread(target=serve2,args=(20444,x,False),daemon=True).start(); threading.Thread(target=serve2,args=(20445,None,True),daemon=True).start()
threading.Thread(target=serve,args=(20443,True,x),daemon=True).start(); serve(20080,False,None)
