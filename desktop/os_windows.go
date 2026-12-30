package main

import (
	"encoding/base64"
	"encoding/xml"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
	"time"
	"unicode/utf16"
	"unsafe"

	"github.com/ncruces/zenity"
	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"

	"owlshare/owl"
)

type extra struct {
	mu     sync.Mutex
	joined string
	raised bool
	fwAt   time.Time
	fw     bool
	hwnd   uintptr
}

func dataDir() string { return filepath.Join(os.Getenv("LOCALAPPDATA"), "OWLSHARE") }

func downloads() string {
	if p, err := windows.KnownFolderPath(windows.FOLDERID_Downloads, 0); err == nil {
		return p
	}
	h, _ := os.UserHomeDir()
	return filepath.Join(h, "Downloads")
}

func (m *machine) OS() string { return "Windows" }

func (m *machine) Name() string {
	n, _ := os.Hostname()
	if n == "" {
		return "Laptop"
	}
	return n
}

// Nets lists the laptop's own addresses and what each stands on.
func (m *machine) Nets() []owl.Net {
	var l []owl.Net
	size := uint32(16 << 10)
	var b []byte
	for range 4 {
		b = make([]byte, size)
		err := windows.GetAdaptersAddresses(windows.AF_INET, windows.GAA_FLAG_SKIP_ANYCAST|windows.GAA_FLAG_SKIP_MULTICAST|windows.GAA_FLAG_SKIP_DNS_SERVER, 0, (*windows.IpAdapterAddresses)(unsafe.Pointer(&b[0])), &size)
		if err == nil {
			break
		}
		if !errors.Is(err, windows.ERROR_BUFFER_OVERFLOW) {
			return nil
		}
	}
	for a := (*windows.IpAdapterAddresses)(unsafe.Pointer(&b[0])); a != nil; a = a.Next {
		if a.OperStatus != windows.IfOperStatusUp || a.IfType != windows.IF_TYPE_ETHERNET_CSMACD && a.IfType != windows.IF_TYPE_IEEE80211 {
			continue
		}
		d := strings.ToLower(windows.UTF16PtrToString(a.Description))
		skip := false
		for _, x := range []string{"hyper-v virtual", "vmware", "virtualbox", "tap-", "wireguard", "vpn", "loopback", "tunnel"} {
			skip = skip || strings.Contains(d, x)
		}
		if skip {
			continue
		}
		k := owl.Wire
		switch {
		case a.IfType == windows.IF_TYPE_IEEE80211:
			k = owl.Wifi
		case strings.Contains(d, "ndis") || strings.Contains(d, "ncm") || strings.Contains(d, "usb tether"):
			k = owl.USB
		}
		for u := a.FirstUnicastAddress; u != nil; u = u.Next {
			ip, ok := netip.AddrFromSlice(u.Address.IP().To4())
			if !ok {
				continue
			}
			kk := k
			// A phone's direct link and this laptop's own hotspot always use these two.
			if s := ip.String(); strings.HasPrefix(s, "192.168.49.") || strings.HasPrefix(s, "192.168.137.") || strings.Contains(d, "wi-fi direct") {
				kk = owl.Direct
			}
			l = append(l, owl.Net{Name: windows.UTF16PtrToString(a.FriendlyName), Kind: kk, Addr: ip, Bits: int(u.OnLinkPrefixLength), Index: int(a.IfIndex), Iface: &net.Interface{Index: int(a.IfIndex)}})
		}
	}
	return l
}

// ---- where files live

const cloud = 0x400000 | 0x1000 // kept in the cloud: opening one would fetch it

func (m *machine) Drives() []string {
	l := []string{}
	b, _ := windows.GetLogicalDrives()
	for i := range 26 {
		p := string(rune('A'+i)) + `:\`
		u, _ := windows.UTF16PtrFromString(p)
		if b>>i&1 == 0 {
			continue
		}
		if t := windows.GetDriveType(u); t == windows.DRIVE_FIXED || t == windows.DRIVE_REMOVABLE || t == windows.DRIVE_REMOTE || t == windows.DRIVE_RAMDISK {
			l = append(l, p)
		}
	}
	return l
}

var system = map[string]bool{"windows": true, "windows.old": true, "program files": true, "program files (x86)": true, "programdata": true, "recovery": true, "perflogs": true, "msocache": true, "$recycle.bin": true, "system volume information": true, "$windows.~bt": true, "$windows.~ws": true}

// Skip leaves out what Windows hides and what belongs to Windows and its programs.
func (m *machine) Skip(p string, fi os.FileInfo) bool {
	if a, ok := fi.Sys().(*syscall.Win32FileAttributeData); ok && (a.FileAttributes&windows.FILE_ATTRIBUTE_HIDDEN != 0 || a.FileAttributes&windows.FILE_ATTRIBUTE_DIRECTORY != 0 && !fi.IsDir()) {
		return true
	}
	return fi.IsDir() && len(filepath.Dir(p)) == 3 && system[strings.ToLower(fi.Name())]
}

func (m *machine) Quiet(on bool) {
	how := uintptr(0x20000) // THREAD_MODE_BACKGROUND_END
	if on {
		how = 0x10000 // THREAD_MODE_BACKGROUND_BEGIN: last in line for the disk, the memory and the processor
	}
	setPriority.Call(uintptr(windows.CurrentThread()), how)
}

var setPriority = windows.NewLazySystemDLL("kernel32.dll").NewProc("SetThreadPriority")

func (m *machine) First() []string {
	l := []string{}
	for _, x := range []*windows.KNOWNFOLDERID{windows.FOLDERID_Desktop, windows.FOLDERID_Documents, windows.FOLDERID_Downloads, windows.FOLDERID_Pictures, windows.FOLDERID_Videos, windows.FOLDERID_Music} {
		if p, err := windows.KnownFolderPath(x, 0); err == nil {
			l = append(l, p)
		}
	}
	return l
}

func away(p string) bool {
	u, err := windows.UTF16PtrFromString(p)
	if err != nil {
		return true
	}
	a, err := windows.GetFileAttributes(u)
	return err != nil || a&cloud != 0
}

// places are where a person looks first: the folders everyone uses, then the drives.
func (m *machine) places() []owl.M {
	l := []owl.M{}
	for _, x := range []struct {
		id   *windows.KNOWNFOLDERID
		n, k string
	}{{windows.FOLDERID_Desktop, "سطح المكتب", "laptop"}, {windows.FOLDERID_Documents, "المستندات", "doc"}, {windows.FOLDERID_Downloads, "التنزيلات", "down"}, {windows.FOLDERID_Pictures, "الصور", "pic"}, {windows.FOLDERID_Videos, "الفيديو", "vid"}} {
		if p, err := windows.KnownFolderPath(x.id, 0); err == nil {
			if fi, err := os.Stat(p); err == nil && fi.IsDir() {
				l = append(l, owl.M{"n": x.n, "p": p, "k": x.k})
			}
		}
	}
	for _, p := range m.Drives() {
		o := owl.M{"n": "القرص " + p[:1], "p": p, "k": "disk"}
		u, _ := windows.UTF16PtrFromString(p)
		// A network drive that is out of reach would hold the screen up.
		if windows.GetDriveType(u) == windows.DRIVE_REMOTE {
			o["n"] = "درايف الشبكة " + p[:1]
		} else {
			o["free"] = owl.FreeSpace(p)
		}
		l = append(l, o)
	}
	return l
}

func pick(dirs bool) ([]string, error) {
	o := []zenity.Option{zenity.Title("OWLSHARE")}
	if dirs {
		o = append(o, zenity.Directory())
	}
	return zenity.SelectFileMultiple(o...)
}

func pickOne(at string) (string, error) {
	return zenity.SelectFile(zenity.Title("OWLSHARE"), zenity.Directory(), zenity.Filename(near(at)+`\`))
}

func shell(verb, file, args string, show int32) error {
	v, _ := windows.UTF16PtrFromString(verb)
	f, err := windows.UTF16PtrFromString(file)
	if err != nil {
		return err
	}
	var a *uint16
	if args != "" {
		a, _ = windows.UTF16PtrFromString(args)
	}
	return windows.ShellExecute(0, v, f, a, nil, show)
}

func open(p string) error { return shell("open", p, "", windows.SW_SHOWNORMAL) }

func reveal(p string) error {
	return shell("open", "explorer.exe", `/select,"`+filepath.Clean(p)+`"`, windows.SW_SHOWNORMAL)
}

// quiet runs a Windows tool without a black window flashing by.
func quiet(name string, args ...string) (string, error) {
	c := exec.Command(name, args...)
	c.SysProcAttr = &syscall.SysProcAttr{HideWindow: true, CreationFlags: windows.CREATE_NO_WINDOW}
	b, err := c.CombinedOutput()
	return string(b), err
}

func exe() string { p, _ := os.Executable(); return p }

const runKey = `Software\Microsoft\Windows\CurrentVersion\Run`

var menus = []string{`Software\Classes\*\shell\OWLSHARE`, `Software\Classes\Directory\shell\OWLSHARE`}

func keyIs(path, name, want string) bool {
	k, err := registry.OpenKey(registry.CURRENT_USER, path, registry.QUERY_VALUE)
	if err != nil {
		return false
	}
	defer k.Close()
	v, _, err := k.GetStringValue(name)
	return err == nil && strings.EqualFold(v, want)
}

func setMenu(on bool) error {
	for _, p := range menus {
		registry.DeleteKey(registry.CURRENT_USER, p+`\command`)
		registry.DeleteKey(registry.CURRENT_USER, p)
		if !on {
			continue
		}
		k, _, err := registry.CreateKey(registry.CURRENT_USER, p, registry.SET_VALUE)
		if err != nil {
			return err
		}
		k.SetStringValue("", "ابعت بـ OWLSHARE")
		k.SetStringValue("Icon", `"`+exe()+`"`)
		k.SetStringValue("MultiSelectModel", "Player")
		k.Close()
		c, _, err := registry.CreateKey(registry.CURRENT_USER, p+`\command`, registry.SET_VALUE)
		if err != nil {
			return err
		}
		c.SetStringValue("", `"`+exe()+`" "%1"`)
		c.Close()
	}
	return nil
}

// ruled looks for the firewall's own note about this program, where names in any language stay whole.
func ruled() bool {
	k, err := registry.OpenKey(registry.LOCAL_MACHINE, `SYSTEM\CurrentControlSet\Services\SharedAccess\Parameters\FirewallPolicy\FirewallRules`, registry.QUERY_VALUE)
	if err != nil {
		return false
	}
	defer k.Close()
	l, _ := k.ReadValueNames(-1)
	for _, n := range l {
		v, _, err := k.GetStringValue(n)
		if err == nil && strings.Contains(v, "|Name=OWLSHARE|") && strings.Contains(v, "|Action=Allow|") && strings.Contains(strings.ToLower(v), "|app="+strings.ToLower(exe())+"|") {
			return true
		}
	}
	return false
}

// allowed says whether the firewall lets this very program be reached. Asked at most every few seconds.
func (m *machine) allowed() bool {
	m.mu.Lock()
	defer m.mu.Unlock()
	if time.Since(m.fwAt) > 4*time.Second {
		m.fwAt = time.Now()
		m.fw = ruled()
	}
	return m.fw
}

func (m *machine) special(w string, a owl.M) (any, error) {
	on, _ := a["on"].(bool)
	switch w {
	case "firewall":
		// Windows itself asks for consent before this runs.
		args := `/c netsh advfirewall firewall delete rule name=OWLSHARE & netsh advfirewall firewall add rule name=OWLSHARE dir=in action=allow enable=yes profile=any program="` + exe() + `"`
		if err := shell("runas", "cmd.exe", args, windows.SW_HIDE); err != nil {
			return nil, owl.Told("admin")
		}
		go func() {
			for range 6 {
				time.Sleep(1500 * time.Millisecond)
				m.mu.Lock()
				m.fwAt = time.Time{}
				m.mu.Unlock()
				m.Changed()
			}
		}()
	case "shell":
		if err := setMenu(on); err != nil {
			return nil, err
		}
		m.Changed()
	case "autorun":
		k, _, err := registry.CreateKey(registry.CURRENT_USER, runKey, registry.SET_VALUE)
		if err != nil {
			return nil, err
		}
		defer k.Close()
		if on {
			err = k.SetStringValue("OWLSHARE", `"`+exe()+`" --quiet`)
		} else {
			err = k.DeleteValue("OWLSHARE")
		}
		m.Changed()
		return nil, err
	default:
		return nil, owl.Told("error")
	}
	return nil, nil
}

func (m *machine) hasWifi() bool {
	_, err := os.Stat(filepath.Join(os.Getenv("SystemRoot"), "System32", "netsh.exe"))
	return err == nil
}

func (m *machine) own(s owl.M) {
	s["can"] = owl.M{"native": true, "camera": true, "reveal": true, "direct": m.hasWifi(), "firewall": true, "shell": true, "tray": true, "autorun": true}
	s["fw"] = m.allowed()
	s["shell"] = keyIs(menus[0]+`\command`, "", `"`+exe()+`" "%1"`)
	s["autorun"] = keyIs(runKey, "OWLSHARE", `"`+exe()+`" --quiet`)
}

// ---- links without a router

// hotspot turns the laptop's own hotspot on under a name and password of ours, the way its settings page does.
const hotspot = `
$ErrorActionPreference='Stop'
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$t=[System.WindowsRuntimeSystemExtensions].GetMethods()
$g=($t|?{$_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation` + "`1" + `'})[0]
$n=($t|?{$_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and !$_.IsGenericMethod})[0]
function Get($o,$r){$k=$g.MakeGenericMethod($r).Invoke($null,@($o));$null=$k.Wait(25000);$k.Result}
function Do($o){$k=$n.Invoke($null,@($o));$null=$k.Wait(15000)}
$i=[Windows.Networking.Connectivity.NetworkInformation,Windows.Networking.Connectivity,ContentType=WindowsRuntime]
$null=[Windows.Networking.NetworkOperators.NetworkOperatorTetheringManager,Windows.Networking.NetworkOperators,ContentType=WindowsRuntime]
$l=@($i::GetInternetConnectionProfile())+@($i::GetConnectionProfiles())|?{$_}
$m=$null
foreach($p in $l){try{$m=[Windows.Networking.NetworkOperators.NetworkOperatorTetheringManager]::CreateFromConnectionProfile($p);if($m){break}}catch{}}
if(!$m){Write-Output 'NONE';exit}
if($env:OWL_S -eq ''){$null=Get ($m.StopTetheringAsync()) ([Windows.Networking.NetworkOperators.NetworkOperatorTetheringOperationResult]);Write-Output 'OFF';exit}
if($m.TetheringOperationalState -eq 1){$null=Get ($m.StopTetheringAsync()) ([Windows.Networking.NetworkOperators.NetworkOperatorTetheringOperationResult])}
$c=$m.GetCurrentAccessPointConfiguration();$c.Ssid=$env:OWL_S;$c.Passphrase=$env:OWL_P
try{if($c.IsBandSupported(2)){$c.Band=2}}catch{}
Do ($m.ConfigureAccessPointAsync($c))
$r=Get ($m.StartTetheringAsync()) ([Windows.Networking.NetworkOperators.NetworkOperatorTetheringOperationResult])
Write-Output ('R'+[int]$r.Status)`

// utf16le is the form in which PowerShell takes a whole script on its command line.
func utf16le(s string) string {
	var b []byte
	for _, c := range utf16.Encode([]rune(s)) {
		b = append(b, byte(c), byte(c>>8))
	}
	return base64.StdEncoding.EncodeToString(b)
}

func power(script string, env ...string) (string, error) {
	c := exec.Command("powershell.exe", "-NoProfile", "-NonInteractive", "-EncodedCommand", utf16le(script))
	c.Env = append(os.Environ(), env...)
	c.SysProcAttr = &syscall.SysProcAttr{HideWindow: true, CreationFlags: windows.CREATE_NO_WINDOW}
	b, err := c.CombinedOutput()
	return string(b), err
}

func (m *machine) Raise() (owl.Spot, error) {
	code := owl.NewCode()
	ssid, pass := owl.NetOf(code)
	o, err := power(hotspot, "OWL_S="+ssid, "OWL_P="+pass)
	if owl.Loud {
		fmt.Fprintln(os.Stderr, "hotspot", o, err)
	}
	if !strings.Contains(o, "R0") {
		return owl.Spot{}, owl.Told("hot")
	}
	m.mu.Lock()
	m.raised = true
	m.mu.Unlock()
	for range 40 {
		for _, n := range m.Nets() {
			if strings.HasPrefix(n.Addr.String(), "192.168.137.") {
				return owl.Spot{SSID: ssid, Pass: pass, IP: n.Addr.String(), Code: code}, nil
			}
		}
		time.Sleep(250 * time.Millisecond)
	}
	return owl.Spot{}, owl.Told("hot")
}

func esc(s string) string { var b strings.Builder; xml.EscapeText(&b, []byte(s)); return b.String() }

// Join goes over to a phone's direct link. The laptop's own network comes back by itself afterwards.
func (m *machine) Join(ssid, pass string) error {
	x := `<?xml version="1.0"?><WLANProfile xmlns="http://www.microsoft.com/networking/WLAN/profile/v1"><name>` + esc(ssid) + `</name><SSIDConfig><SSID><name>` + esc(ssid) +
		`</name></SSID><nonBroadcast>false</nonBroadcast></SSIDConfig><connectionType>ESS</connectionType><connectionMode>manual</connectionMode><MSM><security><authEncryption><authentication>WPA2PSK</authentication><encryption>AES</encryption><useOneX>false</useOneX></authEncryption><sharedKey><keyType>passPhrase</keyType><protected>false</protected><keyMaterial>` +
		esc(pass) + `</keyMaterial></sharedKey></security></MSM></WLANProfile>`
	f, err := os.CreateTemp("", "owl*.xml")
	if err != nil {
		return err
	}
	f.WriteString(x)
	f.Close()
	defer os.Remove(f.Name())
	if o, err := quiet("netsh", "wlan", "add", "profile", "filename="+f.Name(), "user=current"); err != nil {
		if owl.Loud {
			fmt.Fprintln(os.Stderr, "profile", o)
		}
		return owl.Told("card")
	}
	m.mu.Lock()
	m.joined = ssid
	m.mu.Unlock()
	before := map[netip.Addr]bool{}
	for _, n := range m.Nets() {
		before[n.Addr] = true
	}
	for i := range 60 {
		// The first call also makes Windows look around, so a link that has just come up may only be seen by the next.
		if i%12 == 0 {
			quiet("netsh", "wlan", "connect", "name="+ssid, "ssid="+ssid)
		}
		for _, n := range m.Nets() {
			if !before[n.Addr] && (n.Kind == owl.Direct || n.Kind == owl.Wifi) && !n.Addr.IsLinkLocalUnicast() {
				return nil
			}
		}
		time.Sleep(500 * time.Millisecond)
	}
	m.Lower()
	return owl.Told("join")
}

// Lower ends what Raise or Join began.
func (m *machine) Lower() {
	m.mu.Lock()
	j, r := m.joined, m.raised
	m.joined, m.raised = "", false
	m.mu.Unlock()
	if j != "" {
		quiet("netsh", "wlan", "delete", "profile", "name="+j)
	}
	if r {
		power(hotspot, "OWL_S=", "OWL_P=")
	}
}
