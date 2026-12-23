// Reads the certificate fingerprint of a QUIC server (Hysteria2), for links that say
// "insecure=1" without a pin: Xray needs the pin. Only Go's standard library is used.
//
// The build copies this file into the vaydns-client program (tools do not get a program of
// their own, that would make the app bigger):  libvaydns.so qpin <ip:port> <sni> <alpn>
// The obfuscation password comes in the QPIN_OBFS environment variable.
// Prints "PIN <sha256 hex>" or "ERR <reason>".
package main

import (
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"crypto/sha512"
	"crypto/tls"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"fmt"
	"hash"
	"math/bits"
	"net"
	"os"
	"strings"
	"time"
)

func init() {
	if len(os.Args) < 5 || os.Args[1] != "qpin" {
		return
	}
	pin, err := qpin(os.Args[2], os.Args[3], strings.Split(os.Args[4], ","), []byte(os.Getenv("QPIN_OBFS")), 7*time.Second)
	if err != nil {
		fmt.Println("ERR", err)
		os.Exit(1)
	}
	fmt.Println("PIN", pin)
	os.Exit(0)
}

// ---- keys

func qpExpand(h func() hash.Hash, secret []byte, label string, n int) []byte {
	l := "tls13 " + label
	info := append([]byte{byte(n >> 8), byte(n), byte(len(l))}, l...)
	info = append(info, 0)
	var out, t []byte
	for i := byte(1); len(out) < n; i++ {
		m := hmac.New(h, secret)
		m.Write(t)
		m.Write(info)
		m.Write([]byte{i})
		t = m.Sum(nil)
		out = append(out, t...)
	}
	return out[:n]
}

type qpKeys struct {
	aead  cipher.AEAD // nil = ChaCha20
	hp    cipher.Block
	key   []byte
	hpKey []byte
	iv    []byte
}

func qpNewKeys(suite uint16, secret []byte) (*qpKeys, error) {
	h, n := sha256.New, 16
	switch suite {
	case tls.TLS_AES_128_GCM_SHA256:
	case tls.TLS_AES_256_GCM_SHA384:
		h, n = sha512.New384, 32
	case tls.TLS_CHACHA20_POLY1305_SHA256:
		n = 32
	default:
		return nil, errors.New("unknown cipher")
	}
	k := &qpKeys{key: qpExpand(h, secret, "quic key", n), iv: qpExpand(h, secret, "quic iv", 12), hpKey: qpExpand(h, secret, "quic hp", n)}
	if suite != tls.TLS_CHACHA20_POLY1305_SHA256 {
		b, err := aes.NewCipher(k.key)
		if err != nil {
			return nil, err
		}
		if k.aead, err = cipher.NewGCM(b); err != nil {
			return nil, err
		}
		if k.hp, err = aes.NewCipher(k.hpKey); err != nil {
			return nil, err
		}
	}
	return k, nil
}

func (k *qpKeys) mask(sample []byte) []byte {
	if k.hp != nil {
		m := make([]byte, 16)
		k.hp.Encrypt(m, sample[:16])
		return m[:5]
	}
	m := make([]byte, 5)
	qpChaCha(k.hpKey, binary.LittleEndian.Uint32(sample), sample[4:16], m)
	return m
}

func (k *qpKeys) nonce(pn uint64) []byte {
	n := append([]byte(nil), k.iv...)
	for i := 0; i < 8; i++ {
		n[11-i] ^= byte(pn >> (8 * i))
	}
	return n
}

// ChaCha20 packets are opened without looking at their Poly1305 tag: a changed packet can not
// pass anyway, because TLS itself checks the whole handshake (signature and Finished).
func (k *qpKeys) open(pn uint64, hdr, body []byte) ([]byte, error) {
	if k.aead != nil {
		return k.aead.Open(nil, k.nonce(pn), body, hdr)
	}
	if len(body) < 16 {
		return nil, errors.New("short packet")
	}
	out := append([]byte(nil), body[:len(body)-16]...)
	qpChaCha(k.key, 1, k.nonce(pn), out)
	return out, nil
}

func qpChaCha(key []byte, ctr uint32, nonce []byte, b []byte) {
	var s [16]uint32
	s[0], s[1], s[2], s[3] = 0x61707865, 0x3320646e, 0x79622d32, 0x6b206574
	for i := 0; i < 8; i++ {
		s[4+i] = binary.LittleEndian.Uint32(key[4*i:])
	}
	for i := 0; i < 3; i++ {
		s[13+i] = binary.LittleEndian.Uint32(nonce[4*i:])
	}
	q := func(x *[16]uint32, a, b, c, d int) {
		x[a] += x[b]
		x[d] = bits.RotateLeft32(x[d]^x[a], 16)
		x[c] += x[d]
		x[b] = bits.RotateLeft32(x[b]^x[c], 12)
		x[a] += x[b]
		x[d] = bits.RotateLeft32(x[d]^x[a], 8)
		x[c] += x[d]
		x[b] = bits.RotateLeft32(x[b]^x[c], 7)
	}
	for len(b) > 0 {
		s[12] = ctr
		ctr++
		x := s
		for i := 0; i < 10; i++ {
			q(&x, 0, 4, 8, 12)
			q(&x, 1, 5, 9, 13)
			q(&x, 2, 6, 10, 14)
			q(&x, 3, 7, 11, 15)
			q(&x, 0, 5, 10, 15)
			q(&x, 1, 6, 11, 12)
			q(&x, 2, 7, 8, 13)
			q(&x, 3, 4, 9, 14)
		}
		var ks [64]byte
		for i := range x {
			binary.LittleEndian.PutUint32(ks[4*i:], x[i]+s[i])
		}
		n := min(64, len(b))
		for i := 0; i < n; i++ {
			b[i] ^= ks[i]
		}
		b = b[n:]
	}
}

// ---- Hysteria2's "salamander" obfuscation: XOR with BLAKE2b-256(password + salt)

func qpBlake2b256(in []byte) []byte {
	iv := [8]uint64{0x6a09e667f3bcc908, 0xbb67ae8584caa73b, 0x3c6ef372fe94f82b, 0xa54ff53a5f1d36f1, 0x510e527fade682d1, 0x9b05688c2b3e6c1f, 0x1f83d9abfb41bd6b, 0x5be0cd19137e2179}
	sigma := [10][16]byte{{0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15}, {14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3},
		{11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4}, {7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8},
		{9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13}, {2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9},
		{12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11}, {13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10},
		{6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5}, {10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0}}
	h := iv
	h[0] ^= 0x01010000 ^ 32
	t := 0
	for {
		var blk [128]byte
		n := copy(blk[:], in[t:])
		t += n
		last := t >= len(in)
		var m [16]uint64
		for i := range m {
			m[i] = binary.LittleEndian.Uint64(blk[8*i:])
		}
		var v [16]uint64
		copy(v[:8], h[:])
		copy(v[8:], iv[:])
		v[12] ^= uint64(t)
		if last {
			v[14] = ^v[14]
		}
		g := func(a, b, c, d int, x, y uint64) {
			v[a] += v[b] + x
			v[d] = bits.RotateLeft64(v[d]^v[a], -32)
			v[c] += v[d]
			v[b] = bits.RotateLeft64(v[b]^v[c], -24)
			v[a] += v[b] + y
			v[d] = bits.RotateLeft64(v[d]^v[a], -16)
			v[c] += v[d]
			v[b] = bits.RotateLeft64(v[b]^v[c], -63)
		}
		for r := 0; r < 12; r++ {
			s := sigma[r%10]
			g(0, 4, 8, 12, m[s[0]], m[s[1]])
			g(1, 5, 9, 13, m[s[2]], m[s[3]])
			g(2, 6, 10, 14, m[s[4]], m[s[5]])
			g(3, 7, 11, 15, m[s[6]], m[s[7]])
			g(0, 5, 10, 15, m[s[8]], m[s[9]])
			g(1, 6, 11, 12, m[s[10]], m[s[11]])
			g(2, 7, 8, 13, m[s[12]], m[s[13]])
			g(3, 4, 9, 14, m[s[14]], m[s[15]])
		}
		for i := range h {
			h[i] ^= v[i] ^ v[i+8]
		}
		if last {
			break
		}
	}
	out := make([]byte, 32)
	for i := 0; i < 4; i++ {
		binary.LittleEndian.PutUint64(out[8*i:], h[i])
	}
	return out
}

func qpObfs(psk, salt, b []byte) {
	k := qpBlake2b256(append(append([]byte(nil), psk...), salt...))
	for i := range b {
		b[i] ^= k[i%32]
	}
}

// ---- packets

func qpVar(v int) []byte {
	if v < 64 {
		return []byte{byte(v)}
	}
	return []byte{0x40 | byte(v>>8), byte(v)} // enough: nothing here is longer than 16383
}

type qpReader struct {
	b   []byte
	bad bool
}

func (r *qpReader) take(n int) []byte {
	if n < 0 || n > len(r.b) {
		r.bad = true
		r.b = nil
		return nil
	}
	x := r.b[:n]
	r.b = r.b[n:]
	return x
}
func (r *qpReader) varint() int {
	f := r.take(1)
	if f == nil {
		return 0
	}
	v := uint64(f[0] & 0x3f)
	for _, c := range r.take(1<<(f[0]>>6) - 1) {
		v = v<<8 | uint64(c)
	}
	if v > 1<<30 {
		r.bad = true
		return 0
	}
	return int(v)
}

/** The bytes of one CRYPTO stream, put in order. */
type qpStream struct {
	parts map[int][]byte
	next  int
}

func (s *qpStream) add(off int, b []byte) []byte {
	if off > 1<<18 || len(s.parts) > 256 {
		return nil
	}
	if len(b) > len(s.parts[off]) {
		s.parts[off] = append([]byte(nil), b...)
	}
	var out []byte
	for again := true; again; {
		again = false
		for o, p := range s.parts {
			if o <= s.next && o+len(p) > s.next {
				out = append(out, p[s.next-o:]...)
				s.next = o + len(p)
				again = true
			}
			if o+len(p) <= s.next {
				delete(s.parts, o)
			}
		}
	}
	return out
}

func qpin(addr, sni string, alpn []string, obfs []byte, limit time.Duration) (string, error) {
	conn, err := net.Dial("udp", addr)
	if err != nil {
		return "", err
	}
	defer conn.Close()
	end := time.Now().Add(limit)
	dcid := make([]byte, 8)
	rand.Read(dcid)
	ini := hmac.New(sha256.New, []byte{0x38, 0x76, 0x2c, 0xf7, 0xf5, 0x59, 0x34, 0xb3, 0x4d, 0x17, 0x9a, 0xe6, 0xa4, 0xc8, 0x0c, 0xad, 0xcc, 0xbb, 0x7f, 0x0a})
	ini.Write(dcid)
	secret := ini.Sum(nil)
	send, err := qpNewKeys(tls.TLS_AES_128_GCM_SHA256, qpExpand(sha256.New, secret, "client in", 32))
	if err != nil {
		return "", err
	}
	recv, err := qpNewKeys(tls.TLS_AES_128_GCM_SHA256, qpExpand(sha256.New, secret, "server in", 32))
	if err != nil {
		return "", err
	}

	ctx, cancel := context.WithDeadline(context.Background(), end)
	defer cancel()
	// The certificate is not judged here (that is the point), but the server must still prove
	// that it owns it: TLS checks the signature, and the answer counts only after "done".
	qc := tls.QUICClient(&tls.QUICConfig{TLSConfig: &tls.Config{ServerName: sni, NextProtos: alpn, InsecureSkipVerify: true,
		MinVersion: tls.VersionTLS13, CurvePreferences: []tls.CurveID{tls.X25519, tls.CurveP256}}})
	defer qc.Close()
	qc.SetTransportParameters([]byte{0x04, 4, 0x80, 0x10, 0, 0, 0x0f, 0}) // max data, our (empty) connection id
	if err := qc.Start(ctx); err != nil {
		return "", err
	}
	var hello []byte
	var hs *qpKeys
	done := false
	events := func() error {
		for {
			e := qc.NextEvent()
			switch e.Kind {
			case tls.QUICNoEvent:
				return nil
			case tls.QUICWriteData:
				if e.Level == tls.QUICEncryptionLevelInitial {
					hello = append(hello, e.Data...)
				}
			case tls.QUICSetReadSecret:
				if e.Level == tls.QUICEncryptionLevelHandshake {
					k, err := qpNewKeys(e.Suite, e.Data)
					if err != nil {
						return err
					}
					hs = k
				}
			case tls.QUICHandshakeDone:
				done = true
			}
		}
	}
	if err := events(); err != nil {
		return "", err
	}
	if len(hello) > 1100 {
		return "", errors.New("hello too long")
	}

	pn := uint64(0)
	sendHello := func() error {
		p := append([]byte{6, 0}, qpVar(len(hello))...)
		p = append(p, hello...)
		h := append([]byte{0xc3, 0, 0, 0, 1, byte(len(dcid))}, dcid...)
		h = append(h, 0, 0) // no own id, no token
		total := 1200
		room := total - len(h) - 2 - 4 - 16
		for len(p) < room {
			p = append(p, 0)
		}
		l := 4 + len(p) + 16
		h = append(h, 0x40|byte(l>>8), byte(l))
		off := len(h)
		h = append(h, byte(pn>>24), byte(pn>>16), byte(pn>>8), byte(pn))
		pkt := send.aead.Seal(append([]byte(nil), h...), send.nonce(pn), p, h)
		pn++
		m := send.mask(pkt[off+4:])
		pkt[0] ^= m[0] & 0x0f
		for i := 0; i < 4; i++ {
			pkt[off+i] ^= m[1+i]
		}
		if len(obfs) > 0 {
			salt := make([]byte, 8)
			rand.Read(salt)
			qpObfs(obfs, salt, pkt)
			pkt = append(salt, pkt...)
		}
		_, err := conn.Write(pkt)
		return err
	}

	streams := map[tls.QUICEncryptionLevel]*qpStream{
		tls.QUICEncryptionLevelInitial:   {parts: map[int][]byte{}},
		tls.QUICEncryptionLevelHandshake: {parts: map[int][]byte{}},
	}
	var later [][]byte // handshake packets that came before their keys
	var one func(b []byte) error
	one = func(b []byte) error {
		for len(b) > 0 && b[0]&0x80 != 0 {
			r := &qpReader{b: b}
			first := r.take(1)[0]
			ver := r.take(4)
			if ver == nil {
				return nil
			}
			if binary.BigEndian.Uint32(ver) != 1 {
				return errors.New("the server speaks another QUIC version")
			}
			for i := 0; i < 2; i++ {
				if n := r.take(1); n != nil {
					r.take(int(n[0]))
				}
			}
			typ := (first >> 4) & 3
			if typ == 3 {
				return errors.New("the server asks for a retry")
			}
			if typ == 0 {
				r.take(r.varint())
			}
			l := r.varint()
			if r.bad || l < 20 || l > len(r.b) {
				return nil
			}
			off := len(b) - len(r.b)
			pkt := append([]byte(nil), b[:off+l]...)
			whole := b[:off+l]
			b = b[off+l:]
			k, lvl := recv, tls.QUICEncryptionLevelInitial
			if typ == 2 {
				k, lvl = hs, tls.QUICEncryptionLevelHandshake
				if k == nil {
					if len(later) < 16 {
						later = append(later, append([]byte(nil), whole...))
					}
					continue
				}
			} else if typ != 0 {
				continue
			}
			m := k.mask(pkt[off+4:])
			pkt[0] ^= m[0] & 0x0f
			n := int(pkt[0]&3) + 1
			num := uint64(0)
			for i := 0; i < n; i++ {
				pkt[off+i] ^= m[1+i]
				num = num<<8 | uint64(pkt[off+i])
			}
			body, err := k.open(num, pkt[:off+n], pkt[off+n:])
			if err != nil {
				continue
			}
			f := &qpReader{b: body}
			for len(f.b) > 0 && !f.bad {
				switch t := f.varint(); t {
				case 0, 1:
				case 2, 3:
					f.varint()
					f.varint()
					c := f.varint()
					f.varint()
					for i := 0; i < c && !f.bad; i++ {
						f.varint()
						f.varint()
					}
					if t == 3 {
						f.varint()
						f.varint()
						f.varint()
					}
				case 6:
					o := f.varint()
					d := f.take(f.varint())
					if x := streams[lvl].add(o, d); len(x) > 0 {
						if err := qc.HandleData(lvl, x); err != nil {
							return err
						}
						if err := events(); err != nil {
							return err
						}
					}
				case 0x1c:
					return fmt.Errorf("the server refused (code %d)", f.varint())
				default:
					f.bad = true
				}
			}
		}
		if hs != nil && len(later) > 0 {
			l := later
			later = nil
			for _, x := range l {
				if err := one(x); err != nil {
					return err
				}
			}
		}
		return nil
	}

	buf := make([]byte, 65536)
	wait := 500 * time.Millisecond
	for time.Now().Before(end) {
		// Sent again when nothing complete came: also lets the server send more (it may only
		// answer three times what it got).
		if err := sendHello(); err != nil {
			return "", err
		}
		until := time.Now().Add(wait)
		wait *= 2
		if until.After(end) {
			until = end
		}
		for !done {
			conn.SetReadDeadline(until)
			n, err := conn.Read(buf)
			if err != nil {
				if ne, ok := err.(net.Error); ok && ne.Timeout() {
					break
				}
				if time.Until(until) <= 0 {
					break
				}
				return "", err
			}
			b := append([]byte(nil), buf[:n]...)
			if len(obfs) > 0 {
				if n < 9 {
					continue
				}
				qpObfs(obfs, b[:8], b[8:])
				b = b[8:]
			}
			if err := one(b); err != nil {
				return "", err
			}
		}
		if done {
			c := qc.ConnectionState().PeerCertificates
			if len(c) == 0 {
				return "", errors.New("no certificate")
			}
			s := sha256.Sum256(c[0].Raw)
			return hex.EncodeToString(s[:]), nil
		}
	}
	return "", errors.New("no answer from the server")
}
