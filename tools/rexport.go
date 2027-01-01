package client

// ReX VPN's way out for the DNS tunnel clients (copied in by dns_port.py):
//   - one UDP port, the one the app asks for (REX_PORT), the same for every connection: see DnsWay.kt
//   - several DNS resolvers at the same time (REX_RES, "1.1.1.1:53,8.8.8.8:53"): every query goes to one of those that answer,
//     so a limit per resolver counts for a part of the line only, and one that stops answering is left out within seconds
//   - how much may be under way follows the line (rexWatch): 4 times what the line carries in one round trip. A fixed, large
//     window fills the queue of a slow line, and then a new page waits for many seconds behind a download

import (
	"errors"
	"net"
	"os"
	"strconv"
	"strings"
	"sync"
	"time"
)

type rexPeer struct {
	addr      *net.UDPAddr
	sent, got float64 // faded out over some seconds
	heard     bool
	turn      float64
}

type rexQuery struct {
	at   time.Time
	peer int
}

type rexConn struct {
	*net.UDPConn
	mu    sync.Mutex
	home  net.Addr // the tunnel knows one resolver only: every answer seems to come from it
	peers []*rexPeer
	out   map[uint16]rexQuery
	bytes int64         // good answers since the last look
	best  time.Duration // the shortest round trip so far
	tick  time.Time
}

var rexLine struct {
	sync.Mutex
	c *rexConn
}

func rexSame(a, b *net.UDPAddr) bool { return a.Port == b.Port && a.IP.Equal(b.IP) }

// rexListen opens the port the app asks for; if it is taken, any other.
func rexListen() (net.PacketConn, error) {
	port, _ := strconv.Atoi(os.Getenv("REX_PORT"))
	u, err := net.ListenUDP("udp", &net.UDPAddr{Port: port})
	if err != nil && port != 0 {
		u, err = net.ListenUDP("udp", nil)
	}
	if err != nil {
		return nil, err
	}
	u.SetReadBuffer(4 << 20)
	c := &rexConn{UDPConn: u, out: map[uint16]rexQuery{}, tick: time.Now()}
	for _, r := range strings.Split(os.Getenv("REX_RES"), ",") {
		if a, err := net.ResolveUDPAddr("udp", strings.TrimSpace(r)); err == nil && a.IP != nil {
			c.peers = append(c.peers, &rexPeer{addr: a})
		}
	}
	rexLine.Lock()
	rexLine.c = c
	rexLine.Unlock()
	return c, nil
}

// score: the part of the queries this resolver answers, from 0 to 1. Few queries say little, so it starts at 1.
func (p *rexPeer) score() float64 { return min(1, (p.got+3)/(p.sent+3)) }

// fade lets old answers count less: after 3 seconds half. The caller holds the lock.
func (c *rexConn) fade(now time.Time) {
	if d := now.Sub(c.tick); d >= 500*time.Millisecond {
		f := 1.0
		for ; d >= 500*time.Millisecond; d -= 500 * time.Millisecond {
			f *= 0.89
		}
		for _, p := range c.peers {
			p.sent *= f
			p.got *= f
		}
		c.tick = now.Add(-d)
		for id, q := range c.out {
			if now.Sub(q.at) > 10*time.Second {
				delete(c.out, id)
			}
		}
	}
}

// pick says which resolvers get the next query. The caller holds the lock.
func (c *rexConn) pick() []int {
	heard, top := false, 0.0
	for _, p := range c.peers {
		if p.heard {
			heard = true
			top = max(top, p.score())
		}
	}
	var all []int
	if !heard { // nobody answered yet: ask all, the first answer counts
		for i := range c.peers {
			all = append(all, i)
		}
		return all
	}
	next := 0
	for i, p := range c.peers {
		w := p.score()
		if !p.heard || w < top/2 {
			w = 0.02 // now and then, to see if it is back
		}
		p.turn += w
		if p.turn > c.peers[next].turn {
			next = i
		}
	}
	sum := 0.0
	for _, p := range c.peers {
		if w := p.score(); p.heard && w >= top/2 {
			sum += w
		} else {
			sum += 0.02
		}
	}
	c.peers[next].turn -= sum
	return []int{next}
}

// WriteTo: a query that could not be sent (no signal for a moment) is a lost packet, not the end of the tunnel.
func (c *rexConn) WriteTo(p []byte, home net.Addr) (int, error) {
	now := time.Now()
	c.mu.Lock()
	c.fade(now)
	c.home = home
	to := []net.Addr{home}
	if len(c.peers) > 1 {
		to = to[:0]
		for _, i := range c.pick() {
			c.peers[i].sent++
			to = append(to, c.peers[i].addr)
		}
	}
	if len(p) > 2 {
		c.out[uint16(p[0])<<8|uint16(p[1])] = rexQuery{at: now}
	}
	c.mu.Unlock()
	for _, a := range to {
		if _, err := c.UDPConn.WriteTo(p, a); errors.Is(err, net.ErrClosed) {
			return 0, err
		}
	}
	return len(p), nil
}

func (c *rexConn) ReadFrom(b []byte) (int, net.Addr, error) {
	for {
		n, from, err := c.UDPConn.ReadFromUDP(b)
		if err != nil {
			return n, from, err
		}
		good := n > 12 && b[2]&0x80 != 0 && b[3]&15 == 0
		c.mu.Lock()
		if len(c.peers) > 1 {
			var who *rexPeer
			for _, p := range c.peers {
				if rexSame(p.addr, from) {
					who = p
				}
			}
			if who == nil { // not from one of the resolvers
				c.mu.Unlock()
				continue
			}
			if good {
				who.got++
				who.heard = true
			}
		}
		if good {
			c.bytes += int64(n)
			id := uint16(b[0])<<8 | uint16(b[1])
			if q, ok := c.out[id]; ok {
				if t := time.Since(q.at); c.best == 0 || t < c.best {
					c.best = t
				}
				delete(c.out, id)
			}
		}
		var at net.Addr = from
		if len(c.peers) > 1 && c.home != nil {
			at = c.home
		}
		c.mu.Unlock()
		return n, at, nil
	}
}

// rexWindow: how many packets of about 1000 bytes may be under way.
func rexWindow(perSecond float64, trip time.Duration, most int) int {
	trip = max(trip, 30*time.Millisecond)
	return max(64, min(most, int(4*perSecond*trip.Seconds()/1000)))
}

// rexWatch sets the window of a connection again and again, until the connection is replaced.
func rexWatch(conn interface{ SetWindowSize(int, int) }, most int) {
	rexLine.Lock()
	c := rexLine.c
	rexLine.Unlock()
	up := min(128, most)
	if c == nil || most < 64 {
		conn.SetWindowSize(up, most)
		return
	}
	cur := min(128, most)
	conn.SetWindowSize(up, cur)
	rexMu.Lock()
	rexGen++
	gen := rexGen
	rexMu.Unlock()
	go func() {
		var seen [10]float64
		for i := 0; ; i++ {
			t := time.Now()
			time.Sleep(500 * time.Millisecond)
			rexMu.Lock()
			over := gen != rexGen
			rexMu.Unlock()
			if over {
				return
			}
			c.mu.Lock()
			n, trip := c.bytes, c.best
			c.bytes = 0
			c.mu.Unlock()
			seen[i%len(seen)] = float64(n) / time.Since(t).Seconds()
			top := 0.0
			for _, v := range seen {
				top = max(top, v)
			}
			want := rexWindow(top, trip, most)
			if want < cur { // what is under way already must still fit
				want = max(want, cur*9/10)
			}
			if want != cur {
				cur = want
				conn.SetWindowSize(up, cur)
			}
		}
	}()
}

var (
	rexMu  sync.Mutex
	rexGen int
)
