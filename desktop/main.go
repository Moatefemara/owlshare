// OWLSHARE for laptops. by OWLEMAR
package main

import (
	"context"
	"crypto/rand"
	"embed"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"io/fs"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"owlshare/owl"
)

// Version is the version people see.
const Version = "1.3"

//go:embed all:web
var web embed.FS

// machine is this laptop, as the engine and the app see it.
type machine struct {
	app  *owl.App
	e    *owl.Engine
	ears sync.Map
	n    atomic.Int64
	wake chan bool
	last atomic.Int64
	show func()
	ding func()

	drops sync.Map
	pics  string

	early sync.Once
	pmu   sync.Mutex
	pat   time.Time
	plist []owl.M
	extra
}

func (m *machine) Data() string           { return dataDir() }
func (m *machine) Free(d string) int64    { return owl.FreeSpace(near(d)) }
func (m *machine) MaxFile(d string) int64 { return owl.FileLimit(near(d)) }
func (m *machine) Type() string           { return "laptop" }
func (m *machine) Extra(*owl.Link, owl.M) {}

// near is the closest folder that is really there.
func near(d string) string {
	for {
		if _, err := os.Stat(d); err == nil {
			return d
		}
		p := filepath.Dir(d)
		if p == d {
			return d
		}
		d = p
	}
}

func (m *machine) Save() string {
	if m.e != nil {
		if s := m.e.Store.Get("save"); s != "" {
			return s
		}
	}
	return filepath.Join(downloads(), "OWLSHARE")
}

func (m *machine) Arrived([]string) {}

// State adds what this machine knows to the picture.
func (m *machine) State(s owl.M) {
	m.own(s)
	m.pmu.Lock()
	defer m.pmu.Unlock()
	if time.Since(m.pat) > 5*time.Second {
		m.plist, m.pat = m.places(), time.Now()
	}
	s["roots"], s["pics"] = m.plist, "http://"+m.pics
}

func (m *machine) Changed() {
	select {
	case m.wake <- true:
	default:
	}
}

// tell sends the picture to every open window, a few times a second at most.
func (m *machine) tell() {
	asked := map[string]bool{}
	for range m.wake {
		s := m.app.State()
		b, _ := json.Marshal(s)
		m.ears.Range(func(k, _ any) bool {
			select {
			case k.(chan []byte) <- b:
			default:
			}
			return true
		})
		// Someone wants to send something: come forward.
		for _, j := range s["jobs"].([]owl.M) {
			if id := j["id"].(string); j["out"] == false && j["state"] == "ask" && !asked[id] {
				asked[id] = true
				if m.ding != nil {
					go m.ding()
				}
			}
		}
		time.Sleep(110 * time.Millisecond)
	}
}

// Do handles the words that only this machine can.
func (m *machine) Do(w string, a owl.M) (any, error) {
	str := func(k string) string { s, _ := a[k].(string); return s }
	switch w {
	case "native-pick":
		l, err := pick(str("k") == "dirs")
		if err != nil {
			return 0, nil
		}
		n := 0
		for _, p := range l {
			if m.app.Add(owl.Item{Path: p}) {
				n++
			}
		}
		return n, nil
	case "choose-save":
		if d, err := pickOne(m.Save()); err == nil && d != "" {
			m.e.Store.Put("save", d)
			m.Changed()
		}
		return nil, nil
	case "open":
		return nil, open(str("path"))
	case "reveal":
		return nil, reveal(str("path"))
	case "link":
		if u, err := url.Parse(str("url")); err == nil && (u.Scheme == "http" || u.Scheme == "https") {
			return nil, open(u.String())
		}
		return nil, owl.Told("error")
	case "drop-done":
		d, _ := m.drops.Load(str("b"))
		if d != nil {
			l, _ := os.ReadDir(d.(string))
			for _, x := range l {
				m.app.Add(owl.Item{Path: filepath.Join(d.(string), x.Name())})
			}
		}
		return nil, nil
	}
	return m.special(w, a)
}

func (m *machine) serve() (string, error) {
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return "", err
	}
	host := ln.Addr().String()
	// Small pictures come from an address of their own, so that a page full of them never holds up a search.
	pics, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return "", err
	}
	m.pics = pics.Addr().String()
	k := make([]byte, 16)
	rand.Read(k)
	key := hex.EncodeToString(k)
	pages, _ := fs.Sub(web, "web")
	files := http.FileServerFS(pages)
	mux := http.NewServeMux()
	mux.HandleFunc("GET /", func(w http.ResponseWriter, r *http.Request) {
		if strings.HasSuffix(r.URL.Path, ".apk") {
			http.NotFound(w, r)
			return
		}
		w.Header().Set("Cache-Control", "no-cache")
		files.ServeHTTP(w, r)
	})
	mux.HandleFunc("POST /api/{word}", func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("x-owl") != key {
			w.WriteHeader(403)
			return
		}
		if r.PathValue("word") == "drop" {
			m.drop(w, r)
			return
		}
		b, err := io.ReadAll(io.LimitReader(r.Body, 64<<20))
		if err != nil {
			return
		}
		w.Header().Set("Content-Type", "application/json")
		w.Write(m.app.Call(r.PathValue("word"), b))
	})
	mux.HandleFunc("GET /events", func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Query().Get("k") != key {
			w.WriteHeader(403)
			return
		}
		w.Header().Set("Content-Type", "text/event-stream")
		c := make(chan []byte, 2)
		m.ears.Store(c, true)
		m.n.Add(1)
		// The drives are looked through while the opening picture shows, so that the first search finds them known.
		if !slices.Contains(os.Args, "--quiet") {
			m.early.Do(func() { go m.app.Find.Look() })
		}
		m.last.Store(time.Now().UnixMilli())
		defer func() { m.ears.Delete(c); m.n.Add(-1); m.last.Store(time.Now().UnixMilli()) }()
		f, _ := w.(http.Flusher)
		m.Changed()
		for {
			select {
			case b := <-c:
				if _, err := fmt.Fprintf(w, "data: %s\n\n", b); err != nil {
					return
				}
			case <-time.After(15 * time.Second):
				if _, err := io.WriteString(w, ": \n\n"); err != nil {
					return
				}
			case <-r.Context().Done():
				return
			}
			f.Flush()
		}
	})
	mux.HandleFunc("GET /thumb", func(w http.ResponseWriter, r *http.Request) {
		var b []byte
		if r.URL.Query().Get("t") == key {
			b = small(strings.TrimPrefix(r.URL.Query().Get("k"), "f:"))
		}
		if b == nil {
			w.WriteHeader(404)
			return
		}
		w.Header().Set("Content-Type", "image/jpeg")
		w.Header().Set("Cache-Control", "max-age=600")
		w.Write(b)
	})
	// The windows of a second start hand over what they were given.
	mux.HandleFunc("POST /start", func(w http.ResponseWriter, r *http.Request) {
		var l []string
		if r.Header.Get("x-owl") != key || json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&l) != nil {
			w.WriteHeader(403)
			return
		}
		m.given(l)
		if m.show != nil {
			m.show()
		}
	})
	srv := &http.Server{Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		// Only this machine's own window may talk here, whatever name a web page gives this address.
		if r.Host != host && (r.Host != m.pics || r.URL.Path != "/thumb") {
			w.WriteHeader(403)
			return
		}
		mux.ServeHTTP(w, r)
	})}
	go srv.Serve(ln)
	go srv.Serve(pics)
	u := "http://" + host + "/"
	b, _ := json.Marshal([]string{u, key})
	os.WriteFile(filepath.Join(dataDir(), "running.json"), b, 0o600)
	return u + "#k=" + key, nil
}

// given adds paths that came from a right click or the command line.
func (m *machine) given(l []string) {
	for _, p := range l {
		if !strings.HasPrefix(p, "--") {
			if a, err := filepath.Abs(p); err == nil {
				m.app.Add(owl.Item{Path: a})
			}
		}
	}
}

// drop takes what was dropped on a plain browser window, which can't say where things are.
func (m *machine) drop(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	b := q.Get("b")
	if len(b) == 0 || len(b) > 20 || strings.ContainsAny(b, `/\.`) {
		w.WriteHeader(400)
		return
	}
	d := filepath.Join(dataDir(), "dropped", b)
	m.drops.Store(b, d)
	rel := filepath.Clean("/" + strings.ReplaceAll(q.Get("p"), `\`, "/"))
	p := filepath.Join(d, rel)
	if strings.HasSuffix(q.Get("p"), "/") {
		os.MkdirAll(p, 0o755)
		return
	}
	os.MkdirAll(filepath.Dir(p), 0o755)
	f, err := os.Create(p)
	if err == nil {
		_, err = io.Copy(f, r.Body)
		f.Close()
	}
	if err != nil {
		w.WriteHeader(500)
		return
	}
	var t int64
	fmt.Sscan(q.Get("t"), &t)
	if t > 0 {
		os.Chtimes(p, time.UnixMilli(t), time.UnixMilli(t))
	}
}

// handOver gives this start's paths to a window that is already open.
func handOver(args []string) bool {
	b, err := os.ReadFile(filepath.Join(dataDir(), "running.json"))
	var l []string
	if err != nil || json.Unmarshal(b, &l) != nil || len(l) != 2 {
		return false
	}
	var full []string
	for _, a := range args {
		if !strings.HasPrefix(a, "--") {
			a, _ = filepath.Abs(a)
		}
		full = append(full, a)
	}
	if full == nil {
		full = []string{}
	}
	j, _ := json.Marshal(full)
	ctx, stop := context.WithTimeout(context.Background(), 2*time.Second)
	defer stop()
	r, err := http.NewRequestWithContext(ctx, "POST", l[0]+"start", strings.NewReader(string(j)))
	if err != nil {
		return false
	}
	r.Header.Set("x-owl", l[1])
	a, err := (&http.Client{Transport: &http.Transport{}}).Do(r)
	if err != nil {
		return false
	}
	a.Body.Close()
	return a.StatusCode == 200
}

func start() (*machine, string, error) {
	os.MkdirAll(dataDir(), 0o700)
	os.RemoveAll(filepath.Join(dataDir(), "dropped"))
	m := &machine{wake: make(chan bool, 1)}
	e, err := owl.New(m)
	if err != nil {
		return nil, "", err
	}
	m.e = e
	m.app = owl.NewApp(e, m)
	m.app.Ver = Version
	e.Web.Page = func(n string) ([]byte, error) { return web.ReadFile("web/" + n) }
	e.Web.APK, _ = web.ReadFile("web/OWLSHARE.apk")
	e.Web.EXE, _ = os.Executable()
	if err := e.Start(); err != nil {
		return nil, "", err
	}
	go m.tell()
	u, err := m.serve()
	return m, u, err
}

func (m *machine) end() {
	m.app.Bye()
	m.e.Close()
	os.Remove(filepath.Join(dataDir(), "running.json"))
	os.RemoveAll(filepath.Join(dataDir(), "dropped"))
}
