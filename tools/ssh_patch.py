#!/usr/bin/env python3
"""Puts ReX VPN's flow control (engine/ssh/flow.go) into golang.org/x/crypto/ssh. Usage: ssh_patch.py CRYPTO_DIR FLOW_GO
Every place must be found exactly once, so a changed library never gives a half patched engine."""
import re, shutil, sys
d, flow = sys.argv[1:3]

def sub(name, old, new):
    p = f"{d}/ssh/{name}"; s = open(p).read()
    if s.count(old) != 1: sys.exit(f"ssh_patch: {name}: {old[:50]!r} found {s.count(old)} times")
    open(p, "w").write(s.replace(old, new))

# the library's fixed window goes out, flow.go has the new one
p = f"{d}/ssh/channel.go"; s = open(p).read()
m = re.findall(r"func \(c \*channel\) adjustWindow\(adj uint32\) error \{\n.*?\n\}\n", s, re.S)
if len(m) != 1: sys.exit("ssh_patch: adjustWindow not found")
open(p, "w").write(s.replace(m[0], ""))
sub("channel.go", "	ch.myWindow -= length\n	ch.windowMu.Unlock()\n", "	ch.myWindow -= length\n	ch.myConsumed += length\n	ch.windowMu.Unlock()\n	ch.mux.flow.data(ch, int(length))\n")
sub("channel.go", "		myWindow:         channelWindowSize,\n", "		myWindow:         firstWindow(m.chanList.used()),\n")
sub("channel.go", "	c.closeOnce.Do(func() {\n", "	c.closeOnce.Do(func() {\n		c.mux.flow.gone(c)\n")
p = f"{d}/ssh/mux.go"; s = open(p).read()
if s.count("type mux struct {\n") != 1 or s.count("	m := &mux{\n") != 1: sys.exit("ssh_patch: mux not found")
open(p, "w").write(s.replace("type mux struct {\n", "type mux struct {\n	flow *Flow\n", 1).replace("	m := &mux{\n", "	m := &mux{\n		flow: newFlow(),\n", 1))
shutil.copy(flow, f"{d}/ssh/rexflow.go")
print("patched", d)
