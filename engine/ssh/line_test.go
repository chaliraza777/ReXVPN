package main

import (
	"io"
	"math/rand"
	"net"
	"sort"
	"sync/atomic"
	"testing"
	"time"
)

type pkt struct {
	b  []byte
	at time.Time
}

// line: the phone's way to the server. down = Mbps, base = one way, wob = extra delay that changes (never out of order), stall = the line stops for that long now and then
func line(t *testing.T, to net.Listener, mbps float64, base, wob, stall time.Duration) net.Listener {
	l, _ := net.Listen("tcp", "127.0.0.1:0")
	t.Cleanup(func() { l.Close() })
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			s, _ := net.Dial("tcp", to.Addr().String())
			pipe := func(dst, src net.Conn, mbps float64, wob, stall time.Duration, seed int64) {
				q := make(chan pkt, 1<<16)
				go func() {
					for p := range q {
						time.Sleep(time.Until(p.at))
						if _, e := dst.Write(p.b); e != nil {
							dst.Close()
							src.Close()
						}
					}
					dst.Close()
				}()
				r := rand.New(rand.NewSource(seed))
				var free, last, next time.Time
				var ex time.Duration
				nextStall := time.Now().Add(2 * time.Second)
				for {
					b := make([]byte, 16<<10)
					n, e := src.Read(b)
					if n > 0 {
						now := time.Now()
						if now.After(next) {
							next = now.Add(150 * time.Millisecond)
							if wob > 0 {
								x := r.Float64()
								ex = time.Duration(x * x * float64(wob))
							}
						}
						if free.Before(now) {
							free = now
						}
						if stall > 0 && now.After(nextStall) {
							free = free.Add(stall)
							nextStall = now.Add(2*time.Second + time.Duration(r.Intn(2000))*time.Millisecond)
						}
						free = free.Add(time.Duration(float64(n) * 8 / (mbps * 1e6) * 1e9))
						at := free.Add(base + ex)
						if at.Before(last) {
							at = last
						}
						last = at
						q <- pkt{b[:n], at}
						if d := time.Until(free); d > 400*time.Millisecond {
							time.Sleep(d - 400*time.Millisecond)
						} // the queue on the way is not endless
					}
					if e != nil {
						close(q)
						return
					}
				}
			}
			go pipe(c, s, mbps, wob, stall, 7)
			go pipe(s, c, 40, wob/4, 0, 9)
		}
	}()
	return l
}

// TestJumpyLine: one download on a mobile line that jumps by 0 to 300 ms, with a chat next to it, uses the line. With
// the first version of flow.go it got a bit more than half of it.
func TestJumpyLine(t *testing.T) {
	src := listen(t, func(c *net.TCPConn) {
		b := make([]byte, 1<<20)
		for {
			if _, e := c.Write(b); e != nil {
				return
			}
		}
	})
	echo := listen(t, func(c *net.TCPConn) { io.Copy(c, c); c.Close() })
	const mbps = 160
	e, err := start(t, line(t, server(t, "", false), mbps, 45*time.Millisecond, 300*time.Millisecond, 0), "secret", "OK", false, 0)
	if err != nil {
		t.Fatal(err)
	}
	chat, _ := e.socks("127.0.0.1", echo)
	go func() {
		b := make([]byte, 8)
		for {
			chat.Write(b)
			if _, e := io.ReadFull(chat, b); e != nil {
				return
			}
			time.Sleep(50 * time.Millisecond)
		}
	}()
	c, _ := e.socks("127.0.0.1", src)
	var got atomic.Int64
	go func() {
		b := make([]byte, 64<<10)
		for {
			n, e := c.Read(b)
			got.Add(int64(n))
			if e != nil {
				return
			}
		}
	}()
	time.Sleep(4 * time.Second)
	a := got.Load()
	time.Sleep(10 * time.Second)
	have := float64(got.Load()-a) * 8 / 10e6
	t.Logf("%.0f of %d Mbps", have, mbps)
	if have < mbps*0.8 {
		t.Errorf("the line is not full: %.0f of %d Mbps", have, mbps)
	}
}

// TestGame: four downloads fill a line of 100 Mbps, 90 ms there and back. In game mode a small packet next to them
// (a game over udpgw is one channel like this) comes back much sooner, and the downloads still get most of the line.
func TestGame(t *testing.T) {
	src := listen(t, func(c *net.TCPConn) {
		b := make([]byte, 1<<20)
		for {
			if _, e := c.Write(b); e != nil {
				return
			}
		}
	})
	echo := listen(t, func(c *net.TCPConn) { io.Copy(c, c); c.Close() })
	run := func(game bool, wob time.Duration) (mbps, mid, worst float64) {
		gameTest = game
		defer func() { gameTest = false }()
		e, err := start(t, line(t, server(t, "", false), 100, 45*time.Millisecond, wob, 0), "secret", "OK", true, 0)
		if err != nil {
			t.Fatal(err)
		}
		time.Sleep(500 * time.Millisecond)
		var got atomic.Int64
		for i := 0; i < 4; i++ {
			c, _ := e.socks("127.0.0.1", src)
			go func() {
				b := make([]byte, 64<<10)
				for {
					n, e := c.Read(b)
					got.Add(int64(n))
					if e != nil {
						return
					}
				}
			}()
		}
		chat, _ := e.socks("127.0.0.1", echo)
		time.Sleep(3 * time.Second)
		a, t0 := got.Load(), time.Now()
		var all []float64
		for time.Since(t0) < 7*time.Second {
			b, s := make([]byte, 60), time.Now()
			chat.Write(b)
			if _, e := io.ReadFull(chat, b); e != nil {
				t.Fatal(e)
			}
			all = append(all, float64(time.Since(s).Microseconds())/1000)
			time.Sleep(30 * time.Millisecond)
		}
		mbps = float64(got.Load()-a) * 8 / time.Since(t0).Seconds() / 1e6
		e.cmd.Process.Kill()
		sort.Float64s(all)
		return mbps, all[len(all)/2], all[len(all)*95/100]
	}
	for _, wob := range []time.Duration{0, 100 * time.Millisecond} {
		s0, m0, w0 := run(false, wob)
		s1, m1, w1 := run(true, wob)
		t.Logf("jumps %v: normal %.0f Mbps, packet %.0f ms (95%%: %.0f) · game %.0f Mbps, packet %.0f ms (95%%: %.0f)", wob, s0, m0, w0, s1, m1, w1)
		if wob == 0 && (m1 > m0*0.75 || s1 < 50) {
			t.Errorf("game mode: %.0f Mbps, packet %.0f ms (normal %.0f ms)", s1, m1, m0)
		}
	}
}
