// This file is added to golang.org/x/crypto/ssh by tools/ssh_patch.py. ReX VPN code, not a part of that library.

package ssh

import (
	"sync"
	"time"
)

// Flow decides how much the server may send ahead, for one SSH connection.
//
// The library lets every channel have 2 MB on its way, always. On a far, fast line one download is then too slow
// (2 MB per round trip), and with many downloads far too much waits in the queue: every other answer (a game, a
// message, the next page) stands behind it. Here all active channels together get about twice what the line holds
// (measured speed x measured round trip), shared equally. So the line stays full and the queue short.
type Flow struct {
	mu     sync.Mutex
	rtts   []time.Duration
	min    time.Duration // the round trip without a queue
	begin  time.Time     // of the running time slice
	got    int64         // bytes in it
	rates  [16]float64   // bytes per second in the last slices
	at     int
	rate   float64   // the best of them
	grew   time.Time // when that last went up a good bit: a download that just started is still finding its speed
	active map[*channel]time.Time
	max    int64 // for all channels together
	Top    float64
	TopWin int64
}

const (
	flowMin   = 256 << 10 // a channel always gets this much
	flowSlice = 120 * time.Millisecond
)

var flowMaxTotal int64 = 16 << 20

// SetFlowMax sets the most that all channels of a connection may have on their way.
func SetFlowMax(n int64) { flowMaxTotal = n }

func newFlow() *Flow {
	return &Flow{min: 120 * time.Millisecond, begin: time.Now(), active: map[*channel]time.Time{}, max: flowMaxTotal}
}

// used is the number of open channels.
func (c *chanList) used() (n int) {
	c.Lock()
	defer c.Unlock()
	for _, x := range c.chans {
		if x != nil {
			n++
		}
	}
	return
}

// firstWindow is what a new channel starts with: less when many are open, so a page with 100 connections can not
// fill the phone's memory.
func firstWindow(open int) uint32 {
	switch {
	case open < 12:
		return 1 << 20
	case open < 40:
		return 512 << 10
	}
	return flowMin
}

func (f *Flow) gone(c *channel) {
	f.mu.Lock()
	delete(f.active, c)
	f.mu.Unlock()
}

// data: n bytes came in on c.
func (f *Flow) data(c *channel, n int) {
	now := time.Now()
	f.mu.Lock()
	defer f.mu.Unlock()
	f.active[c] = now
	f.got += int64(n)
	d := now.Sub(f.begin)
	if d < flowSlice {
		return
	}
	r := float64(f.got) / d.Seconds()
	f.begin, f.got = now, 0
	skip := 1
	if d > 4*flowSlice { // it was quiet: the old speeds say nothing any more
		skip = min(int(d/flowSlice), len(f.rates))
	}
	for i := 0; i < skip; i++ {
		f.at = (f.at + 1) % len(f.rates)
		f.rates[f.at] = 0
	}
	best := 0.0
	for _, x := range f.rates {
		best = max(best, x)
	}
	if r > best*1.15 {
		f.grew = now
	}
	f.rates[f.at] = r
	f.rate = max(best, r)
	for k, t := range f.active {
		if now.Sub(t) > max(3*f.min, 400*time.Millisecond) {
			delete(f.active, k)
		}
	}
	if f.rate > f.Top {
		f.Top, f.TopWin = f.rate, f.total()
	}
}

func (f *Flow) total() int64 {
	gain := 2.0
	if time.Since(f.grew) < 3*flowSlice {
		gain = 4 // the speed is still going up: do not hold it back
	}
	return min(max(int64(gain*f.rate*f.min.Seconds())+(512<<10), 1<<20), f.max)
}

// want is the window that c should have now.
func (f *Flow) want() int64 {
	f.mu.Lock()
	defer f.mu.Unlock()
	return max(f.total()/int64(max(len(f.active), 1)), flowMin)
}

func (f *Flow) roundTrip(d time.Duration) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.rtts = append(f.rtts, d); len(f.rtts) > 20 {
		f.rtts = f.rtts[1:]
	}
	f.min = f.rtts[0]
	for _, x := range f.rtts {
		f.min = min(f.min, x)
	}
	f.min = max(f.min, 5*time.Millisecond)
}

// RoundTrip tells the connection how long an answer from the server took.
func RoundTrip(c Conn, d time.Duration) {
	if f := flowOf(c); f != nil {
		f.roundTrip(d)
	}
}

// FlowStats gives the best speed so far (bits per second), the window then, and the round trip.
func FlowStats(c Conn) (bps float64, window int64, rtt time.Duration) {
	if f := flowOf(c); f != nil {
		f.mu.Lock()
		defer f.mu.Unlock()
		return f.Top * 8, f.TopWin, f.min
	}
	return
}

func flowOf(c Conn) *Flow {
	if x, ok := c.(*Client); ok {
		c = x.Conn
	}
	if x, ok := c.(*connection); ok && x.mux != nil {
		return x.mux.flow
	}
	return nil
}

func (c *channel) adjustWindow(adj uint32) error {
	want := c.mux.flow.want()
	c.windowMu.Lock()
	c.myConsumed -= min(c.myConsumed, adj) // here: received, not yet read by the app
	have := int64(c.myWindow) + int64(c.myConsumed)
	var add int64
	if give := want - have; give >= max(want/8, 32<<10) || (give > 0 && int64(c.myWindow) < want/2) {
		add = give
		c.myWindow += uint32(add)
	}
	c.windowMu.Unlock()
	if add == 0 {
		return nil
	}
	return c.sendMessage(windowAdjustMsg{AdditionalBytes: uint32(add)})
}
