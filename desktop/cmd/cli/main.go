// recv DIR NAME [yes|no|ask] | send DIR NAME PEER PATH... : one engine as a process, driven by the tests.
package main

import (
	"bufio"
	"encoding/json"
	"fmt"
	"net"
	"net/netip"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"owlshare/owl"
)

type env struct {
	dir, name string
	limit     int64
}

func kind(n string) string {
	switch {
	case strings.HasPrefix(n, "p2p"), strings.HasPrefix(n, "ap"):
		return owl.Direct
	case strings.HasPrefix(n, "usb"):
		return owl.USB
	case strings.HasPrefix(n, "eth"):
		return owl.Wire
	}
	return owl.Wifi
}

func (e env) Nets() []owl.Net {
	var l []owl.Net
	is, _ := net.Interfaces()
	for _, i := range is {
		if i.Flags&net.FlagUp == 0 || i.Flags&net.FlagLoopback != 0 {
			continue
		}
		as, _ := i.Addrs()
		for _, a := range as {
			if p, err := netip.ParsePrefix(a.String()); err == nil && p.Addr().Is4() {
				x := i
				l = append(l, owl.Net{Name: i.Name, Kind: kind(i.Name), Addr: p.Addr(), Bits: p.Bits(), Index: i.Index, Iface: &x})
			}
		}
	}
	return l
}
func (e env) Data() string           { return filepath.Join(e.dir, "data") }
func (e env) Save() string           { return filepath.Join(e.dir, "OWLSHARE") }
func (e env) Free(d string) int64    { return owl.FreeSpace(d) }
func (e env) MaxFile(d string) int64 { return min(e.limit, owl.FileLimit(d)) }
func (e env) Name() string           { return e.name }
func (e env) Type() string           { return "laptop" }
func (e env) OS() string             { return "test" }
func (e env) Arrived([]string)       {}
func (e env) Extra(*owl.Link, owl.M) {}
func (e env) Changed()               {}

func main() {
	a := os.Args[1:]
	x := env{a[1], a[2], 1<<63 - 1}
	os.MkdirAll(x.Save(), 0o755)
	if v := os.Getenv("LIMIT"); v != "" {
		x.limit, _ = strconv.ParseInt(v, 10, 64)
	}
	if v := os.Getenv("PIPES"); v != "" {
		owl.Pipes, _ = strconv.Atoi(v)
	}
	e, err := owl.New(x)
	if err == nil {
		err = e.Start()
	}
	if err != nil {
		panic(err)
	}
	go func() {
		for s := bufio.NewScanner(os.Stdin); s.Scan(); {
			for _, j := range e.View() {
				id := j["id"].(string)
				switch s.Text() {
				case "pause":
					e.Hold(id, true)
				case "go":
					e.Hold(id, false)
				case "cancel":
					e.Cancel(id)
				case "again":
					e.Again(id)
				case "trust":
					e.Store.Trust(j["peer"].(string), true)
				}
			}
		}
	}()
	if a[0] == "recv" {
		mode := "yes"
		if len(a) > 3 {
			mode = a[3]
		}
		told := map[string]bool{}
		for ; ; time.Sleep(50 * time.Millisecond) {
			for _, j := range e.View() {
				id := j["id"].(string)
				if j["state"] == "ask" && j["listed"] == true {
					if p, _ := j["problem"].(string); p != "" && !told[id+p] {
						told[id+p] = true
						fmt.Println("PROBLEM", p)
					}
					if mode == "yes" {
						e.Yes(id)
					} else if mode == "no" {
						e.No(id)
					}
				}
				s := fmt.Sprint(j["state"], " ", j["why"])
				if !told[id+s] {
					told[id+s] = true
					b := ""
					if j["state"] == "done" {
						b = " " + string(must(json.Marshal(j)))
					}
					fmt.Println(id[:6], s, j["done"], b)
				}
			}
		}
	}
	if a[0] == "watch" {
		// Says each time the other one comes into sight or drops out of it.
		was, t0, end := false, time.Now(), time.Minute
		for ; time.Since(t0) < end; time.Sleep(100 * time.Millisecond) {
			if now := e.Find(a[3]) != nil; now != was {
				was = now
				fmt.Println(map[bool]string{true: "SEEN", false: "GONE"}[now], time.Since(t0).Milliseconds())
				end = time.Minute
				if !now {
					end = time.Since(t0) + 3*time.Second
				}
			}
		}
		fmt.Println("END")
		return
	}
	var it []owl.Item
	for _, p := range a[4:] {
		it = append(it, owl.Item{Path: p})
	}
	var t *owl.Target
	if ap, err := netip.ParseAddrPort(a[3]); err == nil {
		t = &owl.Target{At: []netip.AddrPort{ap}}
	}
	for i := 0; t == nil && i < 400; i++ {
		t = e.Find(a[3])
		time.Sleep(50 * time.Millisecond)
	}
	if t == nil {
		fmt.Println("NOPEER")
		os.Exit(3)
	}
	id := e.Send(t, it, nil)
	was := ""
	var t0 time.Time
	for ; ; time.Sleep(20 * time.Millisecond) {
		for _, j := range e.View() {
			if j["id"] != id {
				continue
			}
			if s := fmt.Sprint(j["state"], " ", j["why"]); s != was {
				was = s
				fmt.Println(time.Now().UnixMilli()%1000000, s, j["done"], "sas="+j["sas"].(string))
			}
			if j["state"] == "run" && t0.IsZero() {
				t0 = time.Now()
			}
			switch j["state"] {
			case "done":
				d := time.Since(t0).Seconds()
				f := j["failed"]
				if f == nil {
					f = []any{}
				}
				n := j["done"].(int64)
				fmt.Printf("OK %d bytes %v files in %.2fs = %.1f MB/s failed=%s\n", n, j["files"], d, float64(n)/d/1e6, must(json.Marshal(f)))
				os.Exit(0)
			case "fail", "no", "stop":
				os.Exit(2)
			}
		}
	}
}

func must(b []byte, err error) []byte { return b }
