package main

import (
	"errors"
	"fmt"
	"image"
	"net"
	"net/netip"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"strings"
	"time"

	"owlshare/owl"
)

// On Linux the program runs without a window of its own: it prints the address of its screen. The tests use it so.

type extra struct{}

func dataDir() string {
	if d := os.Getenv("OWL_HOME"); d != "" {
		return filepath.Join(d, "data")
	}
	c, _ := os.UserConfigDir()
	return filepath.Join(c, "OWLSHARE")
}

func downloads() string {
	if d := os.Getenv("OWL_HOME"); d != "" {
		return d
	}
	h, _ := os.UserHomeDir()
	return filepath.Join(h, "Downloads")
}

func (m *machine) OS() string { return "Linux" }

func (m *machine) Name() string {
	if n := os.Getenv("OWL_NAME"); n != "" {
		return n
	}
	n, _ := os.Hostname()
	return n
}

func (m *machine) Nets() []owl.Net {
	var l []owl.Net
	is, _ := net.Interfaces()
	for _, i := range is {
		if i.Flags&net.FlagUp == 0 || i.Flags&net.FlagLoopback != 0 || strings.HasPrefix(i.Name, "docker") || strings.HasPrefix(i.Name, "br-") || strings.HasPrefix(i.Name, "veth") {
			continue
		}
		k := owl.Wire
		switch {
		case strings.HasPrefix(i.Name, "wl"):
			k = owl.Wifi
		case strings.HasPrefix(i.Name, "p2p"), strings.HasPrefix(i.Name, "ap"):
			k = owl.Direct
		case strings.HasPrefix(i.Name, "usb"), strings.HasPrefix(i.Name, "enx"):
			k = owl.USB
		}
		as, _ := i.Addrs()
		for _, a := range as {
			if p, err := netip.ParsePrefix(a.String()); err == nil && p.Addr().Is4() {
				x := i
				l = append(l, owl.Net{Name: i.Name, Kind: k, Addr: p.Addr(), Bits: p.Bits(), Index: i.Index, Iface: &x})
			}
		}
	}
	return l
}

var errNone = errors.New("not here")

func pick(dirs bool) ([]string, error) {
	if p := os.Getenv("OWL_PICK"); p != "" {
		return strings.Split(p, ":"), nil
	}
	return nil, errNone
}
func pickOne(string) (string, error) { return "", errNone }
func open(p string) error            { return exec.Command("xdg-open", p).Start() }
func reveal(p string) error          { return exec.Command("xdg-open", filepath.Dir(p)).Start() }

// Drives are given by the tests, since only Windows has a program of its own.
func (m *machine) Drives() []string {
	if p := os.Getenv("OWL_DRIVES"); p != "" {
		return strings.Split(p, ":")
	}
	h, _ := os.UserHomeDir()
	return []string{h}
}
func (m *machine) Quiet(bool)                    {}
func (m *machine) First() []string               { return nil }
func (m *machine) Skip(string, os.FileInfo) bool { return false }
func shown(string) image.Image                   { return nil }
func away(string) bool                           { return false }

func (m *machine) places() []owl.M {
	l := []owl.M{}
	for _, d := range m.Drives() {
		l = append(l, owl.M{"n": filepath.Base(d), "p": d, "k": "disk", "free": owl.FreeSpace(d)})
	}
	return l
}

func (m *machine) special(string, owl.M) (any, error) { return nil, owl.Told("error") }
func (m *machine) Raise() (owl.Spot, error)           { return owl.Spot{}, owl.Told("card") }
func (m *machine) Join(_, _ string) error             { return owl.Told("card") }
func (m *machine) Lower()                             {}

func (m *machine) own(s owl.M) {
	s["can"] = owl.M{"native": true, "camera": true, "reveal": true, "direct": os.Getenv("OWL_WINDOWS") != "", "firewall": os.Getenv("OWL_WINDOWS") != "", "shell": os.Getenv("OWL_WINDOWS") != "", "tray": os.Getenv("OWL_WINDOWS") != "", "autorun": os.Getenv("OWL_WINDOWS") != ""}
}

func main() {
	m, u, err := start()
	if err != nil {
		fmt.Println("error", err)
		os.Exit(1)
	}
	m.given(os.Args[1:])
	fmt.Println("PICS", m.pics)
	fmt.Println("SCREEN", u)
	c := make(chan os.Signal, 1)
	signal.Notify(c, os.Interrupt)
	<-c
	m.end()
	time.Sleep(50 * time.Millisecond)
}
