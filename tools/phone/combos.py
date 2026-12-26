"""Every way SSH can be packed, as links for the phone check: python3 combos.py DIR writes c01.link ... and combos.txt (id, name)."""
import sys, urllib.parse
H = "10.0.2.2"; P = f"{H}:20450"; X = f"{H}:20445"
get = lambda path: f"GET /{path} [protocol][crlf]Host: [host][crlf]Upgrade: websocket[crlf][crlf]"
# several requests in one payload, sent in two parts; the first ones are refused, the last one opens the way
def many(path): return ("GET / HTTP/1.1[crlf]Host: bug.example.com[crlf][crlf]\n[crlf][crlf][instant_split][crlf][crlf]\nX / HTTP/1.2[crlf]Host: bug.example.com[crlf][lf][crlf]"
    f"GET /{path} HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf]Connection: >Upgrade[crlf][crlf]")
C = [  # name, mode, server, options
 ("SSH + payload (200 OK)", "ssh", P, {"payload": get("ok")}),
 ("WS, frames", "ws", P, {"path": "/ws"}),
 ("WS, plain SSH after 101", "ws", P, {"path": "/raw"}),
 ("WS + payload", "ws", P, {"payload": get("raw")}),
 ("WS + payload, frames", "ws", P, {"payload": get("ws")}),
 ("WS + payload with 2 requests", "ws", P, {"payload": get("next") + get("raw")}),
 ("WS + split payload", "ws", P, {"payload": get("next") + "[split]" + get("raw"), "rpos": "pre_request"}),
 ("WS TLS, frames", "wstls", P, {"path": "/ws"}),
 ("WS TLS, plain SSH after 101", "wstls", P, {"path": "/raw"}),
 ("WS TLS + payload", "wstls", P, {"payload": get("raw")}),
 ("WS TLS + payload, frames", "wstls", P, {"payload": get("ws")}),
 ("SSL + payload (200 OK)", "tls", P, {"payload": get("ok")}),
 ("Proxy", "proxy", f"{H}:20022", {"proxy": X}),
 ("Proxy + own CONNECT payload", "proxy", f"{H}:20022", {"proxy": X, "payload": "CONNECT [host_port] [protocol][crlf][crlf]"}),
 ("Proxy SSL", "proxytls", P, {"proxy": X}),
 ("Proxy SSL + payload", "proxytls", P, {"proxy": X, "payload": get("ok")}),
 ("WS Proxy, frames", "wsproxy", P, {"proxy": X, "path": "/ws"}),
 ("WS Proxy, plain SSH after 101", "wsproxy", P, {"proxy": X, "path": "/raw"}),
 ("WS Proxy + payload (proxy wants CONNECT)", "wsproxy", P, {"proxy": X, "payload": get("raw")}),
 ("WS Proxy + payload (proxy takes the payload)", "wsproxy", P, {"proxy": P, "payload": get("raw")}),
 ("WS TLS Proxy, frames", "wsproxytls", P, {"proxy": X, "path": "/ws"}),
 ("WS TLS Proxy, plain SSH after 101", "wsproxytls", P, {"proxy": X, "path": "/raw"}),
 ("WS TLS Proxy + payload (proxy wants CONNECT)", "wsproxytls", P, {"proxy": X, "payload": get("raw")}),
 ("WS TLS Proxy + payload (proxy takes the payload)", "wsproxytls", P, {"proxy": P, "payload": get("tls")}),
 ("WS Proxy + payload with 3 requests, 2 parts", "wsproxy", f"{H}:443", {"proxy": f"{H}:20451", "payload": many("")}),
 ("WS Proxy + the same, pre_request and 200", "wsproxy", f"{H}:443", {"proxy": f"{H}:20451", "payload": many(""), "rpos": "pre_request", "resp": "200 Connection established"}),
 ("WS Proxy + the same, frames", "wsproxy", f"{H}:443", {"proxy": f"{H}:20451", "payload": many("ws")}),
 ("WS + the same, no proxy", "ws", f"{H}:20451", {"payload": many("")}),
 ("WS TLS Proxy + the same", "wsproxytls", P, {"proxy": f"{H}:20445", "payload": get("next") + "[delay_split]" + get("raw")}),
 ("WS + payload, the server waits for us", "ws", P, {"payload": get("late")}),
 ("WS TLS + payload, frames that come late", "wstls", P, {"payload": get("slowws")}),
 ("Dropbear server, SSH", "ssh", f"{H}:20023", {}),
 ("Dropbear server, WS TLS + payload", "wstls", f"{H}:20452", {"payload": get("rawdb")}),
]
BAD = [("ssh", f"{H}:20022", {}), ("wstls", P, {"path": "/ws"}), ("wsproxytls", P, {"proxy": X, "path": "/raw"})]
def link(mode, server, o, pw="rexpass1"):
    q = "&".join(k + "=" + (v if k == "proxy" else urllib.parse.quote(v, safe="")) for k, v in {**o, "insecure": "1", "sni": "web"}.items())
    return f"rexssh://{mode}/rexu:{pw}@{server}?{q}#C"
if __name__ == "__main__":
    d = sys.argv[1]; names = []
    for i, (name, mode, server, o) in enumerate(C, 1): open(f"{d}/c{i:02}.link", "w").write(link(mode, server, o)); names.append(f"c{i:02} {name}")
    for i, b in enumerate(BAD, 1): open(f"{d}/bad{i}.link", "w").write(link(*b, pw="wrong"))
    open(f"{d}/combos.txt", "w").write("\n".join(names))
