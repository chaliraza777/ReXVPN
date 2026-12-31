package main

// The DNS tunnel clients are built without cgo: on Android Go finds no DNS server (/etc/resolv.conf is not there), so a DoH or
// DoT resolver written as a name never connected. The app looks the name up and gives it in REX_HOSTS ("dns.google=8.8.8.8").
// Every lookup of the program is answered from there. Copied into the clients' main package by build.yml.

import (
	"context"
	"errors"
	"io"
	"net"
	"os"
	"strings"
)

func init() {
	hosts := map[string]net.IP{}
	for _, p := range strings.Split(os.Getenv("REX_HOSTS"), ",") {
		if n, a, ok := strings.Cut(p, "="); ok {
			if ip := net.ParseIP(a); ip != nil {
				hosts[strings.ToLower(strings.TrimSuffix(n, "."))] = ip
			}
		}
	}
	if len(hosts) == 0 {
		return
	}
	net.DefaultResolver = &net.Resolver{PreferGo: true, Dial: func(ctx context.Context, network, address string) (net.Conn, error) {
		a, b := net.Pipe()
		go rexAnswer(b, hosts)
		return a, nil
	}}
}

// rexAnswer speaks DNS over a stream: two bytes of length, then the message.
func rexAnswer(c net.Conn, hosts map[string]net.IP) {
	defer c.Close()
	for {
		var l [2]byte
		if _, err := io.ReadFull(c, l[:]); err != nil {
			return
		}
		q := make([]byte, int(l[0])<<8|int(l[1]))
		if _, err := io.ReadFull(c, q); err != nil {
			return
		}
		r, err := rexReply(q, hosts)
		if err != nil {
			return
		}
		if _, err := c.Write(append([]byte{byte(len(r) >> 8), byte(len(r))}, r...)); err != nil {
			return
		}
	}
}

func rexReply(q []byte, hosts map[string]net.IP) ([]byte, error) {
	if len(q) < 17 {
		return nil, errors.New("short")
	}
	name := []string{}
	i := 12
	for q[i] != 0 {
		n := int(q[i])
		if n > 63 || i+1+n >= len(q) {
			return nil, errors.New("name")
		}
		name = append(name, string(q[i+1:i+1+n]))
		i += n + 1
	}
	if i+5 > len(q) {
		return nil, errors.New("short")
	}
	kind := int(q[i+1])<<8 | int(q[i+2])
	end := i + 5
	ip, known := hosts[strings.ToLower(strings.Join(name, "."))]
	var data []byte
	if known && kind == 1 {
		data = ip.To4()
	} else if known && kind == 28 && ip.To4() == nil {
		data = ip.To16()
	}
	r := []byte{q[0], q[1], 0x81, 0x80, 0, 1, 0, 0, 0, 0, 0, 0}
	if !known {
		r[3] = 0x83 // no such name
	}
	r = append(r, q[12:end]...)
	if data != nil {
		r[7] = 1
		r = append(r, 0xc0, 12, byte(kind>>8), byte(kind), 0, 1, 0, 0, 0, 60, 0, byte(len(data)))
		r = append(r, data...)
	}
	return r, nil
}
