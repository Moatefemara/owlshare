package main

import (
	"image"
	"runtime"
	"syscall"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	fromName  = shell32.NewProc("SHCreateItemFromParsingName")
	getObject = gdi32.NewProc("GetObjectW")
	getBits   = gdi32.NewProc("GetDIBits")
	freeObj   = gdi32.NewProc("DeleteObject")
	getDC     = user32.NewProc("GetDC")
	freeDC    = user32.NewProc("ReleaseDC")

	imageFactory = windows.GUID{Data1: 0xbcc18b79, Data2: 0xba16, Data3: 0x442f, Data4: [8]byte{0x80, 0xc4, 0x8a, 0x59, 0xc3, 0x0c, 0x46, 0x3b}}
)

type askPic struct {
	path string
	back chan image.Image
}

var askPics = make(chan askPic)

func init() {
	for range 4 {
		go draws()
	}
}

// draws asks Windows for pictures, on a thread that stays its own.
func draws() {
	runtime.LockOSThread()
	windows.CoInitializeEx(0, windows.COINIT_MULTITHREADED)
	for a := range askPics {
		a.back <- picture(a.path)
	}
}

// shown is the picture that Windows shows for a file, or nil. A program that draws them for its own files may hang, so nobody waits long.
func shown(p string) image.Image {
	a := askPic{p, make(chan image.Image, 1)}
	late := time.After(5 * time.Second)
	select {
	case askPics <- a:
	case <-late:
		return nil
	}
	select {
	case m := <-a.back:
		return m
	case <-late:
		return nil
	}
}

func picture(p string) (m image.Image) {
	u, err := windows.UTF16PtrFromString(p)
	if err != nil || fromName.Find() != nil {
		return nil
	}
	var f *struct{ v *[4]uintptr }
	if r, _, _ := fromName.Call(uintptr(unsafe.Pointer(u)), 0, uintptr(unsafe.Pointer(&imageFactory)), uintptr(unsafe.Pointer(&f))); r != 0 || f == nil {
		return nil
	}
	defer syscall.SyscallN(f.v[2], uintptr(unsafe.Pointer(f)))
	var h uintptr
	// Only a real picture of the contents: the icon of the program is no help.
	if r, _, _ := syscall.SyscallN(f.v[3], uintptr(unsafe.Pointer(f)), side|side<<32, 0x8, uintptr(unsafe.Pointer(&h))); r != 0 || h == 0 {
		return nil
	}
	defer freeObj.Call(h)
	var b struct {
		t, w, h, line int32
		planes, bits  uint16
		at            uintptr
	}
	if r, _, _ := getObject.Call(h, unsafe.Sizeof(b), uintptr(unsafe.Pointer(&b))); r == 0 || b.w < 1 || b.h < 1 || b.w > 2048 || b.h > 2048 {
		return nil
	}
	type head struct {
		size          uint32
		w, h          int32
		planes, bits  uint16
		kind, bytes   uint32
		px, py        int32
		used, matters uint32
		colors        [4]uint32
	}
	i := head{size: 40, w: b.w, h: -b.h, planes: 1, bits: 32}
	d := make([]byte, int(b.w)*int(b.h)*4)
	dc, _, _ := getDC.Call(0)
	defer freeDC.Call(0, dc)
	if r, _, _ := getBits.Call(dc, h, 0, uintptr(b.h), uintptr(unsafe.Pointer(&d[0])), uintptr(unsafe.Pointer(&i)), 0); r == 0 {
		return nil
	}
	// Some have no see-through part at all and leave it empty.
	clear := true
	for k := 3; k < len(d); k += 4 {
		clear = clear && d[k] == 0
	}
	o := image.NewRGBA(image.Rect(0, 0, int(b.w), int(b.h)))
	for k := 0; k < len(d); k += 4 {
		a := int(d[k+3])
		if clear || b.bits != 32 {
			a = 255
		}
		// Colors come multiplied by how solid they are; the card shows through the rest.
		mix := func(c, under int) uint8 { return uint8(min(255, c+under*(255-a)/255)) }
		o.Pix[k], o.Pix[k+1], o.Pix[k+2], o.Pix[k+3] = mix(int(d[k+2]), 0x1b), mix(int(d[k+1]), 0x1d), mix(int(d[k]), 0x20), 255
	}
	return o
}
