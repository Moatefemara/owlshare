package owl

import (
	"errors"
	"io"
	"os"
	"path/filepath"
	"strings"
)

// Item is one thing to send: a path, and the name it should go by if that differs.
type Item struct {
	Path string `json:"path"`
	As   string `json:"as,omitempty"`
}

func (i Item) name() string {
	if i.As != "" {
		return i.As
	}
	n := filepath.Base(i.Path)
	if v := filepath.VolumeName(i.Path); v != "" && (n == `\` || n == "." || n == v) {
		return "Disk " + strings.TrimSuffix(v, ":")
	}
	if n == string(filepath.Separator) {
		return "Disk"
	}
	return n
}

// Source walks what was chosen into a Manifest and opens files for reading.
type Source struct {
	items   []Item
	m       *Manifest
	base    []string // for top entries only
	skipped []string
}

func (s *Source) scan(tick func(*Manifest) bool) error {
	s.m = &Manifest{}
	m := s.m
	used := map[string]bool{}
	type open struct {
		at   int
		path string
	}
	var q []open
	for _, it := range s.items {
		fi, err := os.Stat(it.Path)
		if err != nil {
			s.skipped = append(s.skipped, it.name())
			continue
		}
		nm := it.name()
		for k := 2; used[strings.ToLower(nm)]; k++ {
			nm = numbered(it.name(), k, fi.IsDir())
		}
		used[strings.ToLower(nm)] = true
		if fi.IsDir() {
			q = append(q, open{m.add(0, nm, isDir, fi.ModTime().UnixMilli()), it.Path})
		} else if ordinary(fi.Mode()) {
			m.add(0, nm, fi.Size(), fi.ModTime().UnixMilli())
		} else {
			s.skipped = append(s.skipped, nm)
			continue
		}
		s.base = append(s.base, it.Path)
	}
	for k := 0; k < len(q); k++ {
		d := q[k]
		q[k].path = ""
		l, err := os.ReadDir(d.path)
		if err != nil {
			s.skipped = append(s.skipped, m.path(d.at, "/"))
			if len(l) == 0 {
				continue
			}
		}
		for _, x := range l {
			p := filepath.Join(d.path, x.Name())
			fi, err := x.Info()
			if err == nil && (fi.Mode()&os.ModeSymlink != 0 || fi.Mode()&os.ModeIrregular != 0 && !fi.IsDir()) {
				// A link to a file is sent as the file. One to a folder could lead back to where it stands.
				fi, err = os.Stat(p)
				if err == nil && fi.IsDir() {
					err = errors.New("link")
				}
			}
			switch {
			case err != nil:
				s.skipped = append(s.skipped, m.path(d.at, "/")+"/"+x.Name())
			case fi.IsDir():
				q = append(q, open{m.add(d.at+1, x.Name(), isDir, fi.ModTime().UnixMilli()), p})
			case ordinary(fi.Mode()):
				m.add(d.at+1, x.Name(), fi.Size(), fi.ModTime().UnixMilli())
			default:
				s.skipped = append(s.skipped, m.path(d.at, "/")+"/"+x.Name())
			}
		}
		if tick != nil && !tick(m) {
			return io.ErrClosedPipe
		}
	}
	m.plan()
	return nil
}

// ordinary says whether this is a file with contents. Windows calls the files that a cloud folder keeps irregular, and they open like any other.
func ordinary(m os.FileMode) bool {
	return m&(os.ModeType&^os.ModeIrregular) == 0
}

func (s *Source) file(i int) string {
	t := s.m.top(i)
	if t == i {
		return s.base[t]
	}
	rel := s.m.path(i, string(filepath.Separator))
	return filepath.Join(s.base[t], rel[len(s.m.e[t].name)+1:])
}

func (s *Source) open(i int) (*os.File, error) { return os.Open(s.file(i)) }
