package owl

import (
	"archive/zip"
	"bufio"
	"encoding/hex"
	"errors"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// Web is a small web server for devices that don't have the app: they fetch the app itself, or files, in their browser.
type Web struct {
	e *Engine
	// Page gives a page or picture by name.
	Page func(string) ([]byte, error)
	// APK is the Android app, if this program carries it.
	APK []byte
	// EXE is the path of this program, for other laptops.
	EXE string

	mu         sync.Mutex
	app        bool
	key        string
	src        *Source
	text       string
	batch      map[string]string
	sent, got  atomic.Int64
	took, apps atomic.Int64
	seen       atomic.Int64
	srv        *http.Server
	ln         *oneByOne
}

// oneByOne hands connections that turned out to be a browser's to the standard web server.
type oneByOne struct{ ch chan net.Conn }

func (o *oneByOne) Accept() (net.Conn, error) {
	c, ok := <-o.ch
	if !ok {
		return nil, net.ErrClosed
	}
	return c, nil
}
func (o *oneByOne) Close() error   { return nil }
func (o *oneByOne) Addr() net.Addr { return &net.TCPAddr{} }

type putBack struct {
	net.Conn
	r io.Reader
}

func (p putBack) Read(b []byte) (int, error) { return p.r.Read(b) }

func (w *Web) serve(c net.Conn, first []byte) {
	w.mu.Lock()
	if w.srv == nil {
		w.ln = &oneByOne{make(chan net.Conn)}
		w.srv = &http.Server{Handler: w, ReadHeaderTimeout: 20 * time.Second, IdleTimeout: time.Minute}
		go w.srv.Serve(w.ln)
	}
	ln := w.ln
	w.mu.Unlock()
	ln.ch <- putBack{c, io.MultiReader(strings.NewReader(string(first)), c)}
}

// Open starts a browser session, or changes what it hands out, and gives its key.
func (w *Web) Open(what []Item, text string) (string, error) {
	var s *Source
	if len(what) > 0 {
		s = &Source{items: what}
		if err := s.scan(nil); err != nil {
			return "", err
		}
	}
	w.mu.Lock()
	w.src, w.text = s, text
	if w.key == "" {
		w.key = hex.EncodeToString(random(5))
		w.sent.Store(0)
		w.got.Store(0)
		w.took.Store(0)
		w.seen.Store(0)
	}
	k := w.key
	w.mu.Unlock()
	w.e.changed()
	return k, nil
}

// Shut ends the browser session.
func (w *Web) Shut() {
	w.mu.Lock()
	w.key, w.src, w.text = "", nil, ""
	w.mu.Unlock()
	w.e.changed()
}

// App turns handing out the app on or off.
func (w *Web) App(on bool) { w.mu.Lock(); w.app = on; w.mu.Unlock(); w.e.changed() }

func (w *Web) exeSize() int64 {
	if fi, err := os.Stat(w.EXE); w.EXE != "" && err == nil {
		return fi.Size()
	}
	return 0
}

var pageName = regexp.MustCompile(`^[a-z0-9.-]+$`)

func (w *Web) page(rw http.ResponseWriter, n, typ string, code int) {
	b, err := w.Page(n)
	if err != nil || !pageName.MatchString(n) || strings.Contains(n, "..") {
		rw.WriteHeader(404)
		return
	}
	if typ == "" {
		typ = map[string]string{".png": "image/png", ".svg": "image/svg+xml", ".woff2": "font/woff2", ".js": "text/javascript; charset=utf-8", ".css": "text/css; charset=utf-8"}[filepath.Ext(n)]
	}
	rw.Header().Set("Content-Type", typ)
	rw.WriteHeader(code)
	rw.Write(b)
}

func attach(rw http.ResponseWriter, name, typ string) {
	rw.Header().Set("Content-Type", typ)
	rw.Header().Set("Content-Disposition", "attachment; filename*=UTF-8''"+url.PathEscape(name))
}

func reply(rw http.ResponseWriter, code int, v any) {
	rw.Header().Set("Content-Type", "application/json")
	rw.WriteHeader(code)
	rw.Write(toJSON(v))
}

type counted struct {
	io.ReadSeeker
	w *Web
}

func (c counted) Read(b []byte) (int, error) {
	n, err := c.ReadSeeker.Read(b)
	c.w.sent.Add(int64(n))
	c.w.seen.Store(time.Now().UnixMilli())
	return n, err
}

func (w *Web) ServeHTTP(rw http.ResponseWriter, r *http.Request) {
	h := rw.Header()
	h.Set("X-Content-Type-Options", "nosniff")
	h.Set("Referrer-Policy", "no-referrer")
	h.Set("Cache-Control", "no-store")
	w.mu.Lock()
	key, app, src, text := w.key, w.app, w.src, w.text
	w.mu.Unlock()
	p := r.URL.Path
	get := r.Method == "GET" || r.Method == "HEAD"
	if key != "" && strings.HasPrefix(p, "/s/"+key+"/") {
		w.seen.Store(time.Now().UnixMilli())
		w.session(rw, r, p[len(key)+4:], get, src, text)
		return
	}
	if !get {
		rw.WriteHeader(405)
		return
	}
	html := "text/html; charset=utf-8"
	switch {
	case p == "/":
		w.page(rw, "get.html", html, 200)
	case p == "/info":
		o := M{"name": w.e.Name(), "app": app, "pc": 0, "size": 0}
		if app {
			o["pc"], o["size"] = w.exeSize(), len(w.APK)
		}
		reply(rw, 200, o)
	case strings.HasPrefix(p, "/page/"):
		w.page(rw, p[6:], "", 200)
	case app && p == "/OWLSHARE.apk" && len(w.APK) > 0:
		attach(rw, "OWLSHARE.apk", "application/vnd.android.package-archive")
		http.ServeContent(rw, r, "", time.Time{}, strings.NewReader(string(w.APK)))
		if r.Method == "GET" && r.Header.Get("Range") == "" {
			w.apps.Add(1)
			w.e.changed()
		}
	case app && p == "/OWLSHARE.exe" && w.exeSize() > 0:
		if f, err := os.Open(w.EXE); err == nil {
			defer f.Close()
			attach(rw, "OWLSHARE.exe", "application/octet-stream")
			http.ServeContent(rw, r, "", time.Time{}, f)
			w.apps.Add(1)
			w.e.changed()
		}
	default:
		w.page(rw, "get.html", html, 404)
	}
}

func (w *Web) session(rw http.ResponseWriter, r *http.Request, p string, get bool, s *Source, text string) {
	switch {
	case get && p == "":
		w.page(rw, "web.html", "text/html; charset=utf-8", 200)
	case get && p == "list":
		a := []M{}
		if s != nil {
			for i := range s.m.e {
				if !s.m.dir(i) {
					a = append(a, M{"i": i, "p": s.m.path(i, "/"), "s": s.m.e[i].size})
				}
			}
		}
		reply(rw, 200, M{"name": w.e.Name(), "text": text, "files": a})
	case get && strings.HasPrefix(p, "f/") && s != nil:
		n, _, _ := strings.Cut(p[2:], "/")
		i, err := strconv.Atoi(n)
		if err != nil || i < 0 || i >= len(s.m.e) || s.m.dir(i) {
			rw.WriteHeader(404)
			return
		}
		f, err := s.open(i)
		if err != nil {
			rw.WriteHeader(404)
			return
		}
		defer f.Close()
		attach(rw, s.m.e[i].name, "application/octet-stream")
		http.ServeContent(rw, r, "", time.Time{}, counted{f, w})
		w.took.Add(1)
		w.e.changed()
	case get && p == "all.zip" && s != nil:
		attach(rw, "OWLSHARE.zip", "application/zip")
		if r.Method == "HEAD" {
			return
		}
		z := zip.NewWriter(rw)
		for i, x := range s.m.e {
			n := s.m.path(i, "/")
			if s.m.dir(i) {
				n += "/"
			}
			o, err := z.CreateHeader(&zip.FileHeader{Name: n, Method: zip.Store, Modified: time.UnixMilli(x.time)})
			if err != nil {
				return
			}
			if s.m.dir(i) {
				continue
			}
			f, err := s.open(i)
			if err != nil {
				continue
			}
			_, err = io.Copy(o, counted{f, w})
			f.Close()
			if err != nil {
				return
			}
		}
		z.Close()
		w.took.Add(1)
		w.e.changed()
	case r.Method == "POST" && p == "text":
		b, err := io.ReadAll(io.LimitReader(r.Body, 4<<20))
		if err != nil {
			return
		}
		t := string(b)
		j := newRecv(w.e, hex.EncodeToString(random(16)))
		j.peer, j.pt, j.text = "web", "web", &t
		w.e.put(j.Job)
		j.set(Done, "")
		reply(rw, 200, M{})
	case r.Method == "POST" && p == "up":
		if err := w.up(rw, r); err != nil {
			w.e.note("up", err)
			if errors.Is(err, errNoRoom) {
				reply(rw, 507, M{"why": "space"})
			} else if errors.Is(err, errFat) {
				reply(rw, 507, M{"why": "fat"})
			} else {
				rw.WriteHeader(500)
			}
		}
	default:
		rw.WriteHeader(404)
	}
}

var errNoRoom, errFat = errors.New("no room"), errors.New("file too large for the disk")

func (w *Web) up(rw http.ResponseWriter, r *http.Request) error {
	rel, n := r.URL.Query().Get("p"), r.ContentLength
	if n < 0 || rel == "" {
		return errList
	}
	dir := w.e.env.Save()
	os.MkdirAll(dir, 0o755)
	if w.e.env.Free(dir) < n+8<<20 {
		return errNoRoom
	}
	if n > w.e.env.MaxFile(dir) {
		return errFat
	}
	at, top, inside, err := w.place(dir, rel, r.URL.Query().Get("b"))
	if err != nil {
		return err
	}
	if err := receive(at, r.Body, n, r.URL.Query().Get("t"), func(k int) { w.got.Add(int64(k)); w.seen.Store(time.Now().UnixMilli()) }); err != nil {
		return err
	}
	w.e.env.Arrived([]string{at})
	if !inside || r.URL.Query().Has("first") {
		o := M{"id": hex.EncodeToString(random(16)), "out": false, "peer": "web", "pt": "web", "state": Done, "title": filepath.Base(top), "bytes": n, "done": n, "files": 1,
			"began": time.Now().UnixMilli(), "ended": time.Now().UnixMilli(), "places": []string{top}}
		if inside {
			o["bytes"] = 0
		}
		w.e.Store.log(o)
	}
	w.e.changed()
	reply(rw, 200, M{})
	return nil
}

// place finds a free name for something a browser sends. Files of one folder that come together stay together.
func (w *Web) place(dir, rel, batch string) (at, top string, inside bool, err error) {
	var parts []string
	for _, x := range strings.Split(rel, "/") {
		if x != "" {
			parts = append(parts, safe(x, 240))
		}
	}
	if len(parts) == 0 {
		return "", "", false, errList
	}
	inside = len(parts) > 1
	w.mu.Lock()
	defer w.mu.Unlock()
	k := batch + "/" + parts[0]
	if top = w.batch[k]; top == "" || !inside {
		for i := 1; ; i++ {
			n := parts[0]
			if i > 1 {
				n = numbered(n, i, inside)
			}
			top = filepath.Join(dir, n)
			if _, e := os.Lstat(top); e == nil {
				continue
			}
			if _, e := os.Lstat(top + ".part"); e == nil {
				continue
			}
			break
		}
		if inside {
			if err = os.MkdirAll(top, 0o755); err != nil {
				return
			}
			w.batch[k] = top
		} else if err = os.WriteFile(top+".part", nil, 0o644); err != nil {
			return
		}
	}
	at = filepath.Join(append([]string{top}, parts[1:]...)...)
	err = os.MkdirAll(filepath.Dir(at), 0o755)
	return
}

func receive(at string, in io.Reader, n int64, stamp string, count func(int)) error {
	part := at + ".part"
	f, err := os.Create(part)
	if err != nil {
		return err
	}
	b := make([]byte, 256<<10)
	r := bufio.NewReaderSize(io.LimitReader(in, n), 1<<20)
	var got int64
	for got < n {
		k, e := r.Read(b)
		if k > 0 {
			if _, err = f.Write(b[:k]); err != nil {
				break
			}
			got += int64(k)
			count(k)
		}
		if e != nil {
			break
		}
	}
	f.Close()
	if err == nil && got < n {
		err = io.ErrUnexpectedEOF
	}
	if t, e := strconv.ParseInt(stamp, 10, 64); e == nil && err == nil {
		os.Chtimes(part, time.UnixMilli(t), time.UnixMilli(t))
	}
	if err == nil && !move(part, at) {
		err = errList
	}
	if err != nil {
		os.Remove(part)
	}
	return err
}
