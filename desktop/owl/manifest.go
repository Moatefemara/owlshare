package owl

import (
	"bytes"
	"compress/flate"
	"compress/zlib"
	"encoding/binary"
	"errors"
	"io"
	"strconv"
	"strings"
	"unicode/utf8"
)

const (
	unitSize = 4 << 20
	small    = 1 << 20
	bundle   = 512
	isDir    = -1
)

type entry struct {
	name   string
	parent int32
	size   int64
	time   int64
}

type unit struct {
	f, end int32
	off    int64
	n      int32
}

// Manifest lists what is being sent, in order: a folder's own entries always stand together.
type Manifest struct {
	e           []entry
	files, dirs int
	bytes       int64
	u           []unit
}

func (m *Manifest) add(parent int, name string, size, time int64) int {
	if time < 0 {
		time = 0
	}
	m.e = append(m.e, entry{name, int32(parent), size, time})
	if size == isDir {
		m.dirs++
	} else {
		m.files++
		m.bytes += size
	}
	return len(m.e) - 1
}

func (m *Manifest) dir(i int) bool { return m.e[i].size == isDir }

func (m *Manifest) path(i int, sep string) string {
	s := m.e[i].name
	for p := m.e[i].parent; p != 0; p = m.e[p-1].parent {
		s = m.e[p-1].name + sep + s
	}
	return s
}

func (m *Manifest) top(i int) int {
	for m.e[i].parent != 0 {
		i = int(m.e[i].parent) - 1
	}
	return i
}

func (m *Manifest) pack() []byte {
	o := binary.AppendUvarint(nil, uint64(len(m.e)))
	for _, x := range m.e {
		if x.size == isDir {
			o = append(o, 1)
		} else {
			o = append(o, 0)
		}
		o = binary.AppendUvarint(o, uint64(x.parent))
		o = binary.AppendUvarint(o, uint64(len(x.name)))
		o = append(o, x.name...)
		if x.size != isDir {
			o = binary.AppendUvarint(o, uint64(x.size))
		}
		o = binary.AppendUvarint(o, uint64(x.time))
	}
	return o
}

var errList = errors.New("bad list")

func unpack(b []byte) (*Manifest, error) {
	bad := false
	num := func() int64 {
		v, k := binary.Uvarint(b)
		if k <= 0 || int64(v) < 0 {
			bad = true
			return 0
		}
		b = b[k:]
		return int64(v)
	}
	m := &Manifest{}
	n := num()
	for i := int64(0); i < n && !bad; i++ {
		if len(b) == 0 || b[0] > 1 {
			return nil, errList
		}
		d := b[0] == 1
		b = b[1:]
		p, l := num(), num()
		if bad || p > int64(len(m.e)) || p > 0 && !m.dir(int(p)-1) || l > 4096 || l > int64(len(b)) {
			return nil, errList
		}
		name := strings.ToValidUTF8(string(b[:l]), "_")
		b = b[l:]
		size := int64(isDir)
		if !d {
			size = num()
		}
		m.add(int(p), name, size, num())
	}
	if bad || len(b) != 0 || m.bytes < 0 {
		return nil, errList
	}
	return m, nil
}

func squeeze(b []byte) []byte {
	var o bytes.Buffer
	w, _ := zlib.NewWriterLevel(&o, flate.BestSpeed)
	w.Write(b)
	w.Close()
	return o.Bytes()
}

func unsqueeze(b []byte, max int64) ([]byte, error) {
	r, err := zlib.NewReader(bytes.NewReader(b))
	if err != nil {
		return nil, err
	}
	o, err := io.ReadAll(io.LimitReader(r, max+1))
	if err == nil && int64(len(o)) > max {
		err = errList
	}
	return o, err
}

// plan cuts the work into units. Both sides work it out alike from the same list.
func (m *Manifest) plan() {
	m.u = nil
	from, cnt, sum := -1, 0, int64(0)
	end := func(i int) {
		if from >= 0 {
			m.u = append(m.u, unit{int32(from), int32(i), 0, int32(sum)})
		}
		from, cnt, sum = -1, 0, 0
	}
	for i := range m.e {
		s := m.e[i].size
		if s <= 0 {
			continue
		}
		if s >= small {
			end(i)
			for o := int64(0); o < s; o += unitSize {
				m.u = append(m.u, unit{int32(i), int32(i + 1), o, int32(min(unitSize, s-o))})
			}
			continue
		}
		if from >= 0 && (cnt == bundle || sum+s > unitSize) {
			end(i)
		}
		if from < 0 {
			from = i
		}
		cnt++
		sum += s
	}
	end(len(m.e))
}

func (m *Manifest) big(i int32) bool { return m.e[i].size >= small }

var devices = map[string]bool{"con": true, "prn": true, "aux": true, "nul": true, "com1": true, "com2": true, "com3": true, "com4": true, "com5": true, "com6": true, "com7": true, "com8": true, "com9": true,
	"lpt1": true, "lpt2": true, "lpt3": true, "lpt4": true, "lpt5": true, "lpt6": true, "lpt7": true, "lpt8": true, "lpt9": true}

// safe makes a name that every system will take.
func safe(s string, max int) string {
	r := []rune(strings.ToValidUTF8(s, "_"))
	for i, c := range r {
		if c < 32 || c == 127 || strings.ContainsRune("<>:\"/\\|?*", c) {
			r[i] = '_'
		}
	}
	for i := len(r) - 1; i >= 0 && (r[i] == '.' || r[i] == ' '); i-- {
		r[i] = '_'
	}
	if len(r) == 0 {
		return "_"
	}
	t := string(r)
	stem, _, _ := strings.Cut(t, ".")
	if devices[strings.ToLower(strings.TrimSpace(stem))] {
		t = "_" + t
	}
	// The folder where unfinished work waits is nobody else's.
	if strings.HasPrefix(strings.ToLower(t), partDir) {
		t = "_" + t
	}
	return cutName(t, max)
}

func cutName(s string, max int) string {
	if len(s) <= max {
		return s
	}
	ext := ""
	if d := strings.LastIndexByte(s, '.'); d > 0 && utf8.RuneCountInString(s[d:]) <= 12 {
		ext = s[d:]
	}
	st := s[:len(s)-len(ext)]
	for len(st) > max-len(ext) {
		_, k := utf8.DecodeLastRuneInString(st)
		st = st[:len(st)-k]
	}
	return st + ext
}

func numbered(s string, k int, dir bool) string {
	d := -1
	if !dir {
		d = strings.LastIndexByte(s, '.')
	}
	st, ext := s, ""
	if d > 0 {
		st, ext = s[:d], s[d:]
	}
	return cutName(st, 244-len(ext)) + " (" + strconv.Itoa(k) + ")" + ext
}

// settle makes every name safe and, inside one folder, unlike the others even where capitals don't count.
func (m *Manifest) settle() error {
	seen := map[string]bool{}
	closed := map[int32]bool{}
	cur := int32(-1)
	for i := range m.e {
		x := &m.e[i]
		if x.parent != cur {
			if closed[x.parent] {
				return errList
			}
			cur = x.parent
			closed[cur] = true
			clear(seen)
		}
		nm := safe(x.name, 240)
		t := nm
		for k := 2; seen[strings.ToLower(t)]; k++ {
			t = numbered(nm, k, x.size == isDir)
		}
		seen[strings.ToLower(t)] = true
		x.name = t
	}
	return nil
}
