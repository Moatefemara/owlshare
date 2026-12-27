package owl

import (
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"os"
	"sync"
	"sync/atomic"
	"time"
)

// The states of a transfer.
const (
	Scan, Ask, Run, Pause, Lost, Held, End = "scan", "ask", "run", "pause", "lost", "held", "end"
	Done, Fail, Stop, No                   = "done", "fail", "stop", "no"
)

type pipe struct {
	s             *Sec
	kind          string
	local, remote string
	m             Meter
	lastSum       int64
	lastAt        time.Time
}

func (p *pipe) dead() bool { return p.s.dead.Load() }

// Job is one transfer, in either direction. mu guards everything below it.
type Job struct {
	e    *Engine
	id   string
	out  bool
	send *Send
	recv *Recv
	m    Meter

	mu           sync.Mutex
	cond         *sync.Cond
	peer, pn, pt string
	state, why   string
	list         *Manifest
	title        string
	text         *string
	sas          string
	verified     bool
	began, ended int64
	done         int64
	pipes        []*pipe
	failed       []any
	files, dirs  int64
	bytes        int64
}

func newJob(e *Engine, id string, out bool) *Job {
	j := &Job{e: e, id: id, out: out, began: time.Now().UnixMilli(), state: Scan}
	j.cond = sync.NewCond(&j.mu)
	return j
}

func (j *Job) st() string { j.mu.Lock(); defer j.mu.Unlock(); return j.state }

func live(s string) bool {
	return s == Run || s == Pause || s == Lost || s == Ask || s == Scan || s == End
}

func (j *Job) set(s, why string) {
	j.mu.Lock()
	j.state, j.why = s, why
	over := s == Done || s == Fail || s == Stop || s == No
	if over && j.ended == 0 {
		j.ended = time.Now().UnixMilli()
	}
	j.cond.Broadcast()
	j.mu.Unlock()
	if over {
		j.closePipes()
		j.e.finished(j)
	}
	j.e.changed()
}

// become changes the state only if it is one of from.
func (j *Job) become(s, why string, from ...string) bool {
	j.mu.Lock()
	ok := false
	for _, f := range from {
		ok = ok || j.state == f
	}
	j.mu.Unlock()
	if ok {
		j.set(s, why)
	}
	return ok
}

func (j *Job) attach(p *pipe) bool {
	j.mu.Lock()
	defer j.mu.Unlock()
	if j.state != Run && j.state != Lost && j.state != Pause {
		return false
	}
	j.pipes = append(j.pipes, p)
	return true
}

func (j *Job) detach(p *pipe) {
	p.s.close()
	j.mu.Lock()
	defer j.mu.Unlock()
	for i, x := range j.pipes {
		if x == p {
			j.pipes = append(j.pipes[:i:i], j.pipes[i+1:]...)
			break
		}
	}
	j.cond.Broadcast()
}

func (j *Job) roads() []*pipe { j.mu.Lock(); defer j.mu.Unlock(); return append([]*pipe{}, j.pipes...) }

func (j *Job) closePipes() {
	for _, p := range j.roads() {
		p.s.close()
	}
}

func (j *Job) run(p *pipe) {
	if j.out {
		j.send.run(p)
	} else {
		j.recv.run(p)
	}
}

func (j *Job) json() M {
	j.mu.Lock()
	defer j.mu.Unlock()
	o := M{"id": j.id, "out": j.out, "peer": j.peer, "pn": j.pn, "pt": j.pt, "state": j.state, "why": j.why, "title": j.title, "done": j.done, "sas": j.sas, "ver": j.verified,
		"began": j.began, "ended": j.ended, "speed": int64(0), "peak": j.m.peak}
	if j.state == Run {
		o["speed"] = j.m.speed()
	}
	if j.list != nil {
		o["files"], o["dirs"], o["bytes"], o["n"] = j.list.files, j.list.dirs, j.list.bytes, len(j.list.e)
		o["roots"] = j.list.roots()
	}
	if j.text != nil {
		o["text"] = *j.text
	}
	if n := len(j.failed); n > 0 {
		o["failed"], o["nfail"] = append([]any{}, j.failed[:min(n, 200)]...), n
	}
	w := M{}
	for _, p := range j.pipes {
		w[p.kind] = w.num(p.kind) + p.m.speed()
	}
	if len(w) > 0 {
		o["ways"] = w
	}
	if !j.out {
		o["files"], o["dirs"], o["bytes"] = j.files, j.dirs, j.bytes
		j.recv.json(o)
	}
	return o
}

// ---- sending

type fly struct {
	p      *pipe
	copies int
}

// Send is the sending side.
type Send struct {
	*Job
	src      *Source
	to       *Target
	packed   []byte
	digest   string
	acked    []bool
	nacked   int
	next     int
	again    []int32
	fly      map[int32]*fly
	finSent  bool
	accepted bool
	bad      map[int32]bool
	omu      sync.Mutex
	open     map[int32]*shared
}

type shared struct {
	f     *os.File
	users int
}

func newSend(e *Engine, to *Target, src *Source, text *string) *Send {
	s := &Send{Job: newJob(e, hex.EncodeToString(random(16)), true), src: src, to: to, fly: map[int32]*fly{}, bad: map[int32]bool{}, open: map[int32]*shared{}}
	s.Job.send = s
	s.text = text
	s.peer, s.pn, s.pt = to.ID, to.Name, to.Type
	return s
}

func (s *Send) prepare() {
	if s.src != nil {
		err := s.src.scan(func(m *Manifest) bool {
			s.mu.Lock()
			s.files, s.bytes = int64(m.files), m.bytes
			ok := s.state == Scan
			s.mu.Unlock()
			return ok
		})
		m := s.src.m
		if s.st() != Scan {
			return
		}
		if err != nil {
			s.set(Fail, "read")
			return
		}
		raw := m.pack()
		s.packed, s.digest = squeeze(raw), hex.EncodeToString(sha(raw))
		s.mu.Lock()
		s.list = m
		s.acked = make([]bool, len(m.u))
		for _, x := range s.src.skipped {
			s.failed = append(s.failed, M{"p": x, "w": "read"})
		}
		if len(m.e) > 0 {
			s.title = m.e[0].name
		}
		s.mu.Unlock()
		if len(m.e) == 0 {
			s.set(Fail, "empty")
			return
		}
	}
	l, why := s.e.connect(s.to)
	if s.st() != Scan {
		return
	}
	if l == nil {
		s.set(Fail, why)
		return
	}
	s.mu.Lock()
	s.peer, s.sas, s.verified = l.peer, l.sas, l.verified
	if n := l.info.str("n"); n != "" {
		s.pn = n
	}
	if t := l.info.str("t"); t != "" {
		s.pt = t
	}
	s.mu.Unlock()
	s.set(Ask, "")
	s.offer(l)
	s.e.pump(s.Job)
}

// roots tells how many things were picked, a folder being one.
func (m *Manifest) roots() int {
	n := 0
	for n < len(m.e) && m.e[n].parent == 0 {
		n++
	}
	return n
}

func (s *Send) offer(l *Link) {
	o := M{"t": "offer", "id": s.id, "title": s.title}
	if s.src == nil {
		o["text"] = *s.text
		l.send(o)
		return
	}
	m := s.src.m
	top := []M{}
	for i := 0; i < len(m.e) && m.e[i].parent == 0 && len(top) < 50; i++ {
		top = append(top, M{"n": m.e[i].name, "s": m.e[i].size})
	}
	o["files"], o["dirs"], o["bytes"], o["top"], o["roots"], o["digest"], o["len"] = m.files, m.dirs, m.bytes, top, m.roots(), s.digest, len(s.packed)
	if l.send(o) && l.sendList(s.id, s.packed) {
		l.send(M{"t": "listed", "id": s.id})
	}
}

func bits(b []byte) func(int) bool {
	return func(i int) bool { return i/8 < len(b) && b[i/8]>>(i%8)&1 == 1 }
}

func packBits(v []bool) string {
	b := make([]byte, (len(v)+7)/8)
	for i, x := range v {
		if x {
			b[i/8] |= 1 << (i % 8)
		}
	}
	return base64.StdEncoding.EncodeToString(squeeze(b))
}

func unpackBits(s string) func(int) bool {
	b, err := base64.StdEncoding.DecodeString(s)
	if err == nil {
		b, err = unsqueeze(b, 1<<28)
	}
	if err != nil {
		b = nil
	}
	return bits(b)
}

func (s *Send) mark(u int32) {
	if !s.acked[u] {
		s.acked[u] = true
		s.nacked++
		s.done += int64(s.src.m.u[u].n)
		delete(s.fly, u)
	}
}

func (s *Send) onAccept(o M) {
	if s.src == nil {
		s.set(Done, "")
		return
	}
	s.mu.Lock()
	switch s.state {
	case Ask, Lost, Run, Pause, Held:
	default:
		s.mu.Unlock()
		return
	}
	// What the other side holds is the truth: after a crash it may hold less than it once said.
	clear(s.acked)
	s.nacked, s.done = 0, 0
	if h := o.str("have"); h != "" {
		has := unpackBits(h)
		for u := range s.acked {
			if has(u) {
				s.mark(int32(u))
			}
		}
	}
	s.next, s.again = 0, nil
	for u, f := range s.fly {
		if f.p.dead() {
			delete(s.fly, u)
		}
	}
	s.finSent = false
	if !s.accepted {
		s.accepted = true
		s.began = time.Now().UnixMilli()
	}
	st := Run
	if s.state == Pause {
		st = Pause
	}
	s.mu.Unlock()
	s.m.still()
	s.set(st, "")
	s.e.pump(s.Job)
	s.check()
}

func (s *Send) onAck(o M) {
	s.mu.Lock()
	for _, x := range o.arr("u") {
		if v, ok := x.(float64); ok && v >= 0 && int(v) < len(s.acked) {
			s.mark(int32(v))
		}
	}
	s.cond.Broadcast()
	s.mu.Unlock()
	s.check()
}

func (s *Send) check() {
	l := s.e.link(s.peer)
	s.mu.Lock()
	if l == nil || s.nacked < len(s.acked) || s.finSent || s.state != Run && s.state != Pause && s.state != Lost {
		s.mu.Unlock()
		return
	}
	s.finSent = true
	f := append([]any{}, s.failed...)
	s.mu.Unlock()
	s.set(End, "")
	s.closePipes()
	if !l.send(M{"t": "fin", "id": s.id, "failed": f}) {
		s.mu.Lock()
		s.finSent = false
		s.mu.Unlock()
		s.set(Lost, "")
	}
}

func (s *Send) onFinished(o M) {
	s.mu.Lock()
	s.failed = append(s.failed, o.arr("failed")...)
	s.done = s.src.m.bytes
	s.mu.Unlock()
	s.set(Done, "")
}

// take gives the next unit for this connection, or -1 when there is nothing left for it.
func (s *Send) take(p *pipe) int32 {
	s.mu.Lock()
	defer s.mu.Unlock()
	for !p.dead() {
		if s.state == Run {
			for len(s.again) > 0 {
				u := s.again[0]
				s.again = s.again[1:]
				if !s.acked[u] && s.fly[u] == nil {
					s.fly[u] = &fly{p, 1}
					return u
				}
			}
			for s.next < len(s.acked) && (s.acked[s.next] || s.fly[int32(s.next)] != nil) {
				s.next++
			}
			if s.next < len(s.acked) {
				u := int32(s.next)
				s.next++
				s.fly[u] = &fly{p, 1}
				return u
			}
			// Nothing new: help with what a slower connection still has on its way.
			for u, f := range s.fly {
				if f.p != p && f.copies < 2 && (f.p.dead() || p.m.speed() > 3*f.p.m.speed()) {
					f.copies++
					return u
				}
			}
			if s.nacked == len(s.acked) {
				return -1
			}
		} else if s.state != Pause && s.state != Lost {
			return -1
		}
		s.nap()
	}
	return -1
}

// nap waits for news, or a moment. The lock is held before and after.
func (j *Job) nap() {
	t := time.AfterFunc(200*time.Millisecond, func() { j.mu.Lock(); j.cond.Broadcast(); j.mu.Unlock() })
	j.cond.Wait()
	t.Stop()
}

func (s *Send) giveBack(p *pipe) {
	s.mu.Lock()
	for u, f := range s.fly {
		if f.p == p {
			s.again = append(s.again, u)
			delete(s.fly, u)
		}
	}
	s.cond.Broadcast()
	s.mu.Unlock()
}

func (s *Send) hold(f int32) (*os.File, error) {
	s.omu.Lock()
	defer s.omu.Unlock()
	x := s.open[f]
	if x == nil {
		h, err := s.src.open(int(f))
		if err != nil {
			return nil, err
		}
		x = &shared{f: h}
		s.open[f] = x
	}
	x.users++
	return x.f, nil
}

func (s *Send) let(f int32) {
	s.omu.Lock()
	defer s.omu.Unlock()
	if x := s.open[f]; x != nil {
		x.users--
	}
	if len(s.open) > 6 {
		for k, x := range s.open {
			if x.users <= 0 {
				x.f.Close()
				delete(s.open, k)
			}
		}
	}
}

func (s *Send) shutFiles() {
	s.omu.Lock()
	defer s.omu.Unlock()
	for k, x := range s.open {
		x.f.Close()
		delete(s.open, k)
	}
}

var errClosed = errors.New("closed")

func (s *Send) idle(p *pipe) error {
	for s.st() == Pause && !p.dead() {
		time.Sleep(50 * time.Millisecond)
	}
	if p.dead() {
		return errClosed
	}
	return nil
}

func (s *Send) run(p *pipe) {
	defer s.giveBack(p)
	defer s.detach(p)
	b := room()
	for {
		u := s.take(p)
		if u < 0 {
			return
		}
		b[4] = 'B'
		binary.BigEndian.PutUint32(b[5:], uint32(u))
		err := p.s.send(b, 5)
		if err == nil {
			if s.src.m.big(s.src.m.u[u].f) {
				err = s.piece(p, b, u)
			} else {
				err = s.bundle(p, b, u)
			}
		}
		if err != nil {
			if !p.dead() {
				s.e.note("send pipe", err)
			}
			return
		}
	}
}

func (s *Send) broken(p *pipe, b []byte, f int32) error {
	s.mu.Lock()
	if !s.bad[f] {
		s.bad[f] = true
		s.failed = append(s.failed, M{"p": s.src.m.path(int(f), "/"), "w": "read"})
	}
	s.mu.Unlock()
	b[4] = 'X'
	binary.BigEndian.PutUint32(b[5:], uint32(f))
	return p.s.send(b, 5)
}

func (s *Send) piece(p *pipe, b []byte, u int32) error {
	x := s.src.m.u[u]
	f, err := s.hold(x.f)
	bad := err != nil
	if err == nil {
		defer s.let(x.f)
	}
	off, left := x.off, int(x.n)
	for left > 0 {
		if err := s.idle(p); err != nil {
			return err
		}
		k := min(left, Rec-1)
		b[4] = 'D'
		n := 0
		if !bad {
			n, err = f.ReadAt(b[5:5+k], off)
			bad = n < k
		}
		clear(b[5+n : 5+k])
		if err := p.s.send(b, 1+k); err != nil {
			return err
		}
		p.m.add(k)
		s.m.add(k)
		off += int64(k)
		left -= k
	}
	if bad {
		if err := s.broken(p, b, x.f); err != nil {
			return err
		}
	}
	b[4] = 'E'
	return p.s.send(b, 1)
}

func (s *Send) bundle(p *pipe, b []byte, u int32) error {
	m := s.src.m
	x := m.u[u]
	n := 0
	var bad []int32
	flush := func() error {
		b[4] = 'D'
		if err := p.s.send(b, 1+n); err != nil {
			return err
		}
		p.m.add(n)
		s.m.add(n)
		n = 0
		return nil
	}
	for f := x.f; f < x.end; f++ {
		left := int(m.e[f].size)
		if left <= 0 {
			continue
		}
		if err := s.idle(p); err != nil {
			return err
		}
		h, err := s.src.open(int(f))
		ok := err == nil
		for left > 0 {
			if n == Rec-1 {
				if err := flush(); err != nil {
					if h != nil {
						h.Close()
					}
					return err
				}
			}
			k := min(left, Rec-1-n)
			got := 0
			for ok && got < k {
				r, err := h.Read(b[5+n+got : 5+n+k])
				got += r
				if err != nil || r == 0 {
					ok = false
				}
			}
			clear(b[5+n+got : 5+n+k])
			n += k
			left -= k
		}
		if h != nil {
			h.Close()
		}
		if !ok {
			bad = append(bad, f)
		}
	}
	if n > 0 {
		if err := flush(); err != nil {
			return err
		}
	}
	for _, f := range bad {
		if err := s.broken(p, b, f); err != nil {
			return err
		}
	}
	b[4] = 'E'
	return p.s.send(b, 1)
}

func toJSON(v any) []byte { b, _ := json.Marshal(v); return b }

var _ = atomic.Bool{}
