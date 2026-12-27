package main

import (
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"syscall"
	"time"
	"unsafe"

	"github.com/wailsapp/go-webview2/pkg/edge"
	"github.com/wailsapp/go-webview2/webviewloader"
	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"

	"owlshare/owl"
)

var (
	user32   = windows.NewLazySystemDLL("user32.dll")
	shell32  = windows.NewLazySystemDLL("shell32.dll")
	kernel32 = windows.NewLazySystemDLL("kernel32.dll")
	dwmapi   = windows.NewLazySystemDLL("dwmapi.dll")
	gdi32    = windows.NewLazySystemDLL("gdi32.dll")
)

func call(l *windows.LazyDLL, n string, a ...uintptr) uintptr {
	p := l.NewProc(n)
	if p.Find() != nil {
		return 0
	}
	r, _, _ := p.Call(a...)
	return r
}

func u16(s string) uintptr { p, _ := windows.UTF16PtrFromString(s); return uintptr(unsafe.Pointer(p)) }

type point struct{ x, y int32 }
type msg struct {
	hwnd    uintptr
	message uint32
	w, l    uintptr
	time    uint32
	pt      point
	_       uint32
}
type wndClass struct {
	size, style               uint32
	proc                      uintptr
	clsExtra, wndExtra        int32
	inst, icon, cursor, brush uintptr
	menu, name                uintptr
	small                     uintptr
}
type minmax struct{ reserved, maxSize, maxPos, minTrack, maxTrack point }

type notifyIcon struct {
	size             uint32
	hwnd             uintptr
	id, flags, msg   uint32
	icon             uintptr
	tip              [128]uint16
	state, stateMask uint32
	info             [256]uint16
	version          uint32
	title            [64]uint16
	infoFlags        uint32
	guid             windows.GUID
	balloon          uintptr
}

const (
	wmDestroy, wmSize, wmClose, wmMove, wmActivate, wmGetMinMax, wmCommand = 2, 5, 16, 3, 6, 0x24, 0x111
	wmApp                                                                  = 0x8000
	wmTray                                                                 = wmApp + 1
	wmShow                                                                 = wmApp + 2
	wmDing                                                                 = wmApp + 3
	wmRun                                                                  = wmApp + 4
)

type window struct {
	m    *machine
	h    uintptr
	c    *edge.Chromium
	jobs chan func()
	tray notifyIcon
	icon uintptr
	ok   bool
}

func (w *window) later(f func()) { w.jobs <- f; call(user32, "PostMessageW", w.h, wmRun, 0, 0) }

func (w *window) front() {
	call(user32, "ShowWindow", w.h, 9)
	call(user32, "SetForegroundWindow", w.h)
}

func (w *window) addTray() {
	w.tray = notifyIcon{hwnd: w.h, id: 1, flags: 1 | 2 | 4, msg: wmTray, icon: w.icon}
	w.tray.size = uint32(unsafe.Sizeof(w.tray))
	copy(w.tray.tip[:], windows.StringToUTF16("OWLSHARE"))
	call(shell32, "Shell_NotifyIconW", 0, uintptr(unsafe.Pointer(&w.tray)))
}

func (w *window) balloon(t, s string) {
	n := w.tray
	n.flags |= 0x10
	n.infoFlags = 4
	copy(n.title[:63], windows.StringToUTF16(t))
	copy(n.info[:255], windows.StringToUTF16(s))
	n.balloon = w.icon
	call(shell32, "Shell_NotifyIconW", 1, uintptr(unsafe.Pointer(&n)))
}

func (w *window) quit() {
	call(shell32, "Shell_NotifyIconW", 2, uintptr(unsafe.Pointer(&w.tray)))
	call(user32, "DestroyWindow", w.h)
}

func (w *window) menu() {
	m := call(user32, "CreatePopupMenu")
	call(user32, "AppendMenuW", m, 0, 1, u16("افتح OWLSHARE"))
	call(user32, "AppendMenuW", m, 0, 2, u16("اقفل"))
	var p point
	call(user32, "GetCursorPos", uintptr(unsafe.Pointer(&p)))
	call(user32, "SetForegroundWindow", w.h)
	call(user32, "TrackPopupMenu", m, 0, uintptr(p.x), uintptr(p.y), 0, w.h, 0)
	call(user32, "DestroyMenu", m)
}

func (w *window) proc(h uintptr, t uint32, wp, lp uintptr) uintptr {
	switch t {
	case wmSize:
		if w.ok && wp != 1 {
			w.c.Resize()
		}
	case wmMove:
		if w.ok {
			w.c.NotifyParentWindowPositionChanged()
		}
	case wmActivate:
		if w.ok && wp&0xffff != 0 {
			w.c.Focus()
		}
	case wmGetMinMax:
		d := int32(call(user32, "GetDpiForWindow", h))
		if d == 0 {
			d = 96
		}
		mm := (*minmax)(*(*unsafe.Pointer)(unsafe.Pointer(&lp)))
		mm.minTrack = point{400 * d / 96, 620 * d / 96}
		return 0
	case wmClose:
		if w.m.e.Store.Is("tray", false) {
			call(user32, "ShowWindow", h, 0)
			return 0
		}
		if w.m.e.Active() && call(user32, "MessageBoxW", h, u16("فيه نقل شغال دلوقتي. لو قفلت هيقف، وتقدر تكمّله بعدين من نفس المكان.\n\nتقفل؟"), u16("OWLSHARE"), 0x4|0x30|0x80000|0x100000) != 6 {
			return 0
		}
		w.quit()
		return 0
	case wmDestroy:
		call(user32, "PostQuitMessage", 0)
		return 0
	case wmCommand:
		if wp&0xffff == 1 {
			w.front()
		} else if wp&0xffff == 2 {
			w.quit()
		}
		return 0
	case wmTray:
		if lp&0xffff == 0x202 || lp&0xffff == 0x203 {
			w.front()
		} else if lp&0xffff == 0x205 {
			w.menu()
		}
		return 0
	case wmShow:
		w.front()
		return 0
	case wmDing:
		type flash struct {
			size  uint32
			hwnd  uintptr
			flags uint32
			n, ms uint32
		}
		f := flash{hwnd: h, flags: 3 | 12}
		f.size = uint32(unsafe.Sizeof(f))
		if call(user32, "IsWindowVisible", h) == 0 || call(user32, "IsIconic", h) != 0 {
			w.front()
		}
		call(user32, "FlashWindowEx", uintptr(unsafe.Pointer(&f)))
		w.balloon("OWLSHARE", "فيه جهاز عايز يبعتلك. افتح عشان توافق.")
		return 0
	case wmRun:
		for {
			select {
			case f := <-w.jobs:
				f()
				continue
			default:
			}
			break
		}
		return 0
	}
	return call(user32, "DefWindowProcW", h, uintptr(t), wp, lp)
}

func alert(s string) { call(user32, "MessageBoxW", 0, u16(s), u16("OWLSHARE"), 0x10|0x80000|0x100000) }

func main() {
	runtime.LockOSThread()
	quietly := false
	for _, a := range os.Args[1:] {
		quietly = quietly || a == "--quiet"
		if a == "--no-window" {
			// For tests: the engine and its screen's address, nothing on the desktop.
			m, u, err := start()
			fmt.Println("SCREEN", u, err)
			if err == nil {
				select {}
			}
			_ = m
			return
		}
	}
	if handOver(os.Args[1:]) {
		return
	}
	m, u, err := start()
	if err != nil {
		alert("مقدرتش أشغّل OWLSHARE. يمكن برنامج تاني واخد مكانه على الشبكة. أعد تشغيل اللاب وجرّب.\n\n" + err.Error())
		return
	}
	defer m.end()
	m.given(os.Args[1:])
	if v, err := webviewloader.GetAvailableCoreWebView2BrowserVersionString(""); err != nil || v == "" || !window_(m, u, quietly) {
		browser(m, u)
	}
}

// window_ shows the program in a window of its own. False means that it couldn't.
func window_(m *machine, u string, quietly bool) (ok bool) {
	w := &window{m: m, jobs: make(chan func(), 64)}
	defer func() {
		if r := recover(); r != nil {
			if owl.Loud {
				fmt.Fprintln(os.Stderr, "window", r)
			}
			if w.h != 0 {
				call(user32, "DestroyWindow", w.h)
			}
			ok = false
		}
	}()
	inst := call(kernel32, "GetModuleHandleW", 0)
	w.icon = call(user32, "LoadImageW", inst, u16("APP"), 1, 0, 0, 0x40)
	k := wndClass{proc: syscall.NewCallback(func(h uintptr, t uintptr, a, b uintptr) uintptr { return w.proc(h, uint32(t), a, b) }), inst: inst, icon: w.icon, small: w.icon,
		cursor: call(user32, "LoadCursorW", 0, 32512), brush: call(gdi32, "CreateSolidBrush", 0x00151312), name: u16("OWLSHARE")}
	k.size = uint32(unsafe.Sizeof(k))
	call(user32, "RegisterClassExW", uintptr(unsafe.Pointer(&k)))
	d := int32(call(user32, "GetDpiForSystem"))
	if d == 0 {
		d = 96
	}
	sw, sh := int32(call(user32, "GetSystemMetrics", 0)), int32(call(user32, "GetSystemMetrics", 1))
	cw, ch := min(1120*d/96, sw*94/100), min(760*d/96, sh*88/100)
	w.h = call(user32, "CreateWindowExW", 0, u16("OWLSHARE"), u16("OWLSHARE"), 0x00CF0000, uintptr((sw-cw)/2), uintptr((sh-ch)/2), uintptr(cw), uintptr(ch), 0, 0, inst, 0)
	if w.h == 0 {
		return false
	}
	one, ink := int32(1), uint32(0x00151312)
	call(dwmapi, "DwmSetWindowAttribute", w.h, 20, uintptr(unsafe.Pointer(&one)), 4)
	call(dwmapi, "DwmSetWindowAttribute", w.h, 35, uintptr(unsafe.Pointer(&ink)), 4)
	w.addTray()
	if !quietly {
		call(user32, "ShowWindow", w.h, 1)
	}
	c := edge.NewChromium()
	w.c = c
	c.DataPath = filepath.Join(dataDir(), "screen")
	if a := os.Getenv("OWL_BROWSER_ARGS"); a != "" {
		c.AdditionalBrowserArgs = strings.Fields(a)
	}
	broken := false
	c.SetErrorCallback(func(err error) {
		if owl.Loud {
			fmt.Fprintln(os.Stderr, "webview", err)
		}
		if !w.ok {
			broken = true
			call(user32, "PostQuitMessage", 0)
		}
	})
	c.MessageWithAdditionalObjectsCallback = func(s string, _ *edge.ICoreWebView2, a *edge.ICoreWebView2WebMessageReceivedEventArgs) {
		w.dropped(s, a)
	}
	c.MessageCallback = func(string, *edge.ICoreWebView2, *edge.ICoreWebView2WebMessageReceivedEventArgs) {}
	c.Embed(w.h)
	if broken {
		panic("no webview")
	}
	c.SetPermission(edge.CoreWebView2PermissionKindCamera, edge.CoreWebView2PermissionStateAllow)
	c.SetPermission(edge.CoreWebView2PermissionKindClipboardRead, edge.CoreWebView2PermissionStateAllow)
	c.SetBackgroundColour(0x12, 0x13, 0x15, 255)
	if s, err := c.GetSettings(); err == nil {
		s.PutAreDefaultContextMenusEnabled(false)
		s.PutAreDevToolsEnabled(os.Getenv("OWL_BROWSER_ARGS") != "")
		s.PutIsStatusBarEnabled(false)
		s.PutIsZoomControlEnabled(false)
	}
	w.ok = true
	c.Resize()
	c.Navigate(u)
	m.show = func() { call(user32, "PostMessageW", w.h, wmShow, 0, 0) }
	m.ding = func() { call(user32, "PostMessageW", w.h, wmDing, 0, 0) }
	var g msg
	for {
		if r := int32(call(user32, "GetMessageW", uintptr(unsafe.Pointer(&g)), 0, 0, 0)); r <= 0 {
			return true
		}
		call(user32, "TranslateMessage", uintptr(unsafe.Pointer(&g)))
		call(user32, "DispatchMessageW", uintptr(unsafe.Pointer(&g)))
	}
}

// dropped takes files and folders thrown on the window, with where they really are.
func (w *window) dropped(s string, a *edge.ICoreWebView2WebMessageReceivedEventArgs) {
	id, ok := strings.CutPrefix(s, "drop:")
	if !ok || strings.Trim(id, "0123456789") != "" {
		return
	}
	o, err := a.GetAdditionalObjects()
	if err != nil || o == nil {
		return
	}
	defer o.Release()
	n, _ := o.GetCount()
	var l []string
	for i := range n {
		v, err := o.GetValueAtIndex(i)
		if err != nil || v == nil {
			continue
		}
		f := (*edge.ICoreWebView2File)(unsafe.Pointer(v))
		if p, err := f.GetPath(); err == nil && p != "" {
			l = append(l, p)
		}
		f.Release()
	}
	go func() {
		w.m.given(l)
		w.later(func() { w.c.Eval("owl.back(" + id + `,{"ok":true,"v":` + fmt.Sprint(len(l)) + "})") })
	}()
}

// browser shows the program in Edge, or in whatever opens web pages, where Windows lacks the part that windows of ours need.
func browser(m *machine, u string) {
	p := ""
	for _, r := range []registry.Key{registry.LOCAL_MACHINE, registry.CURRENT_USER} {
		if k, err := registry.OpenKey(r, `SOFTWARE\Microsoft\Windows\CurrentVersion\App Paths\msedge.exe`, registry.QUERY_VALUE); err == nil {
			if v, _, err := k.GetStringValue(""); err == nil && p == "" {
				p = v
			}
			k.Close()
		}
	}
	m.show = func() {
		if p == "" || exec.Command(p, "--app="+u, "--window-size=1120,760", "--user-data-dir="+filepath.Join(dataDir(), "edge"), "--no-first-run").Start() != nil {
			open(u)
		}
	}
	m.show()
	m.ding = func() {
		if m.n.Load() == 0 {
			m.show()
		}
	}
	for time.Sleep(20 * time.Second); ; time.Sleep(3 * time.Second) {
		// Its window is closed and nothing is under way: time to go.
		if m.n.Load() == 0 && time.Now().UnixMilli()-m.last.Load() > 12000 && !m.e.Active() && !m.e.Store.Is("tray", false) {
			return
		}
	}
}
