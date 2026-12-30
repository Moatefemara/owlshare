package owl

import (
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"net/netip"
	"os"
	"path/filepath"
	"regexp"
	"runtime"
	"sort"
	"strings"
	"sync"
	"time"

	"golang.org/x/text/collate"
	"golang.org/x/text/language"
)

// Host is what only the machine itself can do.
type Host interface {
	// Do handles words the shared part doesn't know.
	Do(word string, a M) (any, error)
	// State adds what the machine knows to the picture.
	State(s M)
	// Raise opens a direct link others can join, and waits until it stands.
	Raise() (Spot, error)
	Join(ssid, pass string) error
	Lower()
	Storage
}

// Spot is a direct link that stands.
type Spot struct{ SSID, Pass, IP, Code string }

// Told is a refusal with a reason that the screen can explain.
type Told string

func (t Told) Error() string { return string(t) }

type thing struct {
	Item
	id, size int64
	files    int
	dir      bool
	counting bool
	kind     string
}

// App is what the screens talk to.
type App struct {
	E    *Engine
	h    Host
	Find *Finder
	Ver  string
	mu   sync.Mutex
	box  []*thing
	next int64

	direct, why, busy string
	spot              Spot
}

// NewApp puts the app on an engine.
func NewApp(e *Engine, h Host) *App { return &App{E: e, h: h, Find: NewFinder(h), direct: "off"} }

func (a *App) change(f func()) { a.mu.Lock(); f(); a.mu.Unlock(); a.E.changed() }

// State is one picture of how everything stands.
func (a *App) State() M {
	e := a.E
	save := e.env.Save()
	nets, peers, jobs, past, known, items := []M{}, []M{}, []M{}, []M{}, []M{}, []M{}
	for _, n := range e.env.Nets() {
		nets = append(nets, M{"k": n.Kind, "a": n.Addr.String()})
	}
	seen := map[string]bool{}
	for _, p := range e.disco.list() {
		id := p.str("id")
		seen[id] = true
		l := e.link(id)
		p["on"] = l != nil
		p["waits"] = e.waits(id)
		peers = append(peers, p)
	}
	e.mu.Lock()
	var more []*Target
	for id, t := range e.last {
		if l := e.links[id]; l != nil && l.up.Load() && !seen[id] {
			more = append(more, t)
		}
	}
	e.mu.Unlock()
	// Someone we are talking to stays in sight even where calls to everyone don't get through.
	for _, t := range more {
		peers = append(peers, M{"id": t.ID, "name": t.Name, "type": t.Type, "kind": "", "trusted": e.Store.trusted(t.ID), "on": true, "waits": e.waits(t.ID)})
	}
	live := map[string]bool{}
	for _, j := range e.all() {
		live[j.id] = true
		jobs = append([]M{j.json()}, jobs...)
	}
	for _, p := range e.Store.past() {
		if !live[p.str("id")] {
			past = append(past, p)
		}
	}
	e.Store.mu.Lock()
	set := M{}
	for k, v := range e.Store.Set {
		set[k] = v
	}
	for id, k := range e.Store.Known {
		if k.OK {
			known = append(known, M{"id": id, "name": k.N, "type": k.T})
		}
	}
	e.Store.mu.Unlock()
	sort.Slice(known, func(x, y int) bool { return known[x].str("id") < known[y].str("id") })
	a.mu.Lock()
	var bytes int64
	files, counting := 0, false
	for _, t := range a.box {
		bytes += t.size
		files += t.files
		counting = counting || t.counting
		if len(items) < 300 {
			items = append(items, M{"i": t.id, "name": t.name(), "dir": t.dir, "size": t.size, "files": t.files, "kind": t.kind, "key": "f:" + t.Path})
		}
	}
	d := M{"state": a.direct, "why": a.why}
	if a.direct == "on" {
		d["ssid"], d["pass"], d["ip"], d["code"] = a.spot.SSID, a.spot.Pass, a.spot.IP, a.spot.Code
	}
	s := M{"me": M{"name": e.Name(), "id": e.Me, "type": e.env.Type(), "os": e.env.OS(), "save": save, "free": e.env.Free(save), "port": e.Port, "ver": a.Ver},
		"nets": nets, "peers": peers, "jobs": jobs, "past": past, "known": known, "set": set, "direct": d, "busy": a.busy, "waiting": e.disco.waiting.Load(),
		"basket": M{"items": items, "n": len(a.box), "bytes": bytes, "files": files, "counting": counting}, "perm": M{"files": "yes", "near": "yes"}, "roots": []M{}, "can": M{}}
	a.mu.Unlock()
	w := e.Web
	w.mu.Lock()
	o := M{"on": w.key != "", "app": w.app, "sent": w.sent.Load(), "got": w.got.Load(), "took": w.took.Load(), "apps": w.apps.Load(), "live": time.Now().UnixMilli()-w.seen.Load() < 5000, "files": 0, "bytes": 0}
	if w.src != nil {
		o["files"], o["bytes"] = w.src.m.files, w.src.m.bytes
	}
	w.mu.Unlock()
	s["web"] = o
	a.h.State(s)
	return s
}

// Call does what a screen asks for and answers in JSON.
func (a *App) Call(word string, args []byte) []byte {
	m := M{}
	if len(args) > 0 && json.Unmarshal(args, &m) != nil {
		return toJSON(M{"ok": false, "why": "error"})
	}
	v, err := a.do(word, m)
	if err != nil {
		a.E.note(word, err)
		var t Told
		if errors.As(err, &t) {
			return toJSON(M{"ok": false, "why": string(t)})
		}
		return toJSON(M{"ok": false, "why": "error"})
	}
	return toJSON(M{"ok": true, "v": v})
}

func (a *App) do(word string, m M) (any, error) {
	e, id := a.E, m.str("id")
	switch word {
	case "state":
		return a.State(), nil
	case "add":
		for _, k := range append(m.arr("keys"), m.arr("paths")...) {
			if s, ok := k.(string); ok {
				a.Add(Item{Path: strings.TrimPrefix(s, "f:")})
			}
		}
	case "find":
		return a.Find.Find(m, a.have()), nil
	case "add-all":
		have := a.have()
		for _, x := range a.Find.all(m) {
			if p := x.path(); !have[p] {
				a.put(Item{Path: p}, true)
			}
		}
		e.changed()
	case "drop-all":
		out := map[string]bool{}
		for _, x := range a.Find.all(m) {
			out[x.path()] = true
		}
		a.change(func() {
			var l []*thing
			for _, t := range a.box {
				if !out[t.Path] {
					l = append(l, t)
				}
			}
			a.box = l
		})
	case "drop-key", "take-out":
		a.change(func() {
			for i, t := range a.box {
				if word == "drop-key" && "f:"+t.Path == m.str("key") || word == "take-out" && t.id == m.num("i") {
					a.box = append(a.box[:i:i], a.box[i+1:]...)
					break
				}
			}
		})
	case "empty":
		a.change(func() { a.box = nil })
	case "send":
		return a.send(m)
	case "text":
		t := m.str("text")
		if strings.TrimSpace(t) == "" {
			return nil, Told("nothing")
		}
		for _, x := range m.arr("to") {
			g := a.target(x.(string))
			if g == nil {
				return nil, Told("away")
			}
			e.Send(g, nil, &t)
		}
	case "yes":
		if j := e.job(id); j != nil && m.is("always") {
			e.Store.Trust(j.peer, true)
		}
		e.Yes(id)
	case "no":
		e.No(id)
	case "stop":
		e.Cancel(id)
	case "pause":
		e.Hold(id, m.is("on"))
	case "again":
		return nil, a.again(id)
	case "forget-job":
		e.Drop(id)
	case "forget-past":
		for _, j := range e.all() {
			if st := j.st(); !live(st) && st != Held {
				e.Drop(j.id)
			}
		}
		e.Store.unlog("", true)
		e.changed()
	case "ls":
		return a.ls(m.str("path"))
	case "card":
		return a.card(), nil
	case "scan":
		return a.scan(m.str("text"))
	case "dial":
		return a.dial(m.str("at"))
	case "direct":
		if m.is("on") {
			a.raise()
		} else {
			a.lower()
		}
	case "join":
		return a.join(m.str("code"), m.str("ssid"), m.str("pass"))
	case "web":
		a.mu.Lock()
		var it []Item
		for _, t := range a.box {
			it = append(it, t.Item)
		}
		a.mu.Unlock()
		k, err := e.Web.Open(it, m.str("text"))
		if err != nil {
			return nil, err
		}
		u := []string{}
		for _, x := range a.addresses() {
			u = append(u, "http://"+x+"/s/"+k+"/")
		}
		return u, nil
	case "web-off":
		e.Web.Shut()
	case "app":
		e.Web.apps.Store(0)
		e.Web.App(m.is("on"))
		return a.addresses(), nil
	case "set":
		e.Store.Put(m.str("k"), m["v"])
		e.disco.hurry()
		e.changed()
	case "wait":
		e.Waiting(m.is("on"))
	case "look":
		e.disco.hurry()
	case "trust":
		e.Store.Trust(id, m.is("on"))
		e.changed()
	default:
		return a.h.Do(word, m)
	}
	return nil, nil
}

func (a *App) again(id string) error {
	if a.E.job(id) != nil {
		a.E.Again(id)
		return nil
	}
	// From an earlier run: send the same things again, and the other side goes on from where it was.
	for _, p := range a.E.Store.past() {
		if p.str("id") != id {
			continue
		}
		var it []Item
		b := toJSON(p["items"])
		json.Unmarshal(b, &it)
		for _, x := range it {
			if _, err := os.Stat(x.Path); err != nil {
				return Told("gone")
			}
		}
		t := a.target(p.str("peer"))
		if len(it) == 0 {
			return Told("gone")
		}
		if t == nil {
			return Told("away")
		}
		a.E.Store.unlog(id, false)
		a.E.Send(t, it, nil)
		return nil
	}
	return Told("gone")
}

var kinds = map[string]string{}

func init() {
	for k, l := range map[string]string{"pic": "jpg jpeg jfif png gif webp heic heif bmp tif tiff svg avif dng raw psd", "vid": "mp4 mkv avi mov 3gp webm m4v ts wmv flv mpg mpeg", "snd": "mp3 m4a aac wav ogg opus flac amr wma",
		"app": "apk apks xapk exe msi", "zip": "zip rar 7z tar gz iso",
		"cad": "dwg dxf dwt dws dwf dwfx dgn rvt rfa rte ifc skp nwd nwc nwf 3dm 3ds max step stp iges igs stl sldprt sldasm plt e2k edb sdb",
		"doc": "pdf doc docx docm dot dotx rtf odt txt md csv xls xlsx xlsm xlsb xlt xltx ods ppt pptx pps ppsx odp epub mpp xer vsd vsdx pub one htm html xps"} {
		for _, x := range strings.Fields(l) {
			kinds["."+x] = k
		}
	}
}

func kindOfFile(n string) string {
	if k := kinds[strings.ToLower(filepath.Ext(n))]; k != "" {
		return k
	}
	return "file"
}

// Add puts a file or folder among those to send, and says whether it did.
func (a *App) Add(it Item) bool { return a.put(it, false) }

// have gives the paths that are among those to send.
func (a *App) have() map[string]bool {
	a.mu.Lock()
	defer a.mu.Unlock()
	m := map[string]bool{}
	for _, t := range a.box {
		m[t.Path] = true
	}
	return m
}

// put adds one. With many at once, fresh says that the caller knows it is not there yet.
func (a *App) put(it Item, fresh bool) bool {
	fi, err := os.Stat(it.Path)
	if err != nil {
		return false
	}
	t := &thing{Item: it, dir: fi.IsDir(), kind: "dir"}
	if !t.dir {
		t.kind, t.size, t.files = kindOfFile(it.name()), fi.Size(), 1
	}
	a.mu.Lock()
	for _, x := range a.box {
		if fresh {
			break
		}
		if x.Path == it.Path {
			a.mu.Unlock()
			return true
		}
	}
	a.next++
	t.id, t.counting = a.next, t.dir
	a.box = append(a.box, t)
	a.mu.Unlock()
	if t.dir {
		go func() {
			s := &Source{items: []Item{it}}
			at := time.Now()
			s.scan(func(m *Manifest) bool {
				a.mu.Lock()
				t.size, t.files = m.bytes, m.files
				here := false
				for _, x := range a.box {
					here = here || x == t
				}
				a.mu.Unlock()
				if time.Since(at) > 300*time.Millisecond {
					at = time.Now()
					a.E.changed()
				}
				return here
			})
			a.change(func() { t.size, t.files, t.counting = s.m.bytes, s.m.files, false })
		}()
	}
	if !fresh {
		a.E.changed()
	}
	return true
}

func (a *App) target(id string) *Target {
	p := a.E.disco.target(id)
	a.E.mu.Lock()
	defer a.E.mu.Unlock()
	t := a.E.last[id]
	if t == nil {
		return p
	}
	c := *t
	c.At = append([]netip.AddrPort{}, t.At...)
	if p != nil {
		c.At = append(p.At, c.At...)
	}
	return &c
}

func (a *App) send(m M) (any, error) {
	a.mu.Lock()
	var it []Item
	for _, t := range a.box {
		it = append(it, t.Item)
	}
	a.mu.Unlock()
	if len(it) == 0 {
		return nil, Told("nothing")
	}
	ids := []string{}
	for _, x := range m.arr("to") {
		id, _ := x.(string)
		t := a.target(id)
		if t == nil {
			return nil, Told("away")
		}
		ids = append(ids, a.E.Send(t, it, nil))
	}
	a.change(func() { a.box = nil })
	return ids, nil
}

func (a *App) ls(p string) (any, error) {
	l, err := os.ReadDir(p)
	if err != nil {
		return nil, Told("closed")
	}
	c := collate.New(language.Arabic, collate.Numeric)
	sort.SliceStable(l, func(i, j int) bool {
		if l[i].IsDir() != l[j].IsDir() {
			return l[i].IsDir()
		}
		return c.CompareString(l[i].Name(), l[j].Name()) < 0
	})
	r, have := []M{}, a.have()
	for _, x := range l {
		if strings.HasPrefix(x.Name(), ".") || len(r) >= 50000 {
			continue
		}
		fi, err := x.Info()
		if err != nil || a.h.Skip(filepath.Join(p, x.Name()), fi) {
			continue
		}
		k := "dir"
		if !x.IsDir() {
			k = kindOfFile(x.Name())
		}
		at := filepath.Join(p, x.Name())
		r = append(r, M{"n": x.Name(), "p": at, "d": x.IsDir(), "s": fi.Size(), "t": fi.ModTime().UnixMilli(), "k": k, "on": have[at]})
	}
	return M{"path": p, "items": r}, nil
}

// ---- meeting by code

func (a *App) addresses() []string {
	n := a.E.env.Nets()
	w := func(k string) int {
		if k == Direct {
			// The direct link first while it stands: whoever scans the code is on it.
			return 9
		}
		return rank(k)
	}
	sort.SliceStable(n, func(x, y int) bool { return w(n[x].Kind) > w(n[y].Kind) })
	l := []string{}
	for _, x := range n {
		l = append(l, netip.AddrPortFrom(x.Addr, uint16(a.E.Port)).String())
	}
	return l
}

var b64 = base64.RawURLEncoding

func (a *App) card() M {
	at := a.addresses()
	me, _ := hex.DecodeString(a.E.Me)
	// Kept short, so that the code stays coarse enough for any camera: who, a passing word, where, and the direct link if one stands.
	first, rest := "owlshare.local", ""
	if len(at) > 0 {
		first, rest = at[0], strings.Join(at[1:min(4, len(at))], ",")
	}
	s := "http://" + first + "/#1." + b64.EncodeToString(me) + "." + a.E.Token() + "." + rest
	a.mu.Lock()
	if a.direct == "on" {
		s += "~" + b64.EncodeToString([]byte(a.spot.SSID)) + "~" + b64.EncodeToString([]byte(a.spot.Pass))
	}
	a.mu.Unlock()
	return M{"qr": s, "at": at}
}

func (a *App) say(s string) { a.change(func() { a.busy = s }) }

func (a *App) patient(t *Target) *Link {
	for range 6 {
		if l, _ := a.E.connect(t); l != nil {
			return l
		}
		time.Sleep(700 * time.Millisecond)
	}
	return nil
}

func wifiField(t, k string) string {
	m := regexp.MustCompile(`[:;]` + k + `:((?:\\.|[^;\\])*);`).FindStringSubmatch(t)
	if m == nil {
		return ""
	}
	return regexp.MustCompile(`\\(.)`).ReplaceAllString(m[1], "$1")
}

func (a *App) scan(t string) (any, error) {
	t = strings.TrimSpace(t)
	if strings.HasPrefix(t, "WIFI:") {
		n := wifiField(t, "S")
		if n == "" {
			return nil, Told("code")
		}
		return a.join("", n, wifiField(t, "P"))
	}
	head, tail, ok := strings.Cut(t, "/#")
	_, addr, ok2 := strings.Cut(head, "//")
	net := strings.Split(tail, "~")
	w := strings.SplitN(net[0], ".", 4)
	if !ok || !ok2 || len(w) != 4 || w[0] != "1" {
		return nil, Told("code")
	}
	id, err := b64.DecodeString(w[1])
	if err != nil || len(id) != 16 {
		return nil, Told("code")
	}
	g := &Target{ID: hex.EncodeToString(id), Token: w[2]}
	g.Want = g.ID
	near := false
	for _, x := range append([]string{addr}, strings.Split(w[3], ",")...) {
		if p, err := netip.ParseAddrPort(x); err == nil {
			g.At = append(g.At, p)
			near = near || a.E.via(p.Addr()) != nil
		}
	}
	var ssid, pass []byte
	if len(net) == 3 {
		ssid, _ = b64.DecodeString(net[1])
		pass, _ = b64.DecodeString(net[2])
	}
	a.say("meet")
	defer a.say("")
	var l *Link
	if near || a.E.link(g.ID) != nil || len(ssid) == 0 {
		l, _ = a.E.connect(g)
	}
	if l == nil && len(ssid) > 0 {
		a.say("join")
		if err := a.h.Join(string(ssid), string(pass)); err != nil {
			return nil, err
		}
		a.change(func() { a.direct = "joined" })
		l = a.patient(g)
	}
	if l == nil {
		if near && len(ssid) == 0 {
			return nil, Told("walls")
		}
		return nil, Told("reach")
	}
	return l.peer, nil
}

func (a *App) dial(s string) (any, error) {
	s = strings.TrimPrefix(strings.TrimSpace(s), "http://")
	s, _, _ = strings.Cut(s, "/")
	p, err := netip.ParseAddrPort(s)
	if err != nil {
		x, err := netip.ParseAddr(s)
		if err != nil || !x.Is4() {
			return nil, Told("address")
		}
		p = netip.AddrPortFrom(x, Port)
	}
	a.say("meet")
	defer a.say("")
	l, _ := a.E.connect(&Target{At: []netip.AddrPort{p}})
	if l == nil {
		return nil, Told("reach")
	}
	return l.peer, nil
}

const letters = "23456789ABCDEFGHJKMNPQRSTVWXYZ"

// NewCode makes a code for a direct link: two letters name the network, the rest opens it.
func NewCode() string {
	// The L tells a phone that this is a laptop's network and not a direct link between phones.
	s := []byte("L")
	for len(s) < 10 {
		if b := random(1)[0]; int(b) < 256/len(letters)*len(letters) {
			s = append(s, letters[int(b)%len(letters)])
		}
	}
	return string(s)
}

// NetOf gives the network that a code stands for.
func NetOf(code string) (ssid, pass string) {
	if code[0] == 'L' {
		return "OWLSHARE-" + code[:2], "OWL" + code[2:]
	}
	return "DIRECT-" + code[:2] + "-OWLSHARE", "OWL" + code[2:]
}

func (a *App) raise() {
	a.mu.Lock()
	busy := a.direct == "on" || a.direct == "start"
	if !busy {
		a.direct, a.why = "start", ""
	}
	a.mu.Unlock()
	if busy {
		return
	}
	a.E.changed()
	go func() {
		s, err := a.h.Raise()
		a.mu.Lock()
		gone := a.direct != "start"
		if !gone {
			a.direct, a.spot = "on", s
			if err != nil {
				a.direct, a.why = "fail", "no"
				var t Told
				if errors.As(err, &t) {
					a.why = string(t)
				}
			}
		}
		a.mu.Unlock()
		if gone && err == nil {
			a.h.Lower()
		}
		a.E.disco.hurry()
		a.E.changed()
	}()
}

func (a *App) lower() {
	a.change(func() { a.direct = "off" })
	go a.h.Lower()
}

func (a *App) join(code, ssid, pass string) (any, error) {
	if ssid == "" {
		code = regexp.MustCompile(`[^A-Z0-9]`).ReplaceAllString(strings.ToUpper(code), "")
		if len(code) != 10 {
			return nil, Told("code")
		}
		ssid, pass = NetOf(code)
	}
	a.say("join")
	defer a.say("")
	if err := a.h.Join(ssid, pass); err != nil {
		return nil, err
	}
	a.change(func() { a.direct = "joined" })
	g := &Target{At: []netip.AddrPort{netip.AddrPortFrom(netip.AddrFrom4([4]byte{192, 168, 49, 1}), Port)}}
	for _, n := range a.E.env.Nets() {
		b := n.Addr.As4()
		b[3] = 1
		if x := netip.AddrFrom4(b); x != n.Addr && x != g.At[0].Addr() {
			g.At = append(g.At, netip.AddrPortFrom(x, Port))
		}
	}
	a.say("meet")
	l := a.patient(g)
	if l == nil {
		return nil, Told("reach")
	}
	return l.peer, nil
}

// Bye leaves a direct link before the program ends.
func (a *App) Bye() {
	a.mu.Lock()
	d := a.direct
	a.direct = "off"
	a.mu.Unlock()
	if d == "on" || d == "joined" {
		a.h.Lower()
	}
}

var _ = runtime.GOOS
