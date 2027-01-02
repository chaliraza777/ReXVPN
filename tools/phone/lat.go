// For the phone check, runs on the phone: lat HOST:PORT = round trips on one open connection through the VPN;
// lat HOST:PORT MB [SECONDS, 30] = 3 connections at once send that much each to an echo server and compare what comes back.
package main

import (
	"bytes"
	"fmt"
	"io"
	"math/rand"
	"net"
	"os"
	"sort"
	"strconv"
	"time"
)

func load(to string, mb int, limit time.Duration) {
	t0 := time.Now()
	res := make(chan error)
	for i := 0; i < 3; i++ {
		go func() {
			res <- func() error {
				c, err := net.DialTimeout("tcp", to, 8*time.Second)
				if err != nil {
					return err
				}
				defer c.Close()
				c.SetDeadline(time.Now().Add(limit))
				out := make([]byte, mb<<20)
				rand.New(rand.NewSource(int64(i))).Read(out)
				go c.Write(out)
				in := make([]byte, len(out))
				if n, err := io.ReadFull(c, in); err != nil {
					return fmt.Errorf("%d bytes, %v", n, err)
				}
				if !bytes.Equal(in, out) {
					return fmt.Errorf("the data is not the same")
				}
				return nil
			}()
		}()
	}
	for i := 0; i < 3; i++ {
		if err := <-res; err != nil {
			fmt.Println("no", err)
			return
		}
	}
	fmt.Printf("ok %d MB both ways in %.1f s\n", 3*mb, time.Since(t0).Seconds())
}

func main() {
	if len(os.Args) > 2 {
		mb, _ := strconv.Atoi(os.Args[2])
		limit := 30
		if len(os.Args) > 3 {
			limit, _ = strconv.Atoi(os.Args[3])
		}
		load(os.Args[1], mb, time.Duration(limit)*time.Second)
		return
	}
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
