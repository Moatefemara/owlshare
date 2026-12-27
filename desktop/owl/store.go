package owl

import (
	"encoding/json"
	"os"
	"path/filepath"
	"sync"
	"time"
)

// M is a loose JSON object.
type M map[string]any

func (m M) str(k string) string { s, _ := m[k].(string); return s }
func (m M) num(k string) int64 {
	switch v := m[k].(type) {
	case float64:
		return int64(v)
	case int64:
		return v
	case int:
		return int64(v)
	}
	return 0
}
func (m M) is(k string) bool { b, _ := m[k].(bool); return b }
func (m M) arr(k string) []any {
	a, _ := m[k].([]any)
	return a
}
func sub(v any) M {
	switch x := v.(type) {
	case M:
		return x
	case map[string]any:
		return M(x)
	}
	return M{}
}

func save(p string, v any) {
	b, err := json.Marshal(v)
	if err != nil {
		return
	}
	t := p + ".new"
	if os.WriteFile(t, b, 0o600) == nil {
		os.Rename(t, p)
	}
}

func load(p string, v any) bool {
	b, err := os.ReadFile(p)
	return err == nil && json.Unmarshal(b, v) == nil
}

type known struct {
	N  string `json:"n"`
	T  string `json:"t"`
	Ts int64  `json:"ts"`
	OK bool   `json:"ok"`
}

// Store keeps settings, known devices and the record of past transfers.
type Store struct {
	mu    sync.Mutex
	dir   string
	Set   M
	Known map[string]*known
	Past  []M
}

func newStore(dir string) *Store {
	os.MkdirAll(dir, 0o700)
	s := &Store{dir: dir, Set: M{}, Known: map[string]*known{}}
	load(filepath.Join(dir, "settings.json"), &s.Set)
	load(filepath.Join(dir, "known.json"), &s.Known)
	load(filepath.Join(dir, "past.json"), &s.Past)
	if s.Set == nil {
		s.Set = M{}
	}
	if s.Known == nil {
		s.Known = map[string]*known{}
	}
	return s
}

func (s *Store) Get(k string) string { s.mu.Lock(); defer s.mu.Unlock(); return s.Set.str(k) }
func (s *Store) Is(k string, d bool) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if b, ok := s.Set[k].(bool); ok {
		return b
	}
	return d
}

func (s *Store) Put(k string, v any) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.Set[k] = v
	save(filepath.Join(s.dir, "settings.json"), s.Set)
}

func (s *Store) meet(id, n, t string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	k := s.Known[id]
	if k == nil {
		k = &known{}
		s.Known[id] = k
	}
	k.N, k.T, k.Ts = n, t, time.Now().UnixMilli()
	save(filepath.Join(s.dir, "known.json"), s.Known)
}

func (s *Store) trusted(id string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	k := s.Known[id]
	return k != nil && k.OK
}

func (s *Store) Trust(id string, on bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	k := s.Known[id]
	if k == nil {
		k = &known{}
		s.Known[id] = k
	}
	k.OK = on
	save(filepath.Join(s.dir, "known.json"), s.Known)
}

func (s *Store) Forget(id string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	delete(s.Known, id)
	save(filepath.Join(s.dir, "known.json"), s.Known)
}

func (s *Store) log(o M) {
	s.unlog(o.str("id"), false)
	s.mu.Lock()
	defer s.mu.Unlock()
	s.Past = append([]M{o}, s.Past...)
	if len(s.Past) > 200 {
		s.Past = s.Past[:200]
	}
	save(filepath.Join(s.dir, "past.json"), s.Past)
}

func (s *Store) unlog(id string, all bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if all {
		s.Past = nil
	} else {
		for i, x := range s.Past {
			if x.str("id") == id {
				s.Past = append(append([]M{}, s.Past[:i]...), s.Past[i+1:]...)
				break
			}
		}
	}
	save(filepath.Join(s.dir, "past.json"), s.Past)
}

func (s *Store) past() []M { s.mu.Lock(); defer s.mu.Unlock(); return append([]M{}, s.Past...) }

// Meter counts bytes and gives their speed over the last few seconds.
type Meter struct {
	mu    sync.Mutex
	total int64
	at    [16]time.Time
	sum   [16]int64
	n     int
	peak  int64
}

func (m *Meter) add(n int) { m.mu.Lock(); m.total += int64(n); m.mu.Unlock() }
func (m *Meter) over(back int) int64 {
	k := min(back, m.n-1, 15)
	if k < 1 {
		return 0
	}
	a, b := (m.n-1-k)&15, (m.n-1)&15
	d := m.at[b].Sub(m.at[a]).Seconds()
	if d <= 0 {
		return 0
	}
	return int64(float64(m.sum[b]-m.sum[a]) / d)
}
func (m *Meter) tick() {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.at[m.n&15], m.sum[m.n&15] = time.Now(), m.total
	m.n++
	if m.n > 5 {
		m.peak = max(m.peak, m.over(4))
	}
}
func (m *Meter) speed() int64 { m.mu.Lock(); defer m.mu.Unlock(); return m.over(12) }
func (m *Meter) still()       { m.mu.Lock(); m.n = 0; m.mu.Unlock() }
