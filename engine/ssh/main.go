// The SSH engine of ReX VPN (GPL-3.0). One program per connection.
//
// The app makes the way to the server (TCP, proxy, TLS, WebSocket, payload) and gives it to this program, which
// speaks SSH on it and opens a SOCKS5 port on 127.0.0.1. It listens on a socket file in the app's private folder:
//
//	1st connection: control, one line each. App: the job as JSON, "OK" / "NO" to a host key. Engine: see tell().
//	2nd connection: the way to the server, when the job has no file descriptor of the TCP connection itself.
package main

import (
	"bufio"
	"bytes"
	"crypto/subtle"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"runtime/debug"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	"golang.org/x/crypto/ssh"
)

type job struct {
	User, Pass string
	Sock5U     string `json:"su"` // login of the SOCKS port: only this app may use it
	Sock5P     string `json:"sp"`
	UDP        int    // the app's own SOCKS port that serves UDP (udpgw), 0 = none
	MaxWin     int64
	LimitMs    int
	Say        bool // tell what the server says before "SSH-" (the app does not see this stream)
	Alive      int  // seconds between two "are you there"
	Game       bool // game mode: short queues before speed
	Direct     bool // the TCP connection itself comes with the job
}

var (
	ctl   net.Conn
	ctlMu sync.Mutex
	pool  = sync.Pool{New: func() any { b := make([]byte, 64<<10); return &b }}
)

func tell(what, text string) {
	ctlMu.Lock()
	defer ctlMu.Unlock()
	fmt.Fprintf(ctl, "%s %s\n", what, base64.StdEncoding.EncodeToString([]byte(text)))
}

func fail(text string) {
	tell("ERR", text)
	time.Sleep(50 * time.Millisecond)
	os.Exit(1)
}

func main() {
	if len(os.Args) != 2 {
		fmt.Println("usage: librexssh.so SOCKET")
		os.Exit(2)
	}
	debug.SetGCPercent(60)
	debug.SetMemoryLimit(160 << 20)
	l, err := net.ListenUnix("unix", &net.UnixAddr{Name: os.Args[1], Net: "unix"})
	if err != nil {
		fmt.Println("listen:", err)
		os.Exit(1)
	}
	os.Chmod(os.Args[1], 0o600)
	l.SetDeadline(time.Now().Add(15 * time.Second)) // whoever started this and does not come: no program stays behind
	c, err := l.AcceptUnix()
	if err != nil {
		os.Exit(1)
	}
	ctl = c
	j, fd, in, err := readJob(c)
	if err != nil {
		fail("bad job: " + err.Error())
	}
	var way net.Conn
	if j.Direct {
		if fd < 0 {
			fail("no connection given")
		}
		f := os.NewFile(uintptr(fd), "server")
		way, err = net.FileConn(f)
		f.Close()
		if err != nil {
			fail("connection: " + err.Error())
		}
		tune(way, j.Game)
	} else {
		l.SetDeadline(time.Now().Add(10 * time.Second))
		w, err := l.AcceptUnix()
		if err != nil {
			fail("no connection given")
		}
		w.SetWriteBuffer(unsent(j.Game) / 2) // short queues: what waits here makes every other answer wait
		w.SetReadBuffer(256 << 10)
		way = w
	}
	l.Close()
	os.Remove(os.Args[1])

	answers := make(chan string, 4)
	go func() { // the app is gone or stops: so do we
		for in.Scan() {
			select {
			case answers <- in.Text():
			default:
			}
		}
		os.Exit(0)
	}()
	run(j, way, answers)
}

// readJob reads the first line, and the file descriptor that may come with it.
func readJob(c *net.UnixConn) (*job, int, *bufio.Scanner, error) {
	c.SetReadDeadline(time.Now().Add(10 * time.Second))
	defer c.SetReadDeadline(time.Time{})
	fd := -1
	var all []byte
	buf, oob := make([]byte, 16<<10), make([]byte, 256)
	for !bytes.ContainsRune(all, '\n') {
		n, on, _, _, err := c.ReadMsgUnix(buf, oob)
		if on > 0 {
			if m, e := syscall.ParseSocketControlMessage(oob[:on]); e == nil {
				for _, x := range m {
					if f, e := syscall.ParseUnixRights(&x); e == nil && len(f) > 0 {
						fd = f[0]
						syscall.CloseOnExec(fd)
					}
				}
			}
		}
		if err != nil || n <= 0 {
			return nil, fd, nil, errors.New("no job")
		}
		if all = append(all, buf[:n]...); len(all) > 64<<10 {
			return nil, fd, nil, errors.New("too long")
		}
	}
	i := bytes.IndexByte(all, '\n')
	j := &job{}
	if err := json.Unmarshal(all[:i], j); err != nil {
		return nil, fd, nil, err
	}
	return j, fd, bufio.NewScanner(io.MultiReader(bytes.NewReader(all[i+1:]), c)), nil
}

// unsent is how much of an upload may wait in the phone.
func unsent(game bool) int {
	if game {
		return 32 << 10
	}
	return 256 << 10
}

// tune sets up the TCP connection to the server: small packets go at once, and at most 256 KB wait unsent in the
// phone. (Without that a photo upload fills megabytes, and every ping stands behind it.)
func tune(c net.Conn, game bool) {
	t, ok := c.(*net.TCPConn)
	if !ok {
		return
	}
	t.SetNoDelay(true)
	if r, err := t.SyscallConn(); err == nil {
		r.Control(func(fd uintptr) {
			syscall.SetsockoptInt(int(fd), syscall.IPPROTO_TCP, 25 /* TCP_NOTSENT_LOWAT */, unsent(game))
			// What was sent gets no answer for 20 s: the line is dead (signal gone, another network). The app connects
			// again at once; TCP itself would wait for minutes, and a video with it.
			syscall.SetsockoptInt(int(fd), syscall.IPPROTO_TCP, 18 /* TCP_USER_TIMEOUT */, 20000)
		})
	}
}

// hello gives the SSH library a stream that starts with "SSH-", and tells the app what came before it.
type hello struct {
	net.Conn
	r    *bufio.Reader
	say  bool
	head []byte
	done bool
}

func (h *hello) Read(b []byte) (int, error) {
	for total := 0; !h.done; {
		line, err := h.r.ReadString('\n')
		if err != nil {
			return 0, err
		}
		if strings.HasPrefix(line, "SSH-") {
			h.head, h.done = []byte(line), true
			if h.say {
				tell("VERSION", strings.TrimRight(line, "\r\n"))
			}
			break
		}
		if total += len(line); total > 64<<10 {
			return 0, errors.New("the server does not speak SSH")
		}
		if t := strings.TrimRight(line, "\r\n"); h.say && t != "" {
			tell("SAYS", t)
		}
	}
	if len(h.head) > 0 {
		n := copy(b, h.head)
		h.head = h.head[n:]
		return n, nil
	}
	return h.r.Read(b)
}

func run(j *job, way net.Conn, answers chan string) {
	ssh.SetFlowMax(j.MaxWin)
	ssh.SetGame(j.Game)
	limit := time.Duration(j.LimitMs) * time.Millisecond
	way.SetDeadline(time.Now().Add(limit))
	asked := 0
	cfg := &ssh.ClientConfig{
		User:          j.User,
		ClientVersion: "SSH-2.0-ReXVPN",
		Auth: []ssh.AuthMethod{ssh.Password(j.Pass), ssh.KeyboardInteractive(func(name, instruction string, q []string, _ []bool) ([]string, error) {
			if t := strings.TrimSpace(name + "\n" + instruction); t != "" {
				tell("SAYS", t)
			}
			if asked++; asked > 5 {
				return nil, errors.New("too many questions")
			}
			a := make([]string, len(q))
			for i := range a {
				a[i] = j.Pass
			}
			return a, nil
		})},
		BannerCallback: func(m string) error { tell("SAYS", m); return nil },
		HostKeyCallback: func(_ string, _ net.Addr, k ssh.PublicKey) error {
			tell("HOSTKEY", string(k.Marshal()))
			select {
			case a := <-answers:
				if a == "OK" {
					return nil
				}
			case <-time.After(10 * time.Second):
			}
			return errors.New("host key refused")
		},
		// The same order as the app's first engine: a server's pinned key stays the same key.
		HostKeyAlgorithms: []string{ssh.KeyAlgoECDSA256, ssh.KeyAlgoECDSA384, ssh.KeyAlgoECDSA521, ssh.KeyAlgoRSASHA512, ssh.KeyAlgoRSASHA256, ssh.KeyAlgoED25519, ssh.KeyAlgoRSA},
	}
	a, old := ssh.SupportedAlgorithms(), ssh.InsecureAlgorithms()
	cfg.Ciphers = a.Ciphers // AES-GCM first: the phone's processor does it in hardware
	cfg.MACs = append(a.MACs, old.MACs...)
	cfg.KeyExchanges = []string{ssh.KeyExchangeCurve25519, ssh.KeyExchangeECDHP256}
	for _, k := range append(a.KeyExchanges, ssh.InsecureKeyExchangeDH14SHA1) {
		if k != ssh.KeyExchangeCurve25519 && k != ssh.KeyExchangeECDHP256 {
			cfg.KeyExchanges = append(cfg.KeyExchanges, k)
		}
	}
	cfg.RekeyThreshold = 1 << 35 // like OpenSSH for AES (new keys stop all traffic for a moment)
	conn, chans, reqs, err := ssh.NewClientConn(&hello{Conn: way, r: bufio.NewReaderSize(way, 64<<10), say: j.Say}, "server", cfg)
	if err != nil {
		m := err.Error()
		switch {
		case strings.Contains(m, "unable to authenticate"):
			m = "Auth fail"
		case strings.Contains(m, "no common algorithm"):
			m = "ALGO " + m
		case errors.Is(err, os.ErrDeadlineExceeded):
			m = "No SSH answer from the server"
		}
		fail(m)
	}
	way.SetDeadline(time.Time{})
	client := ssh.NewClient(conn, chans, reqs)
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		fail(err.Error())
	}
	go alive(client, way, time.Duration(j.Alive)*time.Second)
	tell("READY", strconv.Itoa(l.Addr().(*net.TCPAddr).Port))
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				time.Sleep(20 * time.Millisecond)
				continue
			}
			go serve(j, client, c.(*net.TCPConn))
		}
	}()
	err = client.Wait()
	tell("END", fmt.Sprint(err))
	time.Sleep(50 * time.Millisecond)
	os.Exit(0)
}

// alive asks the server now and then: the time of the answer is the length of the line, no answer = it is dead.
func alive(c *ssh.Client, way net.Conn, every time.Duration) {
	ask := func() {
		done := make(chan struct{})
		t := time.Now()
		go func() {
			if _, _, err := c.SendRequest("keepalive@openssh.com", true, nil); err == nil {
				ssh.RoundTrip(c.Conn, time.Since(t))
			}
			close(done)
		}()
		select {
		case <-done:
		case <-time.After(3 * every):
			tell("END", "the server does not answer any more")
			way.Close()
		}
	}
	for i := 0; i < 3; i++ {
		ask()
	}
	told := 0.0
	last := time.Now()
	for {
		time.Sleep(10 * time.Second)
		if bps, win, rtt := ssh.FlowStats(c.Conn); bps > 20e6 && bps > told*1.25 {
			told = bps
			tell("TOP", fmt.Sprintf("%.0f %d %d", bps/1e6, win>>10, rtt.Milliseconds()))
		}
		if time.Since(last) >= every {
			last = time.Now()
			ask()
		}
	}
}

func same(a []byte, b string) bool { return subtle.ConstantTimeCompare(a, []byte(b)) == 1 }

// login is the server side of SOCKS5 with user and password; nothing else is taken.
func login(j *job, c net.Conn) bool {
	b := make([]byte, 256)
	part := func() ([]byte, bool) {
		if _, err := io.ReadFull(c, b[:1]); err != nil {
			return nil, false
		}
		p := make([]byte, b[0])
		_, err := io.ReadFull(c, p)
		return p, err == nil
	}
	if _, err := io.ReadFull(c, b[:1]); err != nil || b[0] != 5 {
		return false
	}
	m, ok := part()
	if !ok || !bytes.Contains(m, []byte{2}) {
		c.Write([]byte{5, 0xFF})
		return false
	}
	c.Write([]byte{5, 2})
	if _, err := io.ReadFull(c, b[:1]); err != nil || b[0] != 1 {
		return false
	}
	u, ok1 := part()
	p, ok2 := part()
	if !ok1 || !ok2 {
		return false
	}
	if !same(u, j.Sock5U) || !same(p, j.Sock5P) {
		c.Write([]byte{1, 1})
		return false
	}
	c.Write([]byte{1, 0})
	return true
}

func serve(j *job, client *ssh.Client, c *net.TCPConn) {
	defer c.Close()
	c.SetDeadline(time.Now().Add(15 * time.Second))
	if !login(j, c) {
		return
	}
	h := make([]byte, 4, 300)
	if _, err := io.ReadFull(c, h); err != nil || h[0] != 5 {
		return
	}
	var host string
	n := 0
	switch h[3] {
	case 1:
		n = 4
	case 4:
		n = 16
	case 3:
		var l [1]byte
		if _, err := io.ReadFull(c, l[:]); err != nil || l[0] == 0 {
			return
		}
		h = append(h, l[0])
		n = int(l[0])
	default:
		return
	}
	a := make([]byte, n+2)
	if _, err := io.ReadFull(c, a); err != nil {
		return
	}
	if h[3] == 3 {
		host = string(a[:n])
	} else {
		host = net.IP(a[:n]).String()
	}
	port := binary.BigEndian.Uint16(a[n:])
	c.SetDeadline(time.Time{})
	reply := func(code byte) { c.Write([]byte{5, code, 0, 1, 0, 0, 0, 0, 0, 0}) }
	switch h[1] {
	case 1:
		ch, err := open(client, host, port)
		if err != nil {
			reply(5)
			return
		}
		reply(0)
		relay(c, ch)
	case 3:
		udp(j, c, append(h, a...))
	default:
		reply(7)
	}
}

// open asks the server for a connection to host:port, 20 s at most.
func open(client *ssh.Client, host string, port uint16) (ssh.Channel, error) {
	type res struct {
		ch  ssh.Channel
		err error
	}
	out := make(chan res, 1)
	go func() {
		ch, rq, err := client.OpenChannel("direct-tcpip", ssh.Marshal(&struct {
			Host  string
			Port  uint32
			OHost string
			OPort uint32
		}{host, uint32(port), "127.0.0.1", 0}))
		if err == nil {
			go ssh.DiscardRequests(rq)
		}
		out <- res{ch, err}
	}()
	select {
	case r := <-out:
		return r.ch, r.err
	case <-time.After(20 * time.Second):
		go func() { // too late: nobody waits for it any more
			if r := <-out; r.err == nil {
				r.ch.Close()
			}
		}()
		return nil, errors.New("timeout")
	}
}

type counter struct {
	io.Writer
	n  int64
	mu sync.Mutex
}

func (c *counter) Write(b []byte) (int, error) {
	n, err := c.Writer.Write(b)
	c.mu.Lock()
	c.n += int64(n)
	c.mu.Unlock()
	return n, err
}
func (c *counter) now() int64 { c.mu.Lock(); defer c.mu.Unlock(); return c.n }

func pump(dst io.Writer, src io.Reader) error {
	b := pool.Get().(*[]byte)
	defer pool.Put(b)
	_, err := io.CopyBuffer(struct{ io.Writer }{dst}, struct{ io.Reader }{src}, *b)
	return err
}

func relay(c *net.TCPConn, ch ssh.Channel) {
	defer ch.Close()
	down := make(chan error, 1)
	got := &counter{Writer: c}
	go func() {
		err := pump(got, ch)
		c.CloseWrite()
		if err != nil { // the app is gone: end the other direction too
			c.Close()
		}
		down <- err
	}()
	if err := pump(ch, c); err != nil {
		return
	}
	ch.CloseWrite()
	// the app has said everything, but its download may still run: as long as data comes, keep it
	for {
		was := got.now()
		select {
		case <-down:
			return
		case <-time.After(30 * time.Second):
			if got.now() == was {
				return
			}
		}
	}
}

// udp hands a UDP request to the app's own port, which talks to udpgw through us.
func udp(j *job, c *net.TCPConn, request []byte) {
	if j.UDP == 0 {
		c.Write([]byte{5, 7, 0, 1, 0, 0, 0, 0, 0, 0})
		return
	}
	k, err := net.DialTimeout("tcp", "127.0.0.1:"+strconv.Itoa(j.UDP), 5*time.Second)
	if err != nil {
		c.Write([]byte{5, 1, 0, 1, 0, 0, 0, 0, 0, 0})
		return
	}
	defer k.Close()
	k.Write([]byte{5, 1, 2})
	b := make([]byte, 2)
	if _, err := io.ReadFull(k, b); err != nil || b[1] != 2 {
		return
	}
	m := append([]byte{1, byte(len(j.Sock5U))}, j.Sock5U...)
	k.Write(append(append(m, byte(len(j.Sock5P))), j.Sock5P...))
	if _, err := io.ReadFull(k, b); err != nil || b[1] != 0 {
		return
	}
	k.Write(request)
	go func() { io.Copy(c, k); c.Close() }()
	io.Copy(k, c) // the UDP flow lives as long as this connection
}
