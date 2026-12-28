package owl

import (
	"encoding/binary"
	"encoding/hex"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
	"time"
)

const partDir = ".owlshare-partial"

// Recv is the receiving side. Everything lands in a hidden folder first and appears under its name once it is whole.
type Recv struct {
	*Job
	listed   bool
	asked    time.Time // when the sender was asked to go on, until it does
	alone    bool      // the same things are already on their way here
	tops     []any
	roots    int64
	digest   string
	buf      []byte
	packed   []byte
	save     string
	stage    string
	have     []bool
	acks     []int32
	dirty    bool
	over     bool // all in place: nothing left to remember
	savedAt  time.Time
	broken   map[int32]bool
	placed   map[int32]bool
	places   []string
	busy     int
	need     int64
	prepared bool
	left     map[int32]int
	omu      sync.Mutex
	open     map[int32]*shared
	pmu      sync.Mutex
	lastPar  int32
	lastDir  string
}

func newRecv(e *Engine, id string) *Recv {
	r := &Recv{Job: newJob(e, id, false), broken: map[int32]bool{}, placed: map[int32]bool{}, left: map[int32]int{}, open: map[int32]*shared{}, lastPar: -1}
	r.Job.recv = r
	return r
}

func (r *Recv) jotPath(x string) string {
	return filepath.Join(r.e.env.Data(), "resume", hex.EncodeToString(sha([]byte(r.peer + r.digest + r.salt())))[:24]+x)
}

func (r *Recv) salt() string {
	if r.alone {
		return r.id
	}
	return ""
}

func (r *Recv) part(b []byte) {
	r.mu.Lock()
	if !r.listed && len(r.buf) < 512<<20 {
		r.buf = append(r.buf, b...)
	}
	r.mu.Unlock()
}

// onListed checks the whole list and gets it ready to show.
func (r *Recv) onListed(l *Link) {
	r.mu.Lock()
	if r.listed {
		r.mu.Unlock()
		return
	}
	packed := r.buf
	r.buf = nil
	r.mu.Unlock()
	raw, err := unsqueeze(packed, 1<<30)
	if err == nil && hex.EncodeToString(sha(raw)) != r.digest {
		err = errList
	}
	var m *Manifest
	if err == nil {
		m, err = unpack(raw)
	}
	if err == nil {
		err = m.settle()
	}
	if err != nil {
		r.e.note("list", err)
		l.send(M{"t": "reject", "id": r.id, "why": "bad"})
		r.set(Fail, "bad")
		return
	}
	m.plan()
	r.mu.Lock()
	r.list, r.packed, r.listed = m, packed, true
	r.have = make([]bool, len(m.u))
	if r.state == Scan {
		r.state = Ask
	}
	st := r.state
	r.mu.Unlock()
	_, err = os.Stat(r.jotPath(".json"))
	if st == Lost || st == Held || err == nil || r.e.Store.trusted(r.peer) && r.e.Store.Is("auto", true) && r.Problem() == "" {
		r.accept(nil)
		return
	}
	r.e.changed()
}

// Problem says what would stop this from being saved: "", "space" or "fat".
func (r *Recv) Problem() string { r.mu.Lock(); defer r.mu.Unlock(); return r.problem() }

func (r *Recv) problem() string {
	if r.list == nil {
		return ""
	}
	d := r.e.env.Save()
	os.MkdirAll(d, 0o755)
	free, lim := r.e.env.Free(d), r.e.env.MaxFile(d)
	r.need = max(0, r.bytes-r.done+8<<20-free)
	for i := range r.list.e {
		if r.list.e[i].size > lim {
			return "fat"
		}
	}
	if r.need > 0 {
		return "space"
	}
	return ""
}

func (r *Recv) accept(on *Link) {
	r.mu.Lock()
	if r.list == nil {
		r.mu.Unlock()
		return
	}
	if !r.prepared {
		if err := r.prepare(); err != nil {
			r.mu.Unlock()
			r.e.note("prepare", err)
			if l := r.e.link(r.peer); l != nil {
				l.send(M{"t": "reject", "id": r.id, "why": "write"})
			}
			r.set(Fail, "write")
			return
		}
		r.prepared = true
		r.began = time.Now().UnixMilli()
	}
	o := M{"t": "accept", "id": r.id}
	any := false
	for _, x := range r.have {
		any = any || x
	}
	if any {
		o["have"] = packBits(r.have)
	}
	r.acks = nil
	st := Run
	if r.state == Pause {
		st = Pause
	}
	r.mu.Unlock()
	r.m.still()
	l := on
	if l == nil {
		l = r.e.link(r.peer)
	}
	if l == nil {
		r.set(Lost, "")
		r.e.pump(r.Job)
		return
	}
	r.mu.Lock()
	r.asked = time.Now() // until something comes: this word can be lost with the road it was on
	r.mu.Unlock()
	r.set(st, "")
	l.send(o)
	r.e.pump(r.Job)
}

type jot struct {
	ID     string   `json:"id"`
	Peer   string   `json:"peer"`
	Pn     string   `json:"pn"`
	Pt     string   `json:"pt"`
	Digest string   `json:"digest"`
	Title  string   `json:"title"`
	Roots  int64    `json:"roots"`
	Stage  string   `json:"stage"`
	Save   string   `json:"save"`
	Bytes  int64    `json:"bytes"`
	Files  int64    `json:"files"`
	Done   int64    `json:"done"`
	Ts     int64    `json:"ts"`
	Have   string   `json:"have"`
	Out    []int32  `json:"out"`
	Places []string `json:"places"`
	Broken []int32  `json:"broken"`
}

// prepare makes the places ready. The lock is held.
func (r *Recv) prepare() error {
	m := r.list
	r.save = r.e.env.Save()
	if err := os.MkdirAll(r.save, 0o755); err != nil {
		return err
	}
	os.MkdirAll(filepath.Dir(r.jotPath("")), 0o700)
	var j jot
	if load(r.jotPath(".json"), &j) {
		if fi, err := os.Stat(j.Stage); err == nil && fi.IsDir() {
			r.stage, r.save, r.places = j.Stage, j.Save, j.Places
			has := unpackBits(j.Have)
			for u := range r.have {
				if has(u) && !r.have[u] {
					r.have[u] = true
					r.done += int64(m.u[u].n)
				}
			}
			for _, i := range j.Out {
				r.placed[i] = true
			}
			for _, i := range j.Broken {
				r.broken[i] = true
			}
		}
	}
	if r.stage == "" {
		p := filepath.Join(r.save, partDir)
		os.MkdirAll(p, 0o755)
		hide(p)
		r.stage = filepath.Join(p, r.id[:12])
		if err := os.MkdirAll(r.stage, 0o755); err != nil {
			return err
		}
		os.WriteFile(r.jotPath(".man"), r.packed, 0o600)
	}
	r.packed = nil
	for i := range m.e {
		if m.dir(i) {
			if err := os.Mkdir(r.file(i), 0o755); err != nil && !errors.Is(err, os.ErrExist) {
				return err
			}
		} else if m.e[i].size == 0 && !r.placed[int32(i)] {
			f, err := os.OpenFile(r.file(i), os.O_CREATE|os.O_WRONLY, 0o644)
			if err != nil {
				return err
			}
			f.Close()
			r.stamp(i, r.file(i))
		}
	}
	for u, x := range m.u {
		if m.big(x.f) && !r.have[u] {
			r.left[x.f]++
		}
	}
	// A piece can have been counted while its file had not yet been put in place.
	var late []int
	for u, x := range m.u {
		if r.have[u] && (!m.big(x.f) || r.left[x.f] == 0) {
			for i := x.f; i < x.end; i++ {
				if m.e[i].size > 0 && m.e[i].parent == 0 && !r.placed[i] {
					late = append(late, int(i))
				}
			}
		}
	}
	for _, i := range late {
		r.publish(i)
	}
	r.dirty = true
	r.jotDown(true)
	return nil
}

func (r *Recv) stamp(i int, p string) {
	t := time.UnixMilli(r.list.e[i].time)
	os.Chtimes(p, t, t)
}

func (r *Recv) file(i int) string {
	m := r.list
	par := m.e[i].parent
	if par == 0 {
		return filepath.Join(r.stage, m.e[i].name)
	}
	r.pmu.Lock()
	if par != r.lastPar {
		r.lastPar, r.lastDir = par, filepath.Join(r.stage, m.path(int(par)-1, string(filepath.Separator)))
	}
	d := r.lastDir
	r.pmu.Unlock()
	return filepath.Join(d, m.e[i].name)
}

// wall is the disk saying no.
type wall struct {
	why string
	err error
}

func (w wall) Error() string { return w.why + ": " + w.err.Error() }

func (r *Recv) wall(err error) error {
	if errors.Is(err, syscall.EFBIG) {
		return wall{"fat", err}
	}
	if full(err) || r.e.env.Free(r.save) < 4<<20 {
		return wall{"space", err}
	}
	return wall{"write", err}
}

func (r *Recv) run(p *pipe) {
	r.mu.Lock()
	r.asked = time.Time{}
	r.busy++
	r.mu.Unlock()
	defer func() {
		r.detach(p)
		r.mu.Lock()
		r.busy--
		r.cond.Broadcast()
		r.mu.Unlock()
	}()
	for {
		b, err := p.s.recv()
		if err == nil && len(b) == 5 && b[0] == 'B' {
			u := binary.BigEndian.Uint32(b[1:])
			if int64(u) >= int64(len(r.list.u)) {
				err = errList
			} else {
				err = r.unit(p, int32(u))
			}
		}
		if err != nil {
			var w wall
			if !p.dead() && errors.As(err, &w) {
				r.e.note("disk", err)
				r.held(w.why)
			} else if !p.dead() {
				r.e.note("recv pipe", err)
			}
			return
		}
	}
}

func (r *Recv) held(why string) {
	if !r.become(Held, why, Run, Pause, Lost) {
		return
	}
	r.mu.Lock()
	r.dirty = true
	r.jotDown(true)
	r.mu.Unlock()
	if l := r.e.link(r.peer); l != nil {
		l.send(M{"t": "hold", "id": r.id, "why": why})
	}
	r.closePipes()
}

func (r *Recv) has(u int32) bool { r.mu.Lock(); defer r.mu.Unlock(); return r.have[u] }

func (r *Recv) bad(b []byte) {
	if len(b) < 5 {
		return
	}
	f := int32(binary.BigEndian.Uint32(b[1:]))
	r.mu.Lock()
	if f >= 0 && int(f) < len(r.list.e) {
		r.broken[f] = true
		r.dirty = true
	}
	r.mu.Unlock()
}

func (r *Recv) unit(p *pipe, u int32) error {
	m := r.list
	x := m.u[u]
	if r.has(u) {
		for {
			b, err := p.s.recv()
			if err != nil {
				return err
			}
			if len(b) > 0 && b[0] == 'E' {
				r.mu.Lock()
				r.acks = append(r.acks, u)
				r.mu.Unlock()
				return nil
			}
		}
	}
	if m.big(x.f) {
		o, err := r.hold(x.f)
		if err != nil {
			return err
		}
		defer r.let(x.f, o)
		off, end := x.off, x.off+int64(x.n)
		for {
			b, err := p.s.recv()
			if err != nil {
				return err
			}
			if len(b) == 0 {
				return errList
			}
			if b[0] == 'E' {
				break
			}
			if b[0] == 'X' {
				r.bad(b)
				continue
			}
			k := len(b) - 1
			if b[0] != 'D' || off+int64(k) > end {
				return errList
			}
			if _, err := o.f.WriteAt(b[1:], off); err != nil && !r.has(u) {
				return r.wall(err)
			}
			off += int64(k)
			p.m.add(k)
			r.m.add(k)
		}
		if off != end {
			return errList
		}
		r.unitDone(u)
		return nil
	}
	i := x.f - 1
	var room int64
	var f *os.File
	var at string
	next := func() {
		for i++; i < x.end && m.e[i].size <= 0; i++ {
		}
	}
	defer func() {
		if f != nil {
			f.Close()
		}
	}()
	for {
		b, err := p.s.recv()
		if err != nil {
			return err
		}
		if len(b) == 0 {
			return errList
		}
		if b[0] == 'E' {
			break
		}
		if b[0] == 'X' {
			r.bad(b)
			continue
		}
		if b[0] != 'D' {
			return errList
		}
		b = b[1:]
		p.m.add(len(b))
		r.m.add(len(b))
		for len(b) > 0 {
			if room == 0 {
				next()
				if i >= x.end {
					return errList
				}
				room = m.e[i].size
				at = r.file(int(i))
				// Never cut to nothing first: a second copy of the same bundle may be a moment behind the first.
				f, err = os.OpenFile(at, os.O_CREATE|os.O_WRONLY, 0o644)
				if err != nil {
					f = nil
					if !r.has(u) {
						return r.wall(err)
					}
				} else if fi, e := f.Stat(); e == nil && fi.Size() > room {
					f.Truncate(room)
				}
			}
			k := int(min(room, int64(len(b))))
			if f != nil {
				if _, err := f.Write(b[:k]); err != nil && !r.has(u) {
					return r.wall(err)
				}
			}
			b = b[k:]
			room -= int64(k)
			if room == 0 && f != nil {
				f.Close()
				f = nil
				r.stamp(int(i), at)
			}
		}
	}
	next()
	if room != 0 || i < x.end {
		return errList
	}
	r.unitDone(u)
	return nil
}

func (r *Recv) hold(f int32) (*shared, error) {
	r.omu.Lock()
	defer r.omu.Unlock()
	o := r.open[f]
	if o == nil {
		h, err := os.OpenFile(r.file(int(f)), os.O_CREATE|os.O_WRONLY, 0o644)
		if err != nil {
			return nil, r.wall(err)
		}
		o = &shared{f: h}
		r.open[f] = o
	}
	o.users++
	return o, nil
}

func (r *Recv) let(f int32, o *shared) {
	r.omu.Lock()
	o.users--
	if o.users > 0 {
		r.omu.Unlock()
		return
	}
	r.mu.Lock()
	whole := r.left[f] == 0
	r.mu.Unlock()
	if !whole && len(r.open) < 8 {
		r.omu.Unlock()
		return
	}
	if r.open[f] == o {
		delete(r.open, f)
	}
	o.f.Close()
	r.omu.Unlock()
	if whole {
		r.stamp(int(f), r.file(int(f)))
		if r.list.e[f].parent == 0 {
			r.publishLocked(int(f))
		}
	}
}

func (r *Recv) unitDone(u int32) {
	m := r.list
	x := m.u[u]
	r.mu.Lock()
	defer r.mu.Unlock()
	if !r.have[u] {
		r.have[u] = true
		r.done += int64(x.n)
		r.dirty = true
		if m.big(x.f) {
			r.left[x.f]--
		}
	}
	r.acks = append(r.acks, u)
	if !m.big(x.f) && m.e[x.f].parent == 0 {
		for i := x.f; i < x.end; i++ {
			if m.e[i].size > 0 && m.e[i].parent == 0 {
				r.publish(int(i))
			}
		}
	}
}

func (r *Recv) flush() {
	r.mu.Lock()
	a := r.acks
	r.acks = nil
	r.mu.Unlock()
	if len(a) > 0 {
		if l := r.e.link(r.peer); l != nil {
			l.send(M{"t": "ack", "id": r.id, "u": a})
		}
	}
}

func freeName(dir, name string, isdir bool) string {
	t := filepath.Join(dir, name)
	for k := 2; ; k++ {
		if _, err := os.Lstat(t); errors.Is(err, os.ErrNotExist) {
			return t
		}
		t = filepath.Join(dir, numbered(name, k, isdir))
	}
}

func move(a, b string) bool {
	for k := 0; k < 25; k++ {
		if os.Rename(a, b) == nil {
			return true
		}
		if _, err := os.Lstat(a); err != nil {
			return false
		}
		// A virus scanner may hold a new file for a moment.
		time.Sleep(time.Duration(40+25*k) * time.Millisecond)
	}
	return false
}

var names sync.Mutex

func (r *Recv) publishLocked(i int) bool { r.mu.Lock(); defer r.mu.Unlock(); return r.publish(i) }

// publish puts a finished top entry under its own name. The lock is held.
func (r *Recv) publish(i int) bool {
	if r.broken[int32(i)] || r.placed[int32(i)] {
		return false
	}
	r.placed[int32(i)] = true
	names.Lock()
	defer names.Unlock()
	b := freeName(r.save, r.list.e[i].name, r.list.dir(i))
	if !move(filepath.Join(r.stage, r.list.e[i].name), b) {
		delete(r.placed, int32(i))
		return false
	}
	r.places = append(r.places, b)
	r.dirty = true
	return true
}

// finish puts everything in place. cut means that not all of it came.
func (r *Recv) finish(theirs []any, cut bool) {
	r.mu.Lock()
	end := time.Now().Add(3 * time.Second)
	for r.busy > 0 && time.Now().Before(end) {
		r.nap()
	}
	r.mu.Unlock()
	r.closeFiles()
	r.mu.Lock()
	m := r.list
	if r.stage != "" && m != nil {
		drop := map[int]bool{}
		for i := range r.broken {
			drop[int(i)] = true
		}
		if cut {
			for u, x := range m.u {
				if !r.have[u] {
					for i := x.f; i < x.end; i++ {
						if m.e[i].size > 0 {
							drop[int(i)] = true
						}
					}
				}
			}
		}
		for i := range drop {
			os.Remove(r.file(i))
		}
		some := map[int]bool{}
		if cut {
			for i := range m.e {
				if m.e[i].size > 0 && !drop[i] {
					some[m.top(i)] = true
				}
			}
		}
		clean := true
		for i := 0; i < len(m.e) && m.e[i].parent == 0; i++ {
			if r.placed[int32(i)] || drop[i] || cut && (m.dir(i) && !some[i] || m.e[i].size == 0) {
				continue
			}
			if !r.publish(i) {
				clean = false
				r.failed = append(r.failed, M{"p": m.e[i].name, "w": "write"})
			}
		}
		if clean {
			os.RemoveAll(r.stage)
		}
		os.Remove(filepath.Join(r.save, partDir))
	}
	r.failed = append(r.failed, theirs...)
	p := append([]string{}, r.places...)
	r.over = true
	os.Remove(r.jotPath(".json"))
	os.Remove(r.jotPath(".man"))
	r.mu.Unlock()
	r.e.env.Arrived(p)
}

func (r *Recv) closeFiles() {
	r.omu.Lock()
	for k, o := range r.open {
		o.f.Close()
		delete(r.open, k)
	}
	r.omu.Unlock()
}

// jotDown remembers how far this got. The lock is held.
func (r *Recv) jotDown(now bool) {
	if r.over || !r.dirty || r.list == nil || r.stage == "" || !live(r.state) && r.state != Held || !now && time.Since(r.savedAt) < 1500*time.Millisecond {
		return
	}
	r.savedAt, r.dirty = time.Now(), false
	j := jot{r.id, r.peer, r.pn, r.pt, r.digest, r.title, r.roots, r.stage, r.save, r.bytes, r.files, r.done, r.savedAt.UnixMilli(), packBits(r.have), nil, r.places, nil}
	for i := range r.placed {
		j.Out = append(j.Out, i)
	}
	for i := range r.broken {
		j.Broken = append(j.Broken, i)
	}
	save(r.jotPath(".json"), j)
}

// revive brings back an unfinished transfer from an earlier run.
func revive(e *Engine, p string) (*Recv, error) {
	var j jot
	if !load(p, &j) || len(j.ID) != 32 {
		return nil, errList
	}
	r := newRecv(e, j.ID)
	r.peer, r.pn, r.pt, r.digest, r.title, r.roots, r.bytes, r.files = j.Peer, j.Pn, j.Pt, j.Digest, j.Title, j.Roots, j.Bytes, j.Files
	b, err := os.ReadFile(strings.TrimSuffix(p, ".json") + ".man")
	if err == nil {
		b, err = unsqueeze(b, 1<<30)
	}
	if err != nil {
		return nil, err
	}
	m, err := unpack(b)
	if err == nil {
		err = m.settle()
	}
	if err != nil {
		return nil, err
	}
	m.plan()
	r.list, r.have = m, make([]bool, len(m.u))
	r.mu.Lock()
	defer r.mu.Unlock()
	if err := r.prepare(); err != nil {
		return nil, err
	}
	r.prepared, r.listed, r.state, r.why = true, true, Held, "restart"
	return r, nil
}

func (r *Recv) json(o M) {
	o["roots"] = r.roots
	if len(r.places) > 0 {
		o["places"] = append([]string{}, r.places[:min(500, len(r.places))]...)
	}
	if r.state == Ask || r.state == Scan {
		o["top"], o["listed"] = r.tops, r.listed || r.text != nil
		if r.list != nil {
			if p := r.problem(); p != "" {
				o["problem"], o["need"] = p, r.need
			}
		}
	}
	if r.state == Held && r.why == "space" {
		r.problem()
		o["need"] = r.need
	}
}
