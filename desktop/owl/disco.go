package owl

import (
	"encoding/json"
	"net"
	"net/netip"
	"sort"
	"sync"
	"sync/atomic"
	"time"

	"golang.org/x/net/ipv4"
)

var group = netip.MustParseAddr("239.255.71.80")

type peer struct {
	id, name, typ, os string
	port              uint16
	waits             bool // it said that it is waiting for something to be sent to it
	addr              map[netip.Addr]time.Time
}

// Disco finds the other devices: a short call on every network, and a knock on each address where calls don't get through.
type Disco struct {
	e     *Engine
	mu    sync.Mutex
	peers map[string]*peer
	c     *net.UDPConn
	pc    *ipv4.PacketConn
	bell  chan bool
	quiet bool
	// This device waits to receive, and says so to those around it.
	waiting atomic.Bool
}

func newDisco(e *Engine) *Disco {
	return &Disco{e: e, peers: map[string]*peer{}, bell: make(chan bool, 1)}
}

func (d *Disco) hidden() bool { return d.e.Store.Is("hidden", false) }

func (d *Disco) card(ask bool) M {
	return M{"owl": 1, "id": d.e.Me, "n": d.e.Name(), "t": d.e.env.Type(), "o": d.e.env.OS(), "p": d.e.Port, "q": ask, "w": d.waiting.Load()}
}

func (d *Disco) answer() M {
	if d.hidden() {
		return M{"owl": 1, "hidden": true}
	}
	return d.card(false)
}

func (d *Disco) start() {
	go d.listen()
	go d.shout()
	go d.knock()
}

func (d *Disco) stop() {
	d.mu.Lock()
	if d.c != nil {
		d.c.Close()
	}
	d.mu.Unlock()
	d.hurry()
}

func (d *Disco) hurry() {
	select {
	case d.bell <- true:
	default:
	}
}

func (d *Disco) at(id string) []netip.AddrPort {
	d.mu.Lock()
	defer d.mu.Unlock()
	var l []netip.AddrPort
	if p := d.peers[id]; p != nil {
		for a := range p.addr {
			l = append(l, netip.AddrPortFrom(a, p.port))
		}
	}
	return l
}

func (d *Disco) target(id string) *Target {
	d.mu.Lock()
	p := d.peers[id]
	d.mu.Unlock()
	if p == nil {
		return nil
	}
	return &Target{ID: id, Name: p.name, Type: p.typ, At: d.at(id)}
}

// list gives the devices in sight, for the screen.
func (d *Disco) list() []M {
	nets := d.e.env.Nets()
	d.mu.Lock()
	defer d.mu.Unlock()
	l := []M{}
	for _, p := range d.peers {
		k, best := "", 0
		for a := range p.addr {
			for _, n := range nets {
				if n.holds(a) && rank(n.Kind) > best {
					best, k = rank(n.Kind), n.Kind
				}
			}
		}
		l = append(l, M{"id": p.id, "name": p.name, "type": p.typ, "os": p.os, "kind": k, "trusted": d.e.Store.trusted(p.id), "waits": p.waits})
	}
	sort.Slice(l, func(a, b int) bool { return l[a].str("id") < l[b].str("id") })
	return l
}

func (d *Disco) listen() {
	b := make([]byte, 2048)
	for d.e.on.Load() {
		c, err := listenUDP(Port)
		if err != nil {
			time.Sleep(time.Second)
			continue
		}
		pc := ipv4.NewPacketConn(c)
		pc.SetMulticastTTL(1)
		d.mu.Lock()
		d.c, d.pc = c, pc
		d.mu.Unlock()
		for {
			n, from, err := c.ReadFromUDPAddrPort(b)
			if err != nil {
				if !d.e.on.Load() {
					return
				}
				if n == 0 && !isClosed(err) {
					// Windows reports an earlier refused answer here; it means nothing for this one.
					time.Sleep(10 * time.Millisecond)
					continue
				}
				break
			}
			var o M
			if json.Unmarshal(b[:n], &o) != nil || o.num("owl") != 1 {
				continue
			}
			a := from.Addr().Unmap()
			d.heard(o, a)
			if o.is("q") && o.str("id") != d.e.Me && !d.hidden() {
				r := d.card(false)
				d.e.mu.Lock()
				if d.e.calls[o.str("id")] {
					r["call"] = true
				}
				d.e.mu.Unlock()
				c.WriteToUDPAddrPort(toJSON(r), netip.AddrPortFrom(a, from.Port()))
			}
		}
		c.Close()
	}
}

func (d *Disco) heard(o M, a netip.Addr) {
	id := o.str("id")
	if len(id) != 32 || id == d.e.Me {
		return
	}
	d.mu.Lock()
	p := d.peers[id]
	fresh := p == nil
	if fresh {
		if len(d.peers) > 500 {
			d.mu.Unlock()
			return
		}
		p = &peer{id: id, addr: map[netip.Addr]time.Time{}}
		d.peers[id] = p
	}
	fresh = fresh || p.name != o.str("n") || p.waits != o.is("w") || p.addr[a].IsZero()
	p.waits = o.is("w")
	p.name, p.typ, p.os, p.port = o.str("n"), o.str("t"), o.str("o"), uint16(o.num("p"))
	p.addr[a] = time.Now()
	d.mu.Unlock()
	if o.is("call") {
		d.e.call(d.target(id))
	}
	if fresh {
		d.e.changed()
	}
}

func broadcast(n Net) netip.Addr {
	b := n.Addr.As4()
	for i := n.Bits; i < 32; i++ {
		b[i/8] |= 1 << (7 - i%8)
	}
	return netip.AddrFrom4(b)
}

func (d *Disco) shout() {
	joined := map[string]bool{}
	var last *ipv4.PacketConn
	for d.e.on.Load() {
		d.mu.Lock()
		c, pc := d.c, d.pc
		d.mu.Unlock()
		if c != nil {
			if pc != last {
				clear(joined)
				last = pc
			}
			b := toJSON(d.card(true))
			if d.hidden() {
				// A hidden device still asks who is there, but gives no name.
				b = toJSON(M{"owl": 1, "q": true})
			}
			g := net.UDPAddrFromAddrPort(netip.AddrPortFrom(group, Port))
			for _, n := range d.e.env.Nets() {
				k := n.Name + n.Addr.String()
				if !joined[k] && pc.JoinGroup(n.Iface, g) == nil {
					joined[k] = true
				}
				if pc.SetMulticastInterface(n.Iface) == nil {
					pc.WriteTo(b, nil, g)
				}
				c.WriteToUDPAddrPort(b, netip.AddrPortFrom(broadcast(n), Port))
			}
		}
		d.mu.Lock()
		gone := false
		for id, p := range d.peers {
			for a, t := range p.addr {
				if time.Since(t) > 9*time.Second {
					delete(p.addr, a)
				}
			}
			if len(p.addr) == 0 {
				delete(d.peers, id)
				gone = true
			}
		}
		w := 1500 * time.Millisecond
		if d.quiet {
			w = 5 * time.Second
		}
		d.mu.Unlock()
		if gone {
			d.e.changed()
		}
		select {
		case <-d.bell:
		case <-time.After(w):
		}
	}
}

// knock: some routers swallow calls to everyone. Then each address of a small network is tried in turn.
func (d *Disco) knock() {
	was := ""
	var last time.Time
	tries := 0
	for d.e.on.Load() {
		time.Sleep(time.Second)
		nets := d.e.env.Nets()
		d.keep(nets)
		k := ""
		for _, n := range nets {
			k += n.Name + n.Addr.String()
		}
		d.mu.Lock()
		every := 30 * time.Second
		if len(d.peers) == 0 {
			// At first often, for the one who has just opened it on both sides.
			every = 12 * time.Second
			if tries < 4 {
				every = 4 * time.Second
			}
		}
		quiet := d.quiet
		d.mu.Unlock()
		if quiet || k == was && time.Since(last) < every {
			continue
		}
		if k != was {
			tries = 0
			time.Sleep(2500 * time.Millisecond)
		}
		tries++
		was, last = k, time.Now()
		for _, n := range nets {
			b := n.Addr.As4()
			v := uint32(b[0])<<24 | uint32(b[1])<<16 | uint32(b[2])<<8 | uint32(b[3])
			at := func(v uint32) netip.Addr {
				return netip.AddrFrom4([4]byte{byte(v >> 24), byte(v >> 16), byte(v >> 8), byte(v)})
			}
			if n.Bits < 22 {
				d.ask(&n, at(v&^255|1), 500*time.Millisecond)
				continue
			}
			size := uint32(1) << (32 - n.Bits)
			base := v &^ (size - 1)
			var wg sync.WaitGroup
			gate := make(chan bool, 64)
			for h := uint32(1); h+1 < size; h++ {
				gate <- true
				wg.Add(1)
				go func() {
					d.ask(&n, at(base+h), 350*time.Millisecond)
					<-gate
					wg.Done()
				}()
			}
			wg.Wait()
		}
	}
}

// keep asks those in sight that have gone silent whether they are still there. On a network that swallows calls to everyone, nothing else would keep them in sight.
func (d *Disco) keep(nets []Net) {
	d.mu.Lock()
	var l []netip.Addr
	for _, p := range d.peers {
		for a, t := range p.addr {
			if time.Since(t) > 4*time.Second && len(l) < 32 {
				l = append(l, a)
			}
		}
	}
	d.mu.Unlock()
	for _, a := range l {
		var on *Net
		for i := range nets {
			if nets[i].holds(a) {
				on = &nets[i]
			}
		}
		go d.ask(on, a, 900*time.Millisecond)
	}
}

func (d *Disco) ask(n *Net, a netip.Addr, t time.Duration) bool {
	if n != nil && a == n.Addr {
		return false
	}
	c, err := d.e.dial(n, netip.AddrPortFrom(a, Port), t)
	if err != nil {
		return false
	}
	defer c.Close()
	c.SetDeadline(time.Now().Add(1500 * time.Millisecond))
	c.Write([]byte("OWL1P" + d.e.Me))
	h, err := readN(c, 2)
	if err != nil {
		return false
	}
	b, err := readN(c, min(4096, int(h[0])<<8|int(h[1])))
	var o M
	if err != nil || json.Unmarshal(b, &o) != nil || o.num("owl") != 1 || o.is("hidden") {
		return false
	}
	d.heard(o, a)
	return true
}
