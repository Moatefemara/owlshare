package main

import (
	"bytes"
	"image"
	"image/color"
	_ "image/gif"
	"image/jpeg"
	_ "image/png"
	"os"
	"path/filepath"
	"strings"
	"sync"

	_ "golang.org/x/image/bmp"
	"golang.org/x/image/draw"
	_ "golang.org/x/image/tiff"
	_ "golang.org/x/image/webp"
)

// Small pictures: the one Windows itself shows for a file, and for a picture it has none for, one made here.

const side = 256

var smalls struct {
	sync.Mutex
	m     map[string][]byte
	bytes int
}
var making = make(chan struct{}, 4)

func small(p string) []byte {
	fi, err := os.Stat(p)
	if err != nil || fi.IsDir() {
		return nil
	}
	k := p + fi.ModTime().String()
	smalls.Lock()
	b, ok := smalls.m[k]
	smalls.Unlock()
	if ok {
		return b
	}
	making <- struct{}{}
	defer func() { <-making }()
	m := shown(p)
	if m == nil && strings.Contains(" .jpg .jpeg .png .gif .webp .bmp .tif .tiff ", " "+strings.ToLower(filepath.Ext(p))+" ") && fi.Size() < 64<<20 && !away(p) {
		m = made(p)
	}
	if m != nil {
		var o bytes.Buffer
		if jpeg.Encode(&o, m, &jpeg.Options{Quality: 82}) == nil {
			b = o.Bytes()
		}
	}
	smalls.Lock()
	if smalls.m == nil || smalls.bytes > 48<<20 {
		smalls.m, smalls.bytes = map[string][]byte{}, 0
	}
	smalls.m[k] = b
	smalls.bytes += len(b) + 200
	smalls.Unlock()
	return b
}

func made(p string) image.Image {
	f, err := os.Open(p)
	if err != nil {
		return nil
	}
	defer f.Close()
	c, _, err := image.DecodeConfig(f)
	if err != nil || c.Width < 1 || c.Height < 1 || c.Width*c.Height > 120e6 {
		return nil
	}
	f.Seek(0, 0)
	m, _, err := image.Decode(f)
	if err != nil {
		return nil
	}
	w, h := side, side
	if c.Width > c.Height {
		h = max(1, side*c.Height/c.Width)
	} else {
		w = max(1, side*c.Width/c.Height)
	}
	o := image.NewRGBA(image.Rect(0, 0, w, h))
	draw.Draw(o, o.Bounds(), image.NewUniform(color.RGBA{0x1b, 0x1d, 0x20, 0xff}), image.Point{}, draw.Src)
	draw.ApproxBiLinear.Scale(o, o.Bounds(), m, m.Bounds(), draw.Over, nil)
	return o
}
