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
// message, the next page) stands behind it. Here all channels together get a bit more than twice what the line holds
// (measured speed x measured round trip), shared by those that load something. Speed comes first: the line is always
// full, also a mobile one that stops and jumps; the queue is as short as that allows.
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
	active map[*channel]*use
	top    float64 // the most that one channel got lately
	max    int64   // for all channels together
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

// Game mode: a short queue comes before the last bit of speed. The server may send what the line holds and only
// gameQueue more, so a game's packet does not stand behind a download or a video. Set once, before the login.
var gameMode bool

const (
	gameQueue = 40 * time.Millisecond
	gameMin   = 64 << 10
)

func SetGame(on bool) { gameMode = on }

// use: what a channel did lately.
type use struct {
	last time.Time
	got  float64 // bytes, fading away within a second
}

func newFlow() *Flow {
	return &Flow{min: 120 * time.Millisecond, begin: time.Now(), active: map[*channel]*use{}, max: flowMaxTotal}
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
	case gameMode:
		return flowMin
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
	u := f.active[c]
	if u == nil {
		u = &use{}
		f.active[c] = u
	}
	u.last = now
	u.got += float64(n)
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
	f.top = 0
	for k, u := range f.active {
		u.got *= 0.8
		f.top = max(f.top, u.got)
		if now.Sub(u.last) > max(3*f.min, 400*time.Millisecond) {
			delete(f.active, k)
		}
	}
	if f.rate > f.Top {
		f.Top, f.TopWin = f.rate, f.total()
	}
}

// total is what all channels together may have on the way: the measured speed for two round trips and 120 ms more, twice that while
// it still goes up. A
// mobile line stops and jumps by that much all the time; with less, the window itself makes the line slow, the lower
// speed then makes the window smaller, and so on.
func (f *Flow) total() int64 {
	if gameMode {
		return min(max(int64(f.rate*(f.min+gameQueue).Seconds()), flowMin), f.max)
	}
	t := 2*f.min.Seconds() + 0.12
	if time.Since(f.grew) < 3*flowSlice {
		t *= 2 // the speed is still going up: do not hold it back
	}
	return min(max(int64(f.rate*t)+(512<<10), 1<<20), f.max)
}

// want is the window that c should have now. Only channels that really load something share it: a chat next to a
// download must not take half of the download's window.
func (f *Flow) want(c *channel) int64 {
	f.mu.Lock()
	defer f.mu.Unlock()
	heavy := 0
	for _, u := range f.active {
		if u.got > f.top/8 {
			heavy++
		}
	}
	w := f.total() / int64(max(heavy, 1))
	if gameMode {
		return max(w, gameMin)
	}
	if u := f.active[c]; u != nil && u.got <= f.top/8 {
		w = min(w, 1<<20)
	}
	return max(w, flowMin)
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
	want := c.mux.flow.want(c)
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
