package owl

import (
	"os"
	"path/filepath"
	"runtime"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"
	"unicode"

	"golang.org/x/text/unicode/norm"
)

// Storage is where the things to send live.
type Storage interface {
	// Drives gives the tops of the storage to look through.
	Drives() []string
	// First gives the folders to look through before the rest, where people keep what is theirs.
	First() []string
	// Skip says what in them is nobody's to send.
	Skip(path string, fi os.FileInfo) bool
}

// NewFinder makes one that has not looked yet.
func NewFinder(s Storage) *Finder { return &Finder{h: s} }

// Finder knows every file and folder that can be sent, and finds them by name, kind, size and time. The phone has the same one in Java.
type Finder struct {
	h       Storage
	mu      sync.Mutex
	shelves []*shelf
	version atomic.Int64

	omu      sync.Mutex
	sorted   []*found
	sortedBy [3]any
}

type folder struct{ path, low string }

type found struct {
	dir             *folder
	name, low, kind string
	size, time      int64
}

func (x *found) path() string { return filepath.Join(x.dir.path, x.name) }

// shelf is what one drive holds.
type shelf struct {
	top        string
	mu         sync.Mutex
	list       []*found
	done, busy bool
	again      bool
	at         time.Time
}

func plain(s string) bool {
	for i := 0; i < len(s); i++ {
		if s[i] >= 128 {
			return false
		}
	}
	return true
}

// Fold gives the same letters whatever their dress: small letters, no marks, one alef, one yeh, one heh, Western digits.
func Fold(s string) string {
	if plain(s) {
		return strings.ToLower(s)
	}
	var b strings.Builder
	for _, c := range norm.NFKD.String(s) {
		if unicode.Is(unicode.Mn, c) || c == 0x640 || c >= 0x200b && c <= 0x200f || c >= 0x202a && c <= 0x202e || c >= 0x2060 && c <= 0x2069 || c == 0xfeff {
			continue
		}
		switch {
		case c == 0x629 || c == 0x6c1 || c == 0x6be:
			c = 0x647
		case c == 0x649 || c == 0x6cc:
			c = 0x64a
		case c == 0x6a9:
			c = 0x643
		case c == 0x671:
			c = 0x627
		case c >= 0x660 && c <= 0x669:
			c += '0' - 0x660
		case c >= 0x6f0 && c <= 0x6f9:
			c += '0' - 0x6f0
		}
		b.WriteRune(unicode.ToLower(c))
	}
	return b.String()
}

func words(q string) []string {
	return strings.FieldsFunc(Fold(q), func(c rune) bool { return c == '_' || c == '-' || unicode.IsSpace(c) })
}

func digit(c byte) bool { return c >= '0' && c <= '9' }

// natural puts names in the order a person expects: part 2 before part 10.
func natural(a, b string) int {
	i, j := 0, 0
	for i < len(a) && j < len(b) {
		if digit(a[i]) && digit(b[j]) {
			for i < len(a) && a[i] == '0' {
				i++
			}
			for j < len(b) && b[j] == '0' {
				j++
			}
			m, n := i, j
			for m < len(a) && digit(a[m]) {
				m++
			}
			for n < len(b) && digit(b[n]) {
				n++
			}
			if m-i != n-j {
				return m - i - n + j
			}
			if c := strings.Compare(a[i:m], b[j:n]); c != 0 {
				return c
			}
			i, j = m, n
			continue
		}
		if a[i] != b[j] {
			return int(a[i]) - int(b[j])
		}
		i++
		j++
	}
	return len(a) - i - len(b) + j
}

// ---- looking through the drives

// Look goes through the drives again, unless a look is under way or has only just ended. What was known stays until the new look is complete.
func (f *Finder) Look() {
	now := f.h.Drives()
	f.mu.Lock()
	defer f.mu.Unlock()
	var l []*shelf
	for _, t := range now {
		var s *shelf
		for _, x := range f.shelves {
			if x.top == t {
				s = x
			}
		}
		if s == nil {
			s = &shelf{top: t}
		}
		l = append(l, s)
	}
	if len(l) != len(f.shelves) {
		f.version.Add(1)
	}
	f.shelves = l
	for _, s := range l {
		s.mu.Lock()
		if !s.busy && (!s.done || time.Since(s.at) > 2500*time.Millisecond) {
			s.busy = true
			go f.walk(s)
		} else if s.busy {
			// What this look has passed already may have changed since.
			s.again = true
		}
		s.mu.Unlock()
	}
}

func (f *Finder) walk(s *shelf) {
	for f.once(s) {
	}
}

// once goes through a drive one time, and says whether another was asked for meanwhile.
func (f *Finder) once(s *shelf) bool {
	first := !s.done
	var (
		all  []*found
		amu  sync.Mutex
		wg   sync.WaitGroup
		slot = make(chan struct{}, min(8, max(4, runtime.NumCPU()/2)))
		read func(string)
		mine = map[string]bool{}
	)
	s.mu.Lock()
	s.again = false
	s.mu.Unlock()
	for _, p := range f.h.First() {
		if in, err := filepath.Rel(s.top, p); err == nil && in != "." && !strings.HasPrefix(in, "..") {
			mine[p] = true
		}
	}
	read = func(p string) {
		defer wg.Done()
		slot <- struct{}{}
		l, _ := os.ReadDir(p)
		in, _ := filepath.Rel(s.top, p)
		if in == "." {
			in = ""
		}
		d := &folder{p, Fold(in)}
		var got []*found
		var next []string
		for _, x := range l {
			n := x.Name()
			if strings.HasPrefix(n, ".") || n == "node_modules" || !x.IsDir() && !ordinary(x.Type()) {
				continue
			}
			fi, err := x.Info()
			if err != nil || f.h.Skip(filepath.Join(p, n), fi) {
				continue
			}
			o := &found{dir: d, name: n, low: n, kind: "dir", time: fi.ModTime().UnixMilli()}
			if low := Fold(n); low != n {
				o.low = low
			}
			if at := filepath.Join(p, n); x.IsDir() {
				if !mine[at] {
					next = append(next, at)
				}
			} else {
				o.kind, o.size = kindOfFile(n), fi.Size()
			}
			got = append(got, o)
		}
		<-slot
		amu.Lock()
		all = append(all, got...)
		if first {
			s.mu.Lock()
			s.list = all
			s.mu.Unlock()
		}
		amu.Unlock()
		wg.Add(len(next))
		for _, x := range next {
			go read(x)
		}
	}
	for p := range mine {
		wg.Add(1)
		go read(p)
	}
	wg.Wait()
	wg.Add(1)
	read(s.top)
	wg.Wait()
	s.mu.Lock()
	defer s.mu.Unlock()
	s.list, s.done, s.busy, s.at = all, true, s.again, time.Now()
	f.version.Add(1)
	return s.again
}

// ---- finding

// order gives everything known in the asked order. It is kept until something changes.
func (f *Finder) order(by string) []*found {
	f.omu.Lock()
	defer f.omu.Unlock()
	v := f.version.Load()
	var a []*found
	f.mu.Lock()
	var l [][]*found
	n := 0
	for _, s := range f.shelves {
		s.mu.Lock()
		l = append(l, s.list)
		n += len(s.list)
		s.mu.Unlock()
	}
	f.mu.Unlock()
	k := [3]any{by, v, n}
	if k == f.sortedBy {
		return f.sorted
	}
	a = make([]*found, 0, n)
	for _, x := range l {
		a = append(a, x...)
	}
	sort.Slice(a, func(i, j int) bool {
		x, y := a[i], a[j]
		if by == "name" {
			if c := natural(x.low, y.low); c != 0 {
				return c < 0
			}
		}
		if by == "size" && x.size != y.size {
			return x.size > y.size
		}
		if x.time != y.time {
			return x.time > y.time
		}
		return natural(x.low, y.low) < 0
	})
	f.sorted, f.sortedBy = a, k
	return a
}

var leavings = " log tmp temp dat ini lock dwl dwl2 bak sv$ ac$ db etl pf part partial crdownload lnk "

// dull says that a file is something programs leave behind: kept out of the latest files, and found by its name like any other.
func dull(x *found) bool {
	return x.kind == "file" && strings.Contains(leavings, " "+strings.TrimPrefix(filepath.Ext(x.low), ".")+" ")
}

// all gives everything that fits what was asked, best first.
func (f *Finder) all(m M) []*found {
	k, in := m.str("k"), m.str("in")
	w := words(m.str("q"))
	least, most, since, till := m.num("min"), m.num("max"), m.num("since"), m.num("till")
	whole := strings.TrimSpace(Fold(m.str("q")))
	under := strings.TrimSuffix(in, string(filepath.Separator)) + string(filepath.Separator)
	var top, r []*found
next:
	for _, x := range f.order(m.str("sort")) {
		dir := x.kind == "dir"
		if k == "" {
			if len(w) == 0 && in == "" && (dir || dull(x)) {
				continue
			}
		} else if x.kind != k {
			continue
		}
		if (least > 0 || most > 0) && (dir || x.size < least || most > 0 && x.size >= most) {
			continue
		}
		if x.time < since || till > 0 && x.time >= till {
			continue
		}
		if in != "" && x.dir.path != in && !strings.HasPrefix(x.dir.path, under) {
			continue
		}
		if len(w) > 0 {
			hit := 0
			for _, s := range w {
				if strings.Contains(x.low, s) {
					hit++
				} else if !strings.Contains(x.dir.low, s) {
					continue next
				}
			}
			if hit == 0 {
				continue
			}
			// The very name that was typed, with or without its ending.
			if t, ok := strings.CutPrefix(x.low, whole); ok && (t == "" || t[0] == '.' && strings.LastIndexByte(t, '.') == 0) {
				top = append(top, x)
				continue
			}
		}
		r = append(r, x)
	}
	return append(top, r...)
}

// Find answers the search screen. have holds the paths that are chosen already.
func (f *Finder) Find(m M, have map[string]bool) M {
	if m.is("fresh") {
		f.Look()
	}
	// Asked before the search: an answer that says the look is over holds all that it found.
	busy, known, seen := false, true, 0
	f.mu.Lock()
	for _, s := range f.shelves {
		s.mu.Lock()
		busy, known = busy || s.busy, known && s.done
		seen += len(s.list)
		s.mu.Unlock()
	}
	f.mu.Unlock()
	v := f.version.Load()
	l := f.all(m)
	r := []M{}
	from, n := int(m.num("from")), 90
	if _, ok := m["n"]; ok {
		n = int(m.num("n"))
	}
	for i := from; i < min(len(l), from+n); i++ {
		x := l[i]
		o := M{"key": "f:" + x.path(), "name": x.name, "size": x.size, "time": x.time, "kind": x.kind, "at": x.dir.path}
		if have[x.path()] {
			o["on"] = true
		}
		r = append(r, o)
	}
	return M{"items": r, "total": len(l), "v": v, "busy": busy, "known": known, "seen": seen}
}
