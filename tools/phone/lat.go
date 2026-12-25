// Round trips on one open TCP connection through the VPN: lat HOST:PORT. For the phone check (runs on the phone).
package main

import (
	"fmt"
	"io"
	"net"
	"os"
	"sort"
	"time"
)

func main() {
	c, err := net.DialTimeout("tcp", os.Args[1], 8*time.Second)
	if err != nil {
		fmt.Println("no", err)
		return
	}
	for _, gap := range []time.Duration{50 * time.Millisecond, 700 * time.Millisecond} {
		var t []float64
		b := make([]byte, 64)
		for i := 0; i < 24; i++ {
			time.Sleep(gap)
			t0 := time.Now()
			c.SetDeadline(t0.Add(5 * time.Second))
			c.Write(b)
			if _, err := io.ReadFull(c, b); err != nil {
				fmt.Println("no", err)
				return
			}
			t = append(t, float64(time.Since(t0).Microseconds())/1000)
		}
		sort.Float64s(t)
		fmt.Printf("%.1f/%.1f/%.1f ms ", t[2], t[12], t[21])
	}
	fmt.Println()
}
