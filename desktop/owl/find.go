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
	// Quiet puts the thread that calls it behind everything else on the machine, or back.
	Quiet(on bool)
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
	asked   atomic.Int64 // when somebody last searched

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
	s.mu.Lock()
	first := !s.done
	s.again = false
	s.mu.Unlock()
	var (
		mu    sync.Mutex
		all   []*found
		mine  = map[string]bool{}
		early []string
		late  = []string{s.top}
		left  = 1
		wg    sync.WaitGroup
	)
	for _, p := range f.h.First() {
		if in, err := filepath.Rel(s.top, p); err == nil && in != "." && !strings.HasPrefix(in, "..") && !mine[strings.ToLower(p)] {
			mine[strings.ToLower(p)] = true
			early = append(early, p)
			left++
		}
	}
	// take gives the next folder: those under the first ones before all others.
	take := func() (p string, own, ok bool) {
		mu.Lock()
		defer mu.Unlock()
		if n := len(early); n > 0 {
			p, early = early[n-1], early[:n-1]
			return p, true, true
		}
		if n := len(late); n > 0 {
			p, late = late[n-1], late[:n-1]
			return p, false, true
		}
		return "", false, false
	}
	work := func(k int) {
		defer wg.Done()
		// The thread may be made a quiet one, so it stays with this work and ends with it.
		runtime.LockOSThread()
		quiet := false
		for {
			// While nobody is searching, one alone goes on, and in the background: the laptop belongs to the person.
			hurry := time.Now().UnixMilli()-f.asked.Load() < 3000
			if quiet == hurry {
				quiet = !hurry
				f.h.Quiet(quiet)
			}
			p, own, ok := "", false, false
			if hurry || k == 0 {
				p, own, ok = take()
			}
			if !ok {
				mu.Lock()
				over := left == 0
				mu.Unlock()
				if over {
					return
				}
				time.Sleep(4 * time.Millisecond)
				continue
			}
			got, next := f.read(s.top, p)
			mu.Lock()
			all = append(all, got...)
			for _, x := range next {
				if mine[strings.ToLower(x)] {
					continue
				}
				left++
				if own {
					early = append(early, x)
				} else {
					late = append(late, x)
				}
			}
			left--
			if first {
				s.mu.Lock()
				s.list = all
				s.mu.Unlock()
			}
			mu.Unlock()
		}
	}
	n := min(8, max(4, runtime.NumCPU()/2))
	wg.Add(n)
	for k := range n {
		go work(k)
	}
	wg.Wait()
	s.mu.Lock()
	defer s.mu.Unlock()
	s.list, s.done, s.busy, s.at = all, true, s.again, time.Now()
	f.version.Add(1)
	return s.again
}

// read gives what one folder holds, and the folders in it.
func (f *Finder) read(top, p string) (got []*found, next []string) {
	l, _ := os.ReadDir(p)
	in, _ := filepath.Rel(top, p)
	if in == "." {
		in = ""
	}
	d := &folder{p, Fold(in)}
	for _, x := range l {
		n := x.Name()
		if strings.HasPrefix(n, ".") || n == "node_modules" || !x.IsDir() && !ordinary(x.Type()) {
			continue
		}
		at := filepath.Join(p, n)
		fi, err := x.Info()
		if err != nil || f.h.Skip(at, fi) {
			continue
		}
		o := &found{dir: d, name: n, low: n, kind: "dir", time: fi.ModTime().UnixMilli()}
		if low := Fold(n); low != n {
			o.low = low
		}
		if x.IsDir() {
			next = append(next, at)
		} else {
			o.kind, o.size = kindOfFile(n), fi.Size()
		}
		got = append(got, o)
	}
	return got, next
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
	f.asked.Store(time.Now().UnixMilli())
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
