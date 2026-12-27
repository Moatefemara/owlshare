// Package owl is the engine of OWLSHARE for laptops. It speaks the same language as the Android one in core/.
package owl

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/ecdh"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"io"
	"net"
	"sync/atomic"
)

// Rec is the most that one record carries.
const Rec = 256*1024 + 1
const tag = 16

// Sec is one encrypted connection: a 4-byte length and an AES-256-GCM box for each record, numbered by a counter.
type Sec struct {
	c        net.Conn
	enc, dec cipher.AEAD
	en, dn   uint64
	in       []byte
	r, w     int
	dead     atomic.Bool
}

func newSec(c net.Conn, send, recv []byte) *Sec {
	g := func(k []byte) cipher.AEAD {
		b, err := aes.NewCipher(k)
		if err != nil {
			panic(err)
		}
		a, err := cipher.NewGCM(b)
		if err != nil {
			panic(err)
		}
		return a
	}
	return &Sec{c: c, enc: g(send), dec: g(recv), in: make([]byte, 2*(4+Rec+tag))}
}

func iv(n uint64) []byte {
	b := make([]byte, 12)
	binary.BigEndian.PutUint64(b[4:], n)
	return b
}

// room gives a buffer whose plain part starts after 4 bytes, so a record is boxed where it stands.
func room() []byte { return make([]byte, 4+Rec+tag) }

// send boxes b[4:4+n] in place and sends it. Not safe for two callers at once.
func (s *Sec) send(b []byte, n int) error {
	if n > Rec {
		return errors.New("record too long")
	}
	s.enc.Seal(b[4:4], iv(s.en), b[4:4+n], nil)
	s.en++
	binary.BigEndian.PutUint32(b, uint32(n+tag))
	_, err := s.c.Write(b[:4+n+tag])
	return err
}

func (s *Sec) need(n int) error {
	if s.w-s.r >= n {
		return nil
	}
	if len(s.in)-s.r < n {
		copy(s.in, s.in[s.r:s.w])
		s.w -= s.r
		s.r = 0
	}
	for s.w-s.r < n {
		k, err := s.c.Read(s.in[s.w:])
		s.w += k
		if err != nil && s.w-s.r < n {
			return err
		}
	}
	return nil
}

// recv waits for one record. The slice is good until the next call.
func (s *Sec) recv() ([]byte, error) {
	if err := s.need(4); err != nil {
		return nil, err
	}
	n := int(binary.BigEndian.Uint32(s.in[s.r:]))
	if n < tag || n > Rec+tag {
		return nil, errors.New("bad record")
	}
	if err := s.need(4 + n); err != nil {
		return nil, err
	}
	b := s.in[s.r+4 : s.r+4+n]
	s.r += 4 + n
	p, err := s.dec.Open(b[:0], iv(s.dn), b, nil)
	s.dn++
	if err != nil {
		return nil, errors.New("damaged data")
	}
	return p, nil
}

func (s *Sec) close() {
	s.dead.Store(true)
	s.c.Close()
}

func random(n int) []byte {
	b := make([]byte, n)
	rand.Read(b)
	return b
}

func sha(m ...[]byte) []byte {
	h := sha256.New()
	for _, b := range m {
		h.Write(b)
	}
	return h.Sum(nil)
}

func mac(k []byte, m ...[]byte) []byte {
	h := hmac.New(sha256.New, k)
	for _, b := range m {
		h.Write(b)
	}
	return h.Sum(nil)
}

func expand(prk []byte, info string, n int) []byte {
	var o, t []byte
	for c := byte(1); len(o) < n; c++ {
		t = mac(prk, t, []byte(info), []byte{c})
		o = append(o, t...)
	}
	return o[:n]
}

func join(m ...[]byte) []byte {
	var o []byte
	for _, b := range m {
		o = append(o, b...)
	}
	return o
}

func print16(raw []byte) string { return hex.EncodeToString(sha(raw)[:16]) }

func readN(c io.Reader, n int) ([]byte, error) {
	b := make([]byte, n)
	_, err := io.ReadFull(c, b)
	return b, err
}

func ephemeral() (*ecdh.PrivateKey, []byte, error) {
	k, err := ecdh.P256().GenerateKey(rand.Reader)
	if err != nil {
		return nil, nil, err
	}
	return k, k.PublicKey().Bytes(), nil
}

func pubKey(raw []byte) (*ecdsa.PublicKey, error) {
	if _, err := ecdh.P256().NewPublicKey(raw); err != nil {
		return nil, err
	}
	return ecdsa.ParseUncompressedPublicKey(elliptic.P256(), raw)
}
