package main

// Bench tool: "go-ssh" = a SOCKS5 proxy over one x/crypto/ssh connection (what native apps do),
// "servers" = echo / endless source / sink, "measure" = ping and speed through a SOCKS5 port or straight.
import (
	"bufio"
	"encoding/base64"
	"encoding/binary"
	"fmt"
	"io"
	"net"
	"os"
	"os/exec"
	"sort"
	"strconv"
	"strings"
	"sync/atomic"
	"syscall"
	"time"

	"golang.org/x/crypto/ssh"
)

func must(e error) {
	if e != nil {
		fmt.Println("RESULT ERROR", e)
		os.Exit(1)
	}
}
func servers() {
	l := func(p string, f func(net.Conn)) {
		s, e := net.Listen("tcp", ":"+p)
		must(e)
		go func() {
			for {
				c, e := s.Accept()
				if e == nil {
					go f(c)
				}
			}
		}()
	}
	l("9010", func(c net.Conn) { io.Copy(c, c) })
	l("9009", func(c net.Conn) {
		b := make([]byte, 262144)
		for {
			if _, e := c.Write(b); e != nil {
				c.Close()
				return
			}
		}
	})
	l("9011", func(c net.Conn) { io.Copy(io.Discard, c) })
	select {}
}
func gossh(addr, listen string) {
	c, e := ssh.Dial("tcp", addr, &ssh.ClientConfig{User: "rexbench", Auth: []ssh.AuthMethod{ssh.Password("rexbench")}, HostKeyCallback: ssh.InsecureIgnoreHostKey(),
		Config: ssh.Config{Ciphers: []string{"aes128-gcm@openssh.com"}}})
	must(e)
	s, e := net.Listen("tcp", listen)
	must(e)
	for {
		k, e := s.Accept()
		if e != nil {
			continue
		}
		go func() {
			defer k.Close()
			b := make([]byte, 300)
			io.ReadFull(k, b[:2])
			io.ReadFull(k, b[2:2+int(b[1])])
			if b[2] == 2 || (b[1] > 1 && b[3] == 2) {
				k.Write([]byte{5, 2})
				io.ReadFull(k, b[:2])
				io.ReadFull(k, b[2:2+int(b[1])+1])
				n := int(b[2+int(b[1])])
				io.ReadFull(k, b[:n])
				k.Write([]byte{1, 0})
			} else {
				k.Write([]byte{5, 0})
			}
			io.ReadFull(k, b[:4])
			io.ReadFull(k, b[4:10])
			d, e := c.Dial("tcp", net.IP(b[4:8]).String()+":"+strconv.Itoa(int(binary.BigEndian.Uint16(b[8:10]))))
			if e != nil {
				return
			}
			k.Write([]byte{5, 0, 0, 1, 0, 0, 0, 0, 0, 0})
			go func() { io.Copy(d, k); d.Close() }()
			io.Copy(k, d)
		}()
	}
}

var socks string

func dial(host string, port int) net.Conn {
	if socks == "-" {
		c, e := net.Dial("tcp", host+":"+strconv.Itoa(port))
		must(e)
		return c
	}
	c, e := net.Dial("tcp", socks)
	must(e)
	c.Write([]byte{5, 1, 2})
	b := make([]byte, 16)
	io.ReadFull(c, b[:2])
	if b[1] == 2 {
		c.Write([]byte{1, 1, 'u', 1, 'p'})
		io.ReadFull(c, b[:2])
	}
	c.Write(append(append([]byte{5, 1, 0, 1}, net.ParseIP(host).To4()...), byte(port>>8), byte(port)))
	io.ReadFull(c, b[:10])
	return c
}
func pingOnce(c net.Conn) float64 {
	b := make([]byte, 24)
	t := time.Now()
	c.Write(b)
	c.SetReadDeadline(time.Now().Add(20 * time.Second))
	if _, e := io.ReadFull(c, b); e != nil {
		return -1
	}
	return float64(time.Since(t).Microseconds()) / 1000
}
func med(v []float64) string {
	sort.Float64s(v)
	return fmt.Sprintf("%.0f/%.0f/%.0f", v[len(v)/10], v[len(v)/2], v[len(v)*9/10])
}
func measure(tag, host string, conns int) {
	c := dial(host, 9010)
	pingOnce(c)
	var idle, open []float64
	for i := 0; i < 25; i++ {
		idle = append(idle, pingOnce(c))
		time.Sleep(60 * time.Millisecond)
	}
	for i := 0; i < 8; i++ {
		t := time.Now()
		k := dial(host, 9010)
		pingOnce(k)
		open = append(open, float64(time.Since(t).Microseconds())/1000)
		k.Close()
	}
	run := func(port int, up bool) (float64, string) {
		var got int64
		var cs []net.Conn
		for i := 0; i < conns; i++ {
			k := dial(host, port)
			cs = append(cs, k)
			go func() {
				b := make([]byte, 65536)
				for {
					var n int
					var e error
					if up {
						n, e = k.Write(b)
					} else {
						n, e = k.Read(b)
					}
					atomic.AddInt64(&got, int64(n))
					if e != nil {
						return
					}
				}
			}()
		}
		time.Sleep(4 * time.Second)
		g := atomic.LoadInt64(&got)
		t := time.Now()
		var p []float64
		for time.Since(t) < 9*time.Second {
			p = append(p, pingOnce(c))
			time.Sleep(80 * time.Millisecond)
		}
		s := float64(atomic.LoadInt64(&got)-g) * 8 / time.Since(t).Seconds() / 1e6
		for _, k := range cs {
			k.Close()
		}
		time.Sleep(3 * time.Second)
		return s, med(p)
	}
	d, dp := run(9009, false)
	u, up := run(9011, true)
	fmt.Printf("RESULT %-34s idle ping %-12s open+ping %-12s | down %4.0f Mbps ping %-14s | up %3.0f Mbps ping %s\n", tag, med(idle), med(open), d, dp, u, up)
}
// rex starts the app's engine like the app does, and writes its port to a file.
func rex(bin, addr, out, how, win string) {
	p := "/tmp/" + out + ".sock"
	os.Remove(p)
	cmd := exec.Command(bin, p)
	cmd.Stdout, cmd.Stderr = os.Stdout, os.Stderr
	must(cmd.Start())
	dial := func() *net.UnixConn {
		for i := 0; i < 200; i++ {
			if c, e := net.Dial("unix", p); e == nil {
				return c.(*net.UnixConn)
			}
			time.Sleep(20 * time.Millisecond)
		}
		must(fmt.Errorf("engine did not start"))
		return nil
	}
	ctl := dial()
	way, e := net.Dial("tcp", addr)
	must(e)
	line := []byte(`{"user":"rexbench","pass":"rexbench","su":"u","sp":"p","maxwin":` + win + `,"limitms":15000,"say":true,"alive":30,"direct":` + strconv.FormatBool(how == "direct") + "}\n")
	if how == "direct" {
		f, _ := way.(*net.TCPConn).File()
		ctl.WriteMsgUnix(line, syscall.UnixRights(int(f.Fd())), nil)
		f.Close()
	} else {
		ctl.Write(line)
		d := dial()
		r, _ := way.(*net.TCPConn).SyscallConn()
		r.Control(func(fd uintptr) { syscall.SetsockoptInt(int(fd), 6, 25, 256<<10) })
		go io.Copy(d, way)
		go io.Copy(way, d)
	}
	in := bufio.NewScanner(ctl)
	for in.Scan() {
		w, b, _ := strings.Cut(in.Text(), " ")
		x, _ := base64.StdEncoding.DecodeString(b)
		switch w {
		case "HOSTKEY":
			ctl.Write([]byte("OK\n"))
		case "READY":
			os.WriteFile(out, x, 0o644)
		default:
			fmt.Println(out, w, string(x))
		}
	}
}
func main() {
	switch os.Args[1] {
	case "servers":
		servers()
	case "rex":
		rex(os.Args[2], os.Args[3], os.Args[4], os.Args[5], os.Args[6])
	case "go-ssh":
		gossh(os.Args[2], os.Args[3])
	case "measure":
		socks = os.Args[2]
		n, _ := strconv.Atoi(os.Args[5])
		measure(os.Args[3], os.Args[4], n)
	}
}
