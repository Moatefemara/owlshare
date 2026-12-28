package owl

import (
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/x509"
)

// Port is where devices listen, for connections and for calls to everyone.
const Port = 47800

// Pipes is the number of connections on each road.
var Pipes = 4

// Loud writes notes for tests; nothing of this reaches a screen.
var Loud = os.Getenv("LOUD") != ""

// Net is one local address.
type Net struct {
	Name, Kind string
	Addr       netip.Addr
	Bits       int
	Index      int
	Iface      *net.Interface
}

func (n Net) holds(a netip.Addr) bool { return netip.PrefixFrom(n.Addr, n.Bits).Contains(a) }

// The kinds of road.
const (
	Wifi, Direct, USB, Wire = "wifi", "direct", "usb", "wire"
)

// Env is what the engine needs from the machine.
type Env interface {
	Nets() []Net
	Data() string
	Save() string
	Free(dir string) int64
	MaxFile(dir string) int64
	Name() string
	Type() string
	OS() string
	Arrived(p []string)
	Extra(l *Link, m M)
	Changed()
}

// Target is a device to connect to.
type Target struct {
	ID, Name, Type string
	At             []netip.AddrPort
	Want, Token    string
}

// Engine finds devices, connects to them, and moves things over every road between them at once.
type Engine struct {
	env   Env
	Store *Store
	key   *ecdsa.PrivateKey
	pub   []byte
	Me    string
	Port  int
	ln    net.Listener
	disco *Disco
	Web   *Web
	on    atomic.Bool

	mu      sync.Mutex
	links   map[string]*Link
	byID    map[string]*Link
	last    map[string]*Target
	jobs    map[string]*Job
	order   []string
	tokens  map[string]time.Time
	dialing map[string]bool
	calls   map[string]bool
	pumping map[string]bool

	waiters sync.Map   // which devices said that they wait to receive
	saying  sync.Mutex // one word about waiting at a time
}

// New makes an engine; Start sets it going.
func New(env Env) (*Engine, error) {
	e := &Engine{env: env, Store: newStore(env.Data()), links: map[string]*Link{}, byID: map[string]*Link{}, last: map[string]*Target{}, jobs: map[string]*Job{},
		tokens: map[string]time.Time{}, dialing: map[string]bool{}, calls: map[string]bool{}, pumping: map[string]bool{}}
	kf := filepath.Join(env.Data(), "id.key")
	var o M
	if load(kf, &o) {
		if b, err := base64.StdEncoding.DecodeString(o.str("k")); err == nil {
			if k, err := x509.ParsePKCS8PrivateKey(b); err == nil {
				e.key, _ = k.(*ecdsa.PrivateKey)
			}
		}
	}
	if e.key == nil {
		k, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
		if err != nil {
			return nil, err
		}
		b, err := x509.MarshalPKCS8PrivateKey(k)
		if err != nil {
			return nil, err
		}
		e.key = k
		save(kf, M{"k": base64.StdEncoding.EncodeToString(b)})
	}
	var err error
	if e.pub, err = e.key.PublicKey.Bytes(); err != nil {
		return nil, err
	}
	e.Me = print16(e.pub)
	e.disco = newDisco(e)
	e.Web = &Web{e: e, batch: map[string]string{}}
	return e, nil
}

func (e *Engine) note(a ...any) {
	if Loud {
		fmt.Fprintln(os.Stderr, append([]any{e.env.Name() + ":"}, a...)...)
	}
}

func (e *Engine) changed() { e.env.Changed() }

// Start opens the door and starts looking around.
func (e *Engine) Start() error {
	var err error
	for p := Port; p < Port+10; p++ {
		if e.ln, err = net.Listen("tcp4", fmt.Sprintf("0.0.0.0:%d", p)); err == nil {
			e.Port = p
			break
		}
	}
	if err != nil {
		return err
	}
	e.on.Store(true)
	go e.accept()
	go e.tick()
	go e.flush()
	l, _ := filepath.Glob(filepath.Join(e.env.Data(), "resume", "*.json"))
	for _, f := range l {
		if r, err := revive(e, f); err == nil {
			e.put(r.Job)
		} else {
			e.note("revive", err)
			os.Remove(f)
			os.Remove(strings.TrimSuffix(f, ".json") + ".man")
		}
	}
	e.disco.start()
	return nil
}

// Close ends everything and remembers what was unfinished.
func (e *Engine) Close() {
	e.on.Store(false)
	e.disco.stop()
	if e.ln != nil {
		e.ln.Close()
	}
	for _, j := range e.all() {
		if j.recv != nil {
			j.mu.Lock()
			j.recv.jotDown(true)
			j.mu.Unlock()
		}
		j.closePipes()
	}
	e.mu.Lock()
	var l []*Link
	for _, x := range e.links {
		l = append(l, x)
	}
	e.mu.Unlock()
	for _, x := range l {
		x.drop()
	}
}

func (e *Engine) put(j *Job) {
	e.mu.Lock()
	if e.jobs[j.id] == nil {
		e.order = append(e.order, j.id)
	}
	e.jobs[j.id] = j
	e.mu.Unlock()
}

func (e *Engine) job(id string) *Job { e.mu.Lock(); defer e.mu.Unlock(); return e.jobs[id] }

func (e *Engine) remove(id string) {
	e.mu.Lock()
	delete(e.jobs, id)
	for i, x := range e.order {
		if x == id {
			e.order = append(e.order[:i:i], e.order[i+1:]...)
			break
		}
	}
	e.mu.Unlock()
}

func (e *Engine) all() []*Job {
	e.mu.Lock()
	defer e.mu.Unlock()
	var l []*Job
	for _, i := range e.order {
		if j := e.jobs[i]; j != nil {
			l = append(l, j)
		}
	}
	return l
}

// Active says whether anything is under way.
func (e *Engine) Active() bool {
	for _, j := range e.all() {
		if live(j.st()) {
			return true
		}
	}
	return false
}

// ---- who we are

// Name is the name others see.
func (e *Engine) Name() string {
	if n := e.Store.Get("name"); n != "" {
		return n
	}
	return e.env.Name()
}

func (e *Engine) nets() []M {
	a := []M{}
	for _, n := range e.env.Nets() {
		a = append(a, M{"a": n.Addr.String(), "l": n.Bits, "k": n.Kind})
	}
	return a
}

func (e *Engine) hello() M {
	return M{"n": e.Name(), "t": e.env.Type(), "o": e.env.OS(), "v": 1, "p": e.Port, "w": e.disco.waiting.Load(), "nets": e.nets()}
}

// Waiting says to everyone around, and to those already connected, whether this device waits to receive.
func (e *Engine) Waiting(on bool) {
	e.disco.waiting.Store(on)
	e.disco.hurry()
	go func() {
		// One at a time, each with how things stand by then: a word that is overtaken would be believed.
		e.saying.Lock()
		defer e.saying.Unlock()
		e.mu.Lock()
		var ll []*Link
		for _, l := range e.links {
			ll = append(ll, l)
		}
		e.mu.Unlock()
		for _, l := range ll {
			l.send(M{"t": "waits", "w": e.disco.waiting.Load()})
		}
	}()
	e.changed()
}

// setWaits notes whether a device waits to receive. Two devices can have two connections, so this is kept by device. True if that is news.
func (e *Engine) setWaits(id string, w bool) bool {
	was, _ := e.waiters.Swap(id, w)
	return was != nil && was.(bool) != w || was == nil && w
}

func (e *Engine) waits(id string) bool {
	w, _ := e.waiters.Load(id)
	return w != nil && w.(bool)
}

// Token makes a short-lived word for a code on screen: whoever scanned it stood in front of this device.
func (e *Engine) Token() string {
	t := hex.EncodeToString(random(8))
	e.mu.Lock()
	e.tokens[t] = time.Now()
	e.mu.Unlock()
	return t
}

func (e *Engine) tokenGood(t string) bool {
	e.mu.Lock()
	defer e.mu.Unlock()
	at, ok := e.tokens[t]
	return ok && time.Since(at) < 30*time.Minute
}

// ---- links

// Link is the control connection between two devices.
type Link struct {
	e          *Engine
	s          *Sec
	peer       string
	info       M
	sas        string
	verified   bool
	secret, id []byte
	dialed     bool
	up         atomic.Bool
	heard      atomic.Int64
	local, rem netip.AddrPort
	wmu        sync.Mutex
	wb         []byte
	nmu        sync.Mutex
	nets       []any
}

func ap(a net.Addr) netip.AddrPort {
	p, _ := netip.ParseAddrPort(a.String())
	return netip.AddrPortFrom(p.Addr().Unmap(), p.Port())
}

var magic = []byte("OWL1")

func (e *Engine) open(c net.Conn, dialer bool, want, token string) (*Link, error) {
	c.SetDeadline(time.Now().Add(8 * time.Second))
	eph, mine, err := ephemeral()
	if err != nil {
		return nil, err
	}
	mine = join(mine, random(32))
	var r, th []byte
	if dialer {
		// The dialer commits to its key first. That way nobody in the middle can pick keys until the short numbers match.
		commit := sha(mine)
		c.Write(join(magic, []byte{'C'}, commit))
		if r, err = readN(c, 97); err != nil {
			return nil, err
		}
		c.Write(mine)
		th = sha([]byte("OWLSHARE1"), commit, r, mine)
	} else {
		commit, err := readN(c, 32)
		if err != nil {
			return nil, err
		}
		c.Write(mine)
		if r, err = readN(c, 97); err != nil {
			return nil, err
		}
		if string(sha(r)) != string(commit) {
			return nil, errors.New("bad opening")
		}
		th = sha([]byte("OWLSHARE1"), commit, mine, r)
	}
	theirs, err := eph.Curve().NewPublicKey(r[:65])
	if err != nil {
		return nil, err
	}
	ss, err := eph.ECDH(theirs)
	if err != nil {
		return nil, err
	}
	prk := mac(th, ss)
	sk, rk := expand(prk, "c2s", 32), expand(prk, "s2c", 32)
	me, you := byte('C'), byte('S')
	if !dialer {
		sk, rk, me, you = rk, sk, you, me
	}
	l := &Link{e: e, s: newSec(c, sk, rk), dialed: dialer, secret: expand(prk, "session", 32), id: expand(prk, "link", 16), local: ap(c.LocalAddr()), rem: ap(c.RemoteAddr()), wb: room()}
	var v uint64
	for _, b := range expand(prk, "sas", 8) {
		v = v<<8 | uint64(b)
	}
	l.sas = fmt.Sprintf("%04d", v%10000)
	h := e.hello()
	sig, err := ecdsa.SignASN1(rand.Reader, e.key, sha(th, []byte{me}))
	if err != nil {
		return nil, err
	}
	h["k"], h["s"] = base64.StdEncoding.EncodeToString(e.pub), base64.StdEncoding.EncodeToString(sig)
	if token != "" {
		h["tok"] = token
	}
	if err := l.write(toJSON(h)); err != nil {
		return nil, err
	}
	b, err := l.s.recv()
	if err != nil {
		return nil, err
	}
	if json.Unmarshal(b, &l.info) != nil {
		return nil, errors.New("bad hello")
	}
	raw, err := base64.StdEncoding.DecodeString(l.info.str("k"))
	if err != nil {
		return nil, err
	}
	pk, err := pubKey(raw)
	if err != nil {
		return nil, err
	}
	if sig, err = base64.StdEncoding.DecodeString(l.info.str("s")); err != nil || !ecdsa.VerifyASN1(pk, sha(th, []byte{you}), sig) {
		return nil, errors.New("bad proof")
	}
	l.peer = print16(raw)
	if l.peer == e.Me {
		return nil, errors.New("that is me")
	}
	if want != "" && want != l.peer {
		return nil, errOther
	}
	l.nets = l.info.arr("nets")
	// A name heard on the network proves nothing; a code read off the other screen does.
	l.verified = want != "" && token != "" || l.info.str("tok") != "" && e.tokenGood(l.info.str("tok")) || e.Store.trusted(l.peer)
	c.SetDeadline(time.Time{})
	l.up.Store(true)
	l.heard.Store(time.Now().UnixNano())
	return l, nil
}

var errOther = errors.New("another device")

func (l *Link) write(b ...[]byte) error {
	l.wmu.Lock()
	defer l.wmu.Unlock()
	n := 0
	for _, x := range b {
		n += copy(l.wb[4+n:], x)
	}
	l.s.c.SetWriteDeadline(time.Now().Add(15 * time.Second))
	return l.s.send(l.wb, n)
}

const chunk = 200000

func (l *Link) send(m M) bool {
	if !l.up.Load() {
		return false
	}
	b := toJSON(m)
	var err error
	if len(b) < Rec {
		err = l.write(b)
	} else {
		for len(b) > 0 && err == nil {
			k := min(chunk, len(b))
			t := []byte{'j'}
			if k == len(b) {
				t[0] = 'J'
			}
			err = l.write(t, b[:k])
			b = b[k:]
		}
	}
	if err != nil {
		l.drop()
	}
	return err == nil
}

func (l *Link) sendList(id string, b []byte) bool {
	j, _ := hex.DecodeString(id)
	for len(b) > 0 {
		k := min(chunk, len(b))
		if l.write([]byte{'M'}, j, b[:k]) != nil {
			l.drop()
			return false
		}
		b = b[k:]
	}
	return true
}

func (l *Link) read() {
	defer l.drop()
	var part []byte
	for {
		b, err := l.s.recv()
		if err != nil {
			l.e.note("link", err)
			return
		}
		l.heard.Store(time.Now().UnixNano())
		if len(b) == 0 {
			continue
		}
		switch b[0] {
		case 'M':
			if len(b) < 17 {
				return
			}
			if j := l.e.job(hex.EncodeToString(b[1:17])); j != nil && j.recv != nil && j.peer == l.peer {
				j.recv.part(b[17:])
			}
			continue
		case 'j', 'J':
			part = append(part, b[1:]...)
			if len(part) > 256<<20 {
				return
			}
			if b[0] == 'j' {
				continue
			}
			b, part = part, nil
		}
		var m M
		if err := json.Unmarshal(b, &m); err != nil {
			l.e.note("link", err)
			return
		}
		l.e.message(l, m)
	}
}

func (l *Link) drop() {
	if l.up.Swap(false) {
		l.s.close()
		l.e.mu.Lock()
		if l.e.links[l.peer] == l {
			delete(l.e.links, l.peer)
			// Two calls may have met. The one that stays carries on.
			for _, x := range l.e.byID {
				if x.peer == l.peer && x.up.Load() {
					l.e.links[l.peer] = x
				}
			}
		}
		l.e.mu.Unlock()
		l.e.changed()
	}
}

func (l *Link) theirNets() []any { l.nmu.Lock(); defer l.nmu.Unlock(); return l.nets }

func (e *Engine) link(peer string) *Link {
	e.mu.Lock()
	defer e.mu.Unlock()
	if l := e.links[peer]; l != nil && l.up.Load() {
		return l
	}
	return nil
}

func (l *Link) port() uint16 {
	if p := l.info.num("p"); p > 0 && p < 65536 {
		return uint16(p)
	}
	return Port
}

func (e *Engine) linked(l *Link) {
	e.setWaits(l.peer, l.info.is("w"))
	t := &Target{ID: l.peer, Name: l.info.str("n"), Type: l.info.str("t"), Want: l.peer}
	if l.dialed {
		t.At = append(t.At, l.rem)
	} else {
		t.At = append(t.At, netip.AddrPortFrom(l.rem.Addr(), l.port()))
	}
	for _, x := range l.nets {
		if a, err := netip.ParseAddr(sub(x).str("a")); err == nil && netip.AddrPortFrom(a, l.port()) != t.At[0] {
			t.At = append(t.At, netip.AddrPortFrom(a, l.port()))
		}
	}
	e.mu.Lock()
	e.links[l.peer], e.byID[string(l.id)], e.last[l.peer] = l, l, t
	delete(e.calls, l.peer)
	e.mu.Unlock()
	e.Store.meet(l.peer, t.Name, t.Type)
	go l.read()
	e.changed()
}

func (e *Engine) accept() {
	for {
		c, err := e.ln.Accept()
		if err != nil {
			if !e.on.Load() || errors.Is(err, net.ErrClosed) {
				return
			}
			time.Sleep(100 * time.Millisecond)
			continue
		}
		go e.incoming(c)
	}
}

func (e *Engine) incoming(c net.Conn) {
	keep := false
	defer func() {
		if !keep {
			c.Close()
		}
	}()
	c.SetDeadline(time.Now().Add(8 * time.Second))
	h, err := readN(c, 5)
	if err != nil {
		return
	}
	if string(h[:4]) != "OWL1" {
		c.SetDeadline(time.Time{})
		keep = true
		e.Web.serve(c, h)
		return
	}
	switch h[4] {
	case 'C':
		l, err := e.open(c, false, "", "")
		if err != nil {
			e.note("in", err)
			return
		}
		keep = true
		e.linked(l)
	case 'P':
		a := e.disco.answer()
		who, err := readN(c, 32)
		if err != nil {
			return
		}
		e.mu.Lock()
		if e.calls[string(who)] {
			a["call"] = true
		}
		e.mu.Unlock()
		b := toJSON(a)
		c.Write(append([]byte{byte(len(b) >> 8), byte(len(b))}, b...))
	case 'D':
		keep = e.pipeIn(c)
	}
}

func unhex(s string) []byte {
	b, _ := hex.DecodeString(s)
	return b
}

func (e *Engine) pipeIn(c net.Conn) bool {
	r, err := readN(c, 80)
	if err != nil {
		return false
	}
	e.mu.Lock()
	l := e.byID[string(r[:16])]
	e.mu.Unlock()
	n := r[16:48]
	if l == nil || string(mac(l.secret, []byte("data"), n)) != string(r[48:]) {
		return false
	}
	mine := random(32)
	c.Write(join(mine, mac(l.secret, []byte("back"), unhex(e.Me), n, mine)))
	prk := mac(join(n, mine), l.secret)
	s := newSec(c, expand(prk, "d s2c", 32), expand(prk, "d c2s", 32))
	b, err := s.recv()
	var o M
	if err != nil || json.Unmarshal(b, &o) != nil {
		return false
	}
	j := e.job(o.str("id"))
	if j == nil || j.peer != l.peer || j.out == o.is("out") {
		return false
	}
	return e.begin(j, s, o.str("k"))
}

func (e *Engine) begin(j *Job, s *Sec, kind string) bool {
	s.c.SetDeadline(time.Time{})
	p := &pipe{s: s, kind: kind, local: ap(s.c.LocalAddr()).Addr().String(), remote: ap(s.c.RemoteAddr()).Addr().String()}
	if !j.attach(p) {
		return false
	}
	go j.run(p)
	return true
}

func (e *Engine) dial(via *Net, to netip.AddrPort, d time.Duration) (net.Conn, error) {
	n := net.Dialer{Timeout: d, KeepAlive: 10 * time.Second}
	if via != nil {
		n.LocalAddr = net.TCPAddrFromAddrPort(netip.AddrPortFrom(via.Addr, 0))
	}
	return n.Dial("tcp4", to.String())
}

func (e *Engine) pipeOut(j *Job, l *Link, via *Net, to netip.AddrPort, kind string) bool {
	c, err := e.dial(via, to, 2500*time.Millisecond)
	if err != nil {
		e.note("pipe", to, err)
		return false
	}
	ok := false
	defer func() {
		if !ok {
			c.Close()
		}
	}()
	c.SetDeadline(time.Now().Add(8 * time.Second))
	n := random(32)
	c.Write(join(magic, []byte{'D'}, l.id, n, mac(l.secret, []byte("data"), n)))
	r, err := readN(c, 64)
	// It says who answers: behind some routers an address leads back to this very device.
	if err != nil || string(r[32:]) != string(mac(l.secret, []byte("back"), unhex(l.peer), n, r[:32])) {
		return false
	}
	prk := mac(join(n, r[:32]), l.secret)
	s := newSec(c, expand(prk, "d c2s", 32), expand(prk, "d s2c", 32))
	b := room()
	if s.send(b, copy(b[4:], toJSON(M{"id": j.id, "out": j.out, "k": kind}))) != nil {
		return false
	}
	ok = e.begin(j, s, kind)
	return ok
}

func rank(k string) int {
	switch k {
	case Wire:
		return 4
	case USB:
		return 3
	case Direct:
		return 2
	}
	return 1
}

func kindOf(a, b string) string {
	switch {
	case a == Direct || b == Direct:
		return Direct
	case a == USB || b == USB:
		return USB
	case a == b:
		return a
	}
	return Wifi
}

func (e *Engine) via(a netip.Addr) *Net {
	var best *Net
	for _, n := range e.env.Nets() {
		if n.holds(a) && n.Addr != a && (best == nil || rank(n.Kind) > rank(best.Kind)) {
			x := n
			best = &x
		}
	}
	return best
}

// connect reaches a device by every address it has at once; the first to answer wins.
func (e *Engine) connect(t *Target) (*Link, string) {
	if l := e.link(t.ID); t.ID != "" && l != nil {
		return l, ""
	}
	at := append([]netip.AddrPort{}, t.At...)
	have := map[netip.AddrPort]bool{}
	for _, a := range at {
		have[a] = true
	}
	for _, a := range e.disco.at(t.ID) {
		if !have[a] {
			at = append(at, a)
		}
	}
	want := t.Want
	if want == "" {
		want = t.ID
	}
	type res struct {
		l   *Link
		err error
	}
	ch := make(chan res, len(at))
	for _, a := range at {
		go func() {
			c, err := e.dial(e.via(a.Addr()), a, 3500*time.Millisecond)
			if err != nil {
				ch <- res{nil, err}
				return
			}
			l, err := e.open(c, true, want, t.Token)
			if err != nil {
				e.note("dial", a, err)
				c.Close()
			}
			ch <- res{l, err}
		}()
	}
	why := "reach"
	for i := range at {
		r := <-ch
		if r.l == nil {
			if errors.Is(r.err, errOther) {
				why = "other"
			}
			continue
		}
		go func() {
			for range len(at) - i - 1 {
				if x := <-ch; x.l != nil {
					x.l.s.close()
				}
			}
		}()
		e.linked(r.l)
		return r.l, ""
	}
	if t.ID == "" {
		return nil, why
	}
	// Its firewall may keep us out while letting it call us: ask it to.
	e.mu.Lock()
	e.calls[t.ID] = true
	e.mu.Unlock()
	e.disco.hurry()
	for end := time.Now().Add(5 * time.Second); time.Now().Before(end); time.Sleep(100 * time.Millisecond) {
		if l := e.link(t.ID); l != nil {
			return l, ""
		}
	}
	e.mu.Lock()
	delete(e.calls, t.ID)
	e.mu.Unlock()
	return nil, why
}

func (e *Engine) call(t *Target) {
	e.mu.Lock()
	busy := e.dialing[t.ID]
	e.dialing[t.ID] = true
	e.mu.Unlock()
	if busy {
		return
	}
	go func() {
		if e.link(t.ID) == nil {
			e.connect(t)
		}
		e.mu.Lock()
		delete(e.dialing, t.ID)
		e.mu.Unlock()
	}()
}

// ---- roads

type way struct {
	via  *Net
	to   netip.AddrPort
	kind string
	rank int
	key  string
}

// ways lists every separate road to the other device, best first: a cable, a direct link and the shared network can all carry at once.
func (e *Engine) ways(l *Link) []way {
	var w []way
	for _, n := range e.env.Nets() {
		for _, x := range l.theirNets() {
			o := sub(x)
			a, err := netip.ParseAddr(o.str("a"))
			if err != nil || !n.holds(a) || n.Addr == a {
				continue
			}
			v := n
			w = append(w, way{&v, netip.AddrPortFrom(a, l.port()), kindOf(n.Kind, o.str("k")), rank(n.Kind) + rank(o.str("k")), ""})
		}
	}
	sort.SliceStable(w, func(a, b int) bool { return w[a].rank > w[b].rank })
	var r []way
	used := map[string]bool{}
	direct := false
	for _, y := range w {
		a, b := "l"+y.via.Addr.String(), "r"+y.to.String()
		// The direct link and the shared Wi-Fi use the same radio: together they only slow each other down.
		if used[a] || used[b] || y.kind == Wifi && direct {
			continue
		}
		direct = direct || y.kind == Direct
		used[a], used[b] = true, true
		y.key = y.via.Addr.String() + ">" + y.to.Addr().String()
		r = append(r, y)
	}
	if r == nil {
		// No shared network that either knows of, yet they are talking.
		r = append(r, talking(l))
	}
	return r
}

// talking is the road that the two already talk over.
func talking(l *Link) way {
	to := l.rem
	if !l.dialed {
		to = netip.AddrPortFrom(l.rem.Addr(), l.port())
	}
	return way{nil, to, Wifi, 0, "link>" + to.Addr().String()}
}

// pump keeps a transfer's roads open for as long as it lives.
func (e *Engine) pump(j *Job) {
	e.mu.Lock()
	on := e.pumping[j.id]
	e.pumping[j.id] = true
	e.mu.Unlock()
	if on {
		return
	}
	go func() {
		e.pumpLoop(j)
		e.mu.Lock()
		delete(e.pumping, j.id)
		e.mu.Unlock()
		if j.send != nil {
			j.send.shutFiles()
		}
	}()
}

func (e *Engine) pumpLoop(j *Job) {
	var mu sync.Mutex
	later := map[string]time.Time{}
	coming := map[string]int{}
	was := e.link(j.peer)
	var down time.Time
	var lastCall time.Time
	for ; e.on.Load(); time.Sleep(250 * time.Millisecond) {
		st := j.st()
		if st != Run && st != Lost && st != Pause && st != End && (st != Ask || !j.out) {
			return
		}
		l := e.link(j.peer)
		if l == nil {
			if down.IsZero() {
				down = time.Now()
			}
			e.stalled(j, 1500*time.Millisecond)
			if len(j.roads()) == 0 && time.Since(down) > 700*time.Millisecond {
				j.become(Lost, "", Run)
			}
			e.mu.Lock()
			t := e.last[j.peer]
			e.mu.Unlock()
			if t != nil && time.Since(lastCall) > 1200*time.Millisecond {
				lastCall = time.Now()
				e.call(t)
			}
			if time.Since(down) > 10*time.Minute && st != Pause {
				if j.recv != nil {
					j.mu.Lock()
					j.recv.jotDown(true)
					j.mu.Unlock()
					j.set(Held, "lost")
				} else {
					j.set(Fail, "lost")
				}
				return
			}
			continue
		}
		down = time.Time{}
		if l != was {
			was = l
			if j.out {
				if st == End {
					l.send(M{"t": "fin", "id": j.id, "failed": []any{}})
				} else {
					l.send(M{"t": "resume", "id": j.id})
				}
			}
		}
		if st == Run {
			e.stalled(j, 9*time.Second)
		}
		if j.recv != nil && (st == Lost || st == Run) {
			// The word to go on can be lost with the road it was on.
			wait := 4 * time.Second
			if st == Run {
				wait = 8 * time.Second
			}
			j.mu.Lock()
			due := !j.recv.asked.IsZero() && time.Since(j.recv.asked) > wait && len(j.pipes) == 0
			if due {
				j.recv.asked = time.Now()
			}
			j.mu.Unlock()
			if due {
				l.send(M{"t": "again", "id": j.id})
			}
		}
		if !j.out || st != Run {
			continue
		}
		have := map[string]int{}
		total := 0
		direct := false
		roads := j.roads()
		for _, p := range roads {
			have[p.local+">"+p.remote]++
			total++
			direct = direct || p.kind == Direct
		}
		if direct {
			for _, p := range roads {
				if p.kind == Wifi {
					p.s.close()
				}
			}
		}
		ws := e.ways(l)
		// Two networks can look alike and not be the same one. When every road by address has failed, take the one they talk over.
		lost := ws[0].via != nil
		mu.Lock()
		for _, w := range ws {
			lost = lost && have[w.key] == 0 && !later[w.key].IsZero()
		}
		mu.Unlock()
		if lost {
			ws = append(ws, talking(l))
		}
		for _, w := range ws {
			if direct && w.kind == Wifi {
				continue
			}
			n := total
			if w.via != nil {
				n = have[w.key]
			}
			mu.Lock()
			n += coming[w.key]
			wait := time.Now().Before(later[w.key])
			miss := Pipes - n
			if miss > 0 && !wait {
				coming[w.key] += miss
			}
			mu.Unlock()
			if miss <= 0 || wait {
				continue
			}
			for range miss {
				go func() {
					ok := e.pipeOut(j, l, w.via, w.to, w.kind)
					mu.Lock()
					coming[w.key]--
					first := false
					if !ok && j.st() == Run {
						first = time.Now().After(later[w.key])
						later[w.key] = time.Now().Add(4 * time.Second)
					}
					mu.Unlock()
					if first {
						// It may be let through the other way round.
						a := ""
						if w.via != nil {
							a = w.via.Addr.String()
						}
						l.send(M{"t": "dial", "id": j.id, "n": miss, "k": w.kind, "a": a, "p": e.Port})
					}
				}()
			}
		}
	}
}

// stalled lets go of connections over which nothing has moved for a while, or whose network is gone.
func (e *Engine) stalled(j *Job, d time.Duration) {
	var nets []Net
	for _, p := range j.roads() {
		p.m.mu.Lock()
		t := p.m.total
		p.m.mu.Unlock()
		if t != p.lastSum || p.lastAt.IsZero() {
			p.lastSum, p.lastAt = t, time.Now()
			continue
		}
		still := time.Since(p.lastAt)
		if still > d {
			p.s.close()
			continue
		}
		if still < 700*time.Millisecond {
			continue
		}
		if nets == nil {
			nets = e.env.Nets()
		}
		here := strings.HasPrefix(p.local, "127.")
		for _, n := range nets {
			here = here || n.Addr.String() == p.local
		}
		if !here {
			p.s.close()
		}
	}
}

func (e *Engine) dialBack(j *Job, l *Link, o M) {
	to := netip.AddrPortFrom(l.rem.Addr(), uint16(o.num("p")))
	if a := o.str("a"); a != "" {
		x, err := netip.ParseAddr(a)
		if err != nil {
			return
		}
		to = netip.AddrPortFrom(x, uint16(o.num("p")))
	} else if l.dialed {
		to = l.rem
	}
	for range min(8, o.num("n")) {
		go e.pipeOut(j, l, e.via(to.Addr()), to, o.str("k"))
	}
}

// ---- words between devices

func (e *Engine) message(l *Link, o M) {
	t, id := o.str("t"), o.str("id")
	switch t {
	case "ping":
		return
	case "waits":
		if e.setWaits(l.peer, o.is("w")) {
			e.changed()
		}
		return
	case "nets":
		l.nmu.Lock()
		l.nets = o.arr("l")
		l.nmu.Unlock()
		return
	case "offer":
		e.offered(l, o)
		return
	}
	j := e.job(id)
	if j != nil && j.peer != l.peer {
		return
	}
	if t == "resume" {
		if j != nil && j.recv != nil && j.recv.listed {
			j.mu.Lock()
			st, why := j.state, j.why
			j.mu.Unlock()
			switch {
			case st == Run || st == Lost || st == Pause || st == Held && (why == "lost" || why == "restart" || why == "away"):
				j.recv.accept(l)
			case st == Held:
				l.send(M{"t": "hold", "id": id, "why": why})
			case st == Stop:
				l.send(M{"t": "cancel", "id": id})
			}
		} else {
			l.send(M{"t": "resume-no", "id": id})
		}
		return
	}
	if j == nil {
		if !strings.Contains(" cancel ack fin fin-ok accept reject listed hold pause dial resume-no again ", " "+t+" ") {
			e.env.Extra(l, o)
		}
		return
	}
	if s := j.send; s != nil {
		switch t {
		case "accept":
			s.onAccept(o)
		case "ack":
			s.onAck(o)
		case "reject":
			if w := o.str("why"); w == "user" || w == "" {
				s.set(No, "user")
			} else {
				s.set(Fail, w)
			}
		case "fin-ok":
			if st := s.st(); st == End || st == Lost {
				s.onFinished(o)
			}
		case "resume-no":
			if live(s.st()) {
				go s.offer(l)
			}
		case "hold":
			if live(s.st()) {
				s.set(Held, o.str("why"))
				s.closePipes()
			}
		case "again":
			if st := s.st(); st == Held || live(st) {
				s.set(Lost, "")
				l.send(M{"t": "resume", "id": id})
			}
		case "cancel":
			if st := s.st(); st == Held || live(st) {
				s.set(Stop, "peer")
			}
		case "pause":
			e.hold(j, o.is("on"), false)
		case "dial":
			e.dialBack(j, l, o)
		}
		return
	}
	r := j.recv
	switch t {
	case "listed":
		go r.onListed(l)
	case "fin":
		go e.fin(r, l, o)
	case "cancel":
		if st := r.st(); st == Held || live(st) {
			go e.cut(r, "peer")
		}
	case "pause":
		e.hold(j, o.is("on"), false)
	case "dial":
		e.dialBack(j, l, o)
	}
}

func (e *Engine) offered(l *Link, o M) {
	id := o.str("id")
	if len(id) != 32 {
		return
	}
	old := e.job(id)
	if old != nil && (old.peer != l.peer || old.out) {
		return
	}
	if old != nil {
		if st := old.st(); st == Done || st == Stop {
			return
		}
	}
	asking := 0
	for _, j := range e.all() {
		if st := j.st(); !j.out && j.peer == l.peer && (st == Ask || st == Scan) {
			asking++
		}
	}
	// Whoever keeps asking gets one place in the line, not a hundred.
	if asking >= 20 {
		l.send(M{"t": "reject", "id": id, "why": "busy"})
		return
	}
	r := newRecv(e, id)
	r.peer, r.pn, r.pt, r.sas, r.verified = l.peer, l.info.str("n"), l.info.str("t"), l.sas, l.verified
	r.title, r.digest, r.bytes, r.files, r.dirs, r.tops, r.roots = o.str("title"), o.str("digest"), o.num("bytes"), o.num("files"), o.num("dirs"), o.arr("top"), o.num("roots")
	if t, ok := o["text"].(string); ok {
		r.text, r.state = &t, Ask
		e.put(r.Job)
		if e.Store.trusted(l.peer) {
			e.Yes(id)
		}
		e.changed()
		return
	}
	if old != nil && live(old.st()) {
		r.state = Lost
	}
	// The same things from the same device, left unfinished: carry on with those.
	for _, j := range e.all() {
		if j.recv == nil || j.peer != l.peer {
			continue
		}
		st := j.st()
		if j != old && j.recv.digest == r.digest && (st == End || live(st) && len(j.roads()) > 0 && j.m.speed() > 0) {
			// Sent twice at once, on purpose: each goes its own way.
			r.alone = true
			continue
		}
		if j == old || j.recv.digest == r.digest && (st == Held || live(st) && st != Ask) {
			j.closePipes()
			j.become(Held, "", Run, Lost, Pause)
			j.mu.Lock()
			j.recv.jotDown(true)
			j.mu.Unlock()
			j.closePipes()
			j.recv.closeFiles()
			e.remove(j.id)
		}
	}
	e.put(r.Job)
	e.changed()
}

func (e *Engine) fin(r *Recv, l *Link, o M) {
	switch r.st() {
	case Done:
		l.send(M{"t": "fin-ok", "id": r.id, "failed": []any{}})
		return
	case Run, Pause, Lost:
	default:
		return
	}
	r.mu.Lock()
	short := r.done < r.bytes
	r.mu.Unlock()
	if short {
		r.accept(l)
		return
	}
	if !r.become(End, "", Run, Pause, Lost) {
		return
	}
	r.finish(o.arr("failed"), false)
	mine := []any{}
	r.mu.Lock()
	for _, x := range r.failed {
		if sub(x).str("w") == "write" {
			mine = append(mine, x)
		}
	}
	r.mu.Unlock()
	r.set(Done, "")
	if !l.up.Load() {
		l = e.link(r.peer)
	}
	if l != nil {
		l.send(M{"t": "fin-ok", "id": r.id, "failed": mine})
	}
}

func (e *Engine) cut(r *Recv, why string) {
	r.mu.Lock()
	st := r.state
	if st == Stop || st == Done || st == No || st == End {
		r.mu.Unlock()
		return
	}
	r.state = End
	r.mu.Unlock()
	r.closePipes()
	if st != Ask && st != Scan {
		r.finish(nil, true)
	}
	r.set(Stop, why)
}

func (e *Engine) hold(j *Job, on, tell bool) {
	if on {
		if !j.become(Pause, "", Run) {
			return
		}
	} else {
		if j.st() == Pause {
			j.m.still()
		}
		if !j.become(Run, "", Pause) {
			return
		}
	}
	if l := e.link(j.peer); tell && l != nil {
		l.send(M{"t": "pause", "id": j.id, "on": on})
	}
}

// ---- what the person asks for

// Send offers things, or a text, to a device.
func (e *Engine) Send(to *Target, what []Item, text *string) string {
	var src *Source
	if text == nil {
		src = &Source{items: what}
	}
	s := newSend(e, to, src, text)
	e.put(s.Job)
	go s.prepare()
	e.changed()
	return s.id
}

// Yes accepts an offer.
func (e *Engine) Yes(id string) {
	j := e.job(id)
	if j == nil || j.recv == nil || j.st() != Ask {
		return
	}
	if j.text != nil {
		j.set(Done, "")
		if l := e.link(j.peer); l != nil {
			l.send(M{"t": "accept", "id": id})
		}
		return
	}
	go j.recv.accept(nil)
}

// No refuses an offer.
func (e *Engine) No(id string) {
	j := e.job(id)
	if j == nil || j.recv == nil {
		return
	}
	if st := j.st(); st != Ask && st != Scan {
		return
	}
	if l := e.link(j.peer); l != nil {
		l.send(M{"t": "reject", "id": id, "why": "user"})
	}
	j.set(No, "")
}

// Cancel stops a transfer.
func (e *Engine) Cancel(id string) {
	j := e.job(id)
	if j == nil {
		return
	}
	if st := j.st(); st != Held && !live(st) {
		return
	}
	if l := e.link(j.peer); l != nil {
		l.send(M{"t": "cancel", "id": id})
	}
	if j.recv != nil {
		go e.cut(j.recv, "me")
	} else {
		j.set(Stop, "me")
	}
}

// Hold pauses a transfer or lets it go on.
func (e *Engine) Hold(id string, on bool) {
	if j := e.job(id); j != nil {
		e.hold(j, on, true)
	}
}

// Again goes on with a transfer that stopped.
func (e *Engine) Again(id string) {
	j := e.job(id)
	if j == nil {
		return
	}
	st := j.st()
	e.mu.Lock()
	t := e.last[j.peer]
	e.mu.Unlock()
	if j.send != nil && !live(st) && st != Done {
		if t == nil {
			t = j.send.to
		}
		e.remove(id)
		e.Store.unlog(id, false)
		var it []Item
		if j.send.src != nil {
			it = j.send.src.items
		}
		c := *t
		e.Send(&c, it, j.text)
	} else if j.recv != nil && st == Held {
		go func() {
			if t == nil {
				t = &Target{ID: j.peer, Want: j.peer}
			}
			l, _ := e.connect(t)
			if l == nil {
				j.mu.Lock()
				j.why = "away"
				j.mu.Unlock()
			} else if j.recv.Problem() == "" {
				// Ready first, asking after: the answer can be here before the next line runs, and must not find this one still held.
				j.mu.Lock()
				j.recv.asked = time.Now()
				j.mu.Unlock()
				j.set(Lost, "")
				l.send(M{"t": "again", "id": id})
				e.pump(j)
			}
			e.changed()
		}()
	}
}

// Drop removes a finished transfer from the list.
func (e *Engine) Drop(id string) {
	if j := e.job(id); j != nil {
		if st := j.st(); st == Held {
			e.Cancel(id)
			return
		} else if live(st) {
			return
		}
	}
	e.remove(id)
	e.Store.unlog(id, false)
	e.changed()
}

func (e *Engine) finished(j *Job) {
	if j.st() == No && !j.out {
		e.remove(j.id)
		return
	}
	o := j.json()
	delete(o, "ways")
	delete(o, "speed")
	if j.send != nil && j.send.src != nil && o.str("state") != Done {
		o["items"] = j.send.src.items[:min(500, len(j.send.src.items))]
	}
	e.Store.log(o)
}

// ---- the clock

func (e *Engine) flush() {
	for e.on.Load() {
		any := false
		for _, j := range e.all() {
			if j.recv != nil {
				if st := j.st(); st == Run || st == Lost || st == Pause {
					any = true
					j.recv.flush()
				}
			}
		}
		if any {
			time.Sleep(30 * time.Millisecond)
		} else {
			time.Sleep(200 * time.Millisecond)
		}
	}
}

func (e *Engine) tick() {
	nets := ""
	for n := 1; e.on.Load(); n++ {
		time.Sleep(250 * time.Millisecond)
		any := false
		for _, j := range e.all() {
			if !live(j.st()) {
				continue
			}
			any = true
			j.m.tick()
			for _, p := range j.roads() {
				p.m.tick()
			}
			if j.recv != nil {
				j.mu.Lock()
				j.recv.jotDown(false)
				j.mu.Unlock()
			}
		}
		if n%8 == 0 {
			e.mu.Lock()
			var ll []*Link
			for k, l := range e.byID {
				if l.up.Load() {
					ll = append(ll, l)
				} else {
					delete(e.byID, k)
				}
			}
			e.mu.Unlock()
			m := M{"t": "ping"}
			if len(ll) > 0 {
				a := e.nets()
				if s := string(toJSON(a)); s != nets {
					nets = s
					m = M{"t": "nets", "l": a}
				}
			} else {
				nets = ""
			}
			for _, l := range ll {
				if time.Since(time.Unix(0, l.heard.Load())) > 6*time.Second {
					e.note("silent link")
					l.drop()
				} else {
					go l.send(m)
				}
			}
		}
		if any {
			e.changed()
		}
	}
}
