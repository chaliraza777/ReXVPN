package main

import (
	"bufio"
	"bytes"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"testing"
	"time"

	"golang.org/x/crypto/ssh"
)

func TestMain(m *testing.M) {
	if os.Getenv("REX_ENGINE") == "1" { // this test program is also the engine
		main()
		return
	}
	os.Exit(m.Run())
}

// server is an SSH server like the panels have: password or keyboard-interactive, only direct-tcpip.
func server(t *testing.T, before string, kbd bool) net.Listener {
	k, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	s, _ := ssh.NewSignerFromKey(k)
	cfg := &ssh.ServerConfig{BannerCallback: func(ssh.ConnMetadata) string { return "Welcome\nto the server" }}
	check := func(u, p string) error {
		if u == "user" && p == "secret" {
			return nil
		}
		return errors.New("no")
	}
	if kbd {
		cfg.KeyboardInteractiveCallback = func(c ssh.ConnMetadata, q ssh.KeyboardInteractiveChallenge) (*ssh.Permissions, error) {
			a, err := q("Hello", "", []string{"Password: "}, []bool{false})
			if err != nil || len(a) != 1 {
				return nil, errors.New("no")
			}
			return nil, check(c.User(), a[0])
		}
	} else {
		cfg.PasswordCallback = func(c ssh.ConnMetadata, p []byte) (*ssh.Permissions, error) {
			return nil, check(c.User(), string(p))
		}
	}
	cfg.AddHostKey(s)
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Close() })
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			go func() {
				io.WriteString(c, before)
				_, chans, reqs, err := ssh.NewServerConn(c, cfg)
				if err != nil {
					c.Close()
					return
				}
				go ssh.DiscardRequests(reqs)
				for n := range chans {
					go forward(n)
				}
			}()
		}
	}()
	return l
}

func forward(n ssh.NewChannel) {
	var d struct {
		Host  string
		Port  uint32
		OHost string
		OPort uint32
	}
	ssh.Unmarshal(n.ExtraData(), &d)
	x, err := net.Dial("tcp", net.JoinHostPort(d.Host, strconv.Itoa(int(d.Port))))
	if err != nil {
		n.Reject(ssh.ConnectionFailed, "no")
		return
	}
	ch, rq, _ := n.Accept()
	go ssh.DiscardRequests(rq)
	go func() { io.Copy(x, ch); x.(*net.TCPConn).CloseWrite() }()
	io.Copy(ch, x)
	ch.CloseWrite()
	ch.Close()
	x.Close()
}

type eng struct {
	t     *testing.T
	cmd   *exec.Cmd
	ctl   *net.UnixConn
	port  string
	says  []string
	ended chan string
}

// start does what the app does. direct = give the TCP connection itself.
var gameTest bool // start() asks for game mode

func start(t *testing.T, l net.Listener, pass, key string, direct bool, udp int) (*eng, error) {
	e := &eng{t: t, ended: make(chan string, 1)}
	p := filepath.Join(t.TempDir(), "s.sock")
	e.cmd = exec.Command(os.Args[0], p)
	e.cmd.Env = append(os.Environ(), "REX_ENGINE=1")
	e.cmd.Stdout, e.cmd.Stderr = os.Stdout, os.Stderr
	if err := e.cmd.Start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { e.cmd.Process.Kill(); e.cmd.Wait() })
	dial := func() *net.UnixConn {
		for i := 0; i < 200; i++ {
			if c, err := net.Dial("unix", p); err == nil {
				return c.(*net.UnixConn)
			}
			time.Sleep(20 * time.Millisecond)
		}
		t.Fatal("the engine did not start")
		return nil
	}
	e.ctl = dial()
	way, err := net.Dial("tcp", l.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	line := []byte(fmt.Sprintf(`{"user":"user","pass":%q,"su":"rex","sp":"local","udp":%d,"maxwin":16777216,"limitms":8000,"say":true,"alive":30,"direct":%v,"game":%v}`+"\n", pass, udp, direct, gameTest))
	if direct {
		f, _ := way.(*net.TCPConn).File()
		e.ctl.WriteMsgUnix(line, syscall.UnixRights(int(f.Fd())), nil)
		f.Close()
		way.Close()
	} else {
		e.ctl.Write(line)
		d := dial()
		go io.Copy(d, way)
		go func() { io.Copy(way, d); way.Close() }()
	}
	in := bufio.NewScanner(e.ctl)
	in.Buffer(make([]byte, 1<<20), 1<<20)
	for in.Scan() {
		w, b, _ := strings.Cut(in.Text(), " ")
		x, _ := base64.StdEncoding.DecodeString(b)
		switch w {
		case "HOSTKEY":
			if _, err := ssh.ParsePublicKey(x); err != nil {
				t.Fatal(err)
			}
			io.WriteString(e.ctl, key+"\n")
		case "SAYS", "VERSION":
			e.says = append(e.says, string(x))
		case "ERR":
			return e, errors.New(string(x))
		case "READY":
			e.port = string(x)
			go func() {
				for in.Scan() {
					if strings.HasPrefix(in.Text(), "END") {
						e.ended <- in.Text()
					}
				}
			}()
			return e, nil
		}
	}
	return e, errors.New("the engine ended")
}

func (e *eng) socks(host string, port int) (net.Conn, byte) {
	c, err := net.Dial("tcp", "127.0.0.1:"+e.port)
	if err != nil {
		e.t.Error(err)
		return nil, 255
	}
	c.SetDeadline(time.Now().Add(60 * time.Second))
	c.Write([]byte{5, 1, 2, 1, 3, 'r', 'e', 'x', 5, 'l', 'o', 'c', 'a', 'l'})
	b := make([]byte, 300)
	io.ReadFull(c, b[:4])
	if !bytes.Equal(b[:4], []byte{5, 2, 1, 0}) {
		e.t.Errorf("login %v", b[:4])
	}
	m := append([]byte{5, 1, 0, 3, byte(len(host))}, host...)
	c.Write(binary.BigEndian.AppendUint16(m, uint16(port)))
	io.ReadFull(c, b[:10])
	return c, b[1]
}

func listen(t *testing.T, f func(*net.TCPConn)) int {
	l, _ := net.Listen("tcp", "127.0.0.1:0")
	t.Cleanup(func() { l.Close() })
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			go f(c.(*net.TCPConn))
		}
	}()
	return l.Addr().(*net.TCPAddr).Port
}

func TestLoginAndTalk(t *testing.T) {
	echo := listen(t, func(c *net.TCPConn) { io.Copy(c, c); c.Close() })
	for _, direct := range []bool{true, false} {
		for _, kbd := range []bool{false, true} {
			e, err := start(t, server(t, "Free server\r\n<b>hi</b>\r\n", kbd), "secret", "OK", direct, 0)
			if err != nil {
				t.Fatal(direct, kbd, err)
			}
			all := strings.Join(e.says, "|")
			if !strings.HasPrefix(all, "Free server|<b>hi</b>|SSH-2.0-Go") || !strings.Contains(all, "Welcome\nto the server") {
				t.Fatal(all)
			}
			c, code := e.socks("127.0.0.1", echo)
			if code != 0 {
				t.Fatal("reply", code)
			}
			io.WriteString(c, "ping")
			c.(*net.TCPConn).CloseWrite() // a request that ends: the answer must still come
			if b, _ := io.ReadAll(c); string(b) != "ping" {
				t.Fatalf("%q", b)
			}
			if _, code := e.socks("127.0.0.1", 1); code != 5 {
				t.Fatal("a closed port must say 5, not", code)
			}
		}
	}
}

func TestRefusals(t *testing.T) {
	s := server(t, "", false)
	if _, err := start(t, s, "wrong", "OK", true, 0); err == nil || err.Error() != "Auth fail" {
		t.Fatal(err)
	}
	if _, err := start(t, s, "secret", "NO", true, 0); err == nil || !strings.Contains(err.Error(), "host key refused") {
		t.Fatal(err)
	}
	e, err := start(t, s, "secret", "OK", true, 0)
	if err != nil {
		t.Fatal(err)
	}
	// other apps on the phone
	for _, hi := range [][]byte{{5, 1, 0}, {5, 1, 2, 1, 3, 'r', 'e', 'x', 1, 'x'}, []byte("GET / HTTP/1.1\r\n\r\n")} {
		c, _ := net.Dial("tcp", "127.0.0.1:"+e.port)
		c.Write(hi)
		c.SetDeadline(time.Now().Add(5 * time.Second))
		if b, _ := io.ReadAll(c); len(b) > 4 || (len(b) == 4 && b[3] == 0) {
			t.Fatal("a stranger got in", b)
		}
	}
}

// Much data on many connections, right to the last byte, while one app does not read at all.
func TestManyAndOneStuck(t *testing.T) {
	const size = 24 << 20
	block := make([]byte, 1<<20)
	rand.Read(block)
	src := listen(t, func(c *net.TCPConn) {
		for i := 0; i < size>>20; i++ {
			if _, err := c.Write(block); err != nil {
				return
			}
		}
		c.Close()
	})
	echo := listen(t, func(c *net.TCPConn) { io.Copy(c, c); c.Close() })
	e, err := start(t, server(t, "", false), "secret", "OK", false, 0)
	if err != nil {
		t.Fatal(err)
	}
	stuck, _ := e.socks("127.0.0.1", src)
	defer stuck.Close()
	h := sha256.New()
	for i := 0; i < size>>20; i++ {
		h.Write(block)
	}
	want := h.Sum(nil)
	var wg sync.WaitGroup
	for i := 0; i < 12; i++ {
		wg.Add(2)
		go func() {
			defer wg.Done()
			c, _ := e.socks("127.0.0.1", src)
			h := sha256.New()
			n, err := io.Copy(h, c)
			if n != size || !bytes.Equal(h.Sum(nil), want) {
				t.Errorf("download %d: %d bytes, %v", i, n, err)
			}
			c.Close()
		}()
		go func() { // up and down at once
			defer wg.Done()
			c, _ := e.socks("127.0.0.1", echo)
			go func() {
				for i := 0; i < 8; i++ {
					c.Write(block)
				}
				c.(*net.TCPConn).CloseWrite()
			}()
			if n, err := io.Copy(io.Discard, c); n != 8<<20 {
				t.Errorf("echo %d: %d bytes, %v", i, n, err)
			}
			c.Close()
		}()
	}
	wg.Wait()
	stuck.SetDeadline(time.Now().Add(60 * time.Second)) // it goes on where it was
	if n, _ := io.Copy(io.Discard, stuck); n != size {
		t.Fatal("stuck connection:", n)
	}
}

func TestUDPGoesToTheApp(t *testing.T) {
	app := listen(t, func(c *net.TCPConn) { // the app's own SOCKS port
		b := make([]byte, 64)
		io.ReadFull(c, b[:3])
		c.Write([]byte{5, 2})
		io.ReadFull(c, b[:11])
		c.Write([]byte{1, 0})
		io.ReadFull(c, b[:10])
		if b[1] == 3 {
			c.Write([]byte{5, 0, 0, 1, 127, 0, 0, 1, 0x30, 0x39})
		}
		io.Copy(io.Discard, c)
		c.Close()
	})
	e, err := start(t, server(t, "", false), "secret", "OK", true, app)
	if err != nil {
		t.Fatal(err)
	}
	c, _ := net.Dial("tcp", "127.0.0.1:"+e.port)
	c.SetDeadline(time.Now().Add(5 * time.Second))
	c.Write([]byte{5, 1, 2, 1, 3, 'r', 'e', 'x', 5, 'l', 'o', 'c', 'a', 'l', 5, 3, 0, 1, 0, 0, 0, 0, 0, 0})
	b := make([]byte, 14)
	if _, err := io.ReadFull(c, b); err != nil || !bytes.Equal(b[4:], []byte{5, 0, 0, 1, 127, 0, 0, 1, 0x30, 0x39}) {
		t.Fatal(b, err)
	}
}

func TestEnds(t *testing.T) {
	l := server(t, "", false)
	cut := make(chan net.Conn, 1)
	pl, _ := net.Listen("tcp", "127.0.0.1:0")
	go func() { // a line that can be cut
		c, _ := pl.Accept()
		way, _ := net.Dial("tcp", l.Addr().String())
		cut <- way
		go io.Copy(way, c)
		io.Copy(c, way)
		c.Close()
	}()
	e, err := start(t, pl, "secret", "OK", true, 0)
	if err != nil {
		t.Fatal(err)
	}
	(<-cut).Close()
	select {
	case <-e.ended:
	case <-time.After(5 * time.Second):
		t.Fatal("a cut line was not told")
	}
	e, err = start(t, l, "secret", "OK", true, 0)
	if err != nil {
		t.Fatal(err)
	}
	e.ctl.Close() // the app is gone
	done := make(chan error, 1)
	go func() { done <- e.cmd.Wait() }()
	select {
	case <-done:
	case <-time.After(5 * time.Second):
		t.Fatal("the engine stayed behind")
	}
}
