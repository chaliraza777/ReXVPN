// The UDP Custom engine of ReX VPN: only the client of Hysteria v1 with its SOCKS5 port. Hysteria's own program also has
// the server, certificates, statistics, TUN and an update check, which made it more than twice as big. It is put into
// Hysteria's "app" module and built there (build.yml). Same config file and same words in the log.
package main

import (
	"crypto/tls"
	"encoding/json"
	"fmt"
	"io"
	"math/rand"
	"net"
	"os"
	"time"

	"github.com/apernet/hysteria/app/socks5"
	"github.com/apernet/hysteria/core/acl"
	"github.com/apernet/hysteria/core/cs"
	"github.com/apernet/hysteria/core/pktconns"
	"github.com/apernet/hysteria/core/transport"
	"github.com/quic-go/quic-go"
)

type config struct {
	Server        string `json:"server"`
	Obfs          string `json:"obfs"`
	Auth          string `json:"auth_str"`
	ALPN          string `json:"alpn"`
	ServerName    string `json:"server_name"`
	Insecure      bool   `json:"insecure"`
	Up            uint64 `json:"up_mbps"`
	Down          uint64 `json:"down_mbps"`
	NoMTU         bool   `json:"disable_mtu_discovery"`
	Retry         int    `json:"retry"`
	RetryInterval int    `json:"retry_interval"`
	Socks         struct {
		Listen   string `json:"listen"`
		Timeout  int    `json:"timeout"`
		User     string `json:"user"`
		Password string `json:"password"`
	} `json:"socks5"`
}

func fatal(a ...any) {
	fmt.Println(a...)
	os.Exit(1)
}

func main() {
	if len(os.Args) != 4 || os.Args[1] != "-c" || os.Args[3] != "client" {
		fatal("usage: hy1 -c FILE client")
	}
	rand.Seed(time.Now().UnixNano())
	b, err := os.ReadFile(os.Args[2])
	if err != nil {
		fatal("Failed to read configuration:", err)
	}
	var c config
	if err = json.Unmarshal(b, &c); err != nil {
		fatal("Failed to parse client configuration:", err)
	}
	const idle = 40 * time.Second // a lift, a tunnel, Wi-Fi to mobile data: the same connection goes on (the server allows 60)
	q := &quic.Config{
		InitialStreamReceiveWindow:     16 << 20,
		MaxStreamReceiveWindow:         16 << 20,
		InitialConnectionReceiveWindow: 40 << 20,
		MaxConnectionReceiveWindow:     40 << 20,
		MaxIdleTimeout:                 idle,
		KeepAlivePeriod:                10 * time.Second,
		DisablePathMTUDiscovery:        c.NoMTU,
		EnableDatagrams:                true,
	}
	t := &tls.Config{NextProtos: []string{c.ALPN}, ServerName: c.ServerName, InsecureSkipVerify: c.Insecure, MinVersion: tls.VersionTLS13}
	const mbps = 125000
	var cl *cs.Client
	for try := 1; ; try++ {
		cl, err = cs.NewClient(c.Server, []byte(c.Auth), t, q, pktconns.NewClientUDPConnFunc(c.Obfs, 10*time.Second), c.Up*mbps, c.Down*mbps, false, false,
			func(err error) { fmt.Println("Connection to server lost, reconnecting... error:", err) })
		if err == nil {
			break
		}
		fmt.Println("Failed to initialize client:", err)
		if try > c.Retry {
			fatal("Out of retries, exiting...")
		}
		time.Sleep(time.Duration(c.RetryInterval) * time.Second)
	}
	defer cl.Close()
	fmt.Println("Connected")
	s, err := socks5.NewServer(cl, transport.DefaultClientTransport, c.Socks.Listen,
		func(u, p string) bool { return u == c.Socks.User && p == c.Socks.Password },
		time.Duration(c.Socks.Timeout)*time.Second, nil, false,
		func(net.Addr, string, acl.Action, string) {},
		func(_ net.Addr, _ string, err error) {
			if err != io.EOF {
				fmt.Println("SOCKS5 TCP error:", err)
			}
		},
		func(net.Addr) {},
		func(_ net.Addr, err error) {
			if err != io.EOF {
				fmt.Println("SOCKS5 UDP error:", err)
			}
		})
	if err != nil {
		fatal("Failed to initialize SOCKS5 server:", err)
	}
	fatal("Client shutdown:", s.ListenAndServe())
}
