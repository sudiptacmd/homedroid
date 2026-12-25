package main

import (
	"io"
	"net"
	"reflect"
	"testing"
	"time"
)

func TestParsePorts(t *testing.T) {
	got, err := parsePorts(" 8800, 8022,,8800 ")
	if err != nil || !reflect.DeepEqual(got, []int{8800, 8022}) {
		t.Fatalf("parsePorts = %v, %v", got, err)
	}
	if got, err := parsePorts(""); err != nil || got != nil {
		t.Fatalf("empty list = %v, %v; want no ports", got, err)
	}
	for _, bad := range []string{"0", "65536", "80a", "-1"} {
		if _, err := parsePorts(bad); err == nil {
			t.Errorf("parsePorts(%q) accepted a bad port", bad)
		}
	}
}

// The relay carries a request to the local service and the reply back, and the service sees
// EOF once the peer has sent everything, as with a direct connection.
func TestRelay(t *testing.T) {
	svc, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer svc.Close()
	go func() {
		c, err := svc.Accept()
		if err != nil {
			return
		}
		defer c.Close()
		req, _ := io.ReadAll(c) // returns at the peer's half-close
		_, _ = c.Write(append([]byte("echo:"), req...))
	}()

	front, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer front.Close()
	go func() {
		c, err := front.Accept()
		if err == nil {
			relay(c, svc.Addr().String())
		}
	}()

	peer, err := net.Dial("tcp", front.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	defer peer.Close()
	_ = peer.SetDeadline(time.Now().Add(5 * time.Second))
	if _, err := peer.Write([]byte("hello")); err != nil {
		t.Fatal(err)
	}
	_ = peer.(*net.TCPConn).CloseWrite()
	reply, err := io.ReadAll(peer)
	if err != nil || string(reply) != "echo:hello" {
		t.Fatalf("reply = %q, %v", reply, err)
	}
}

// A port with nothing listening on loopback closes the peer's connection instead of hanging.
func TestRelayClosedPort(t *testing.T) {
	l, _ := net.Listen("tcp", "127.0.0.1:0")
	dead := l.Addr().String()
	l.Close()

	a, b := net.Pipe()
	defer a.Close()
	go relay(b, dead)
	_ = a.SetDeadline(time.Now().Add(7 * time.Second))
	if _, err := a.Read(make([]byte, 1)); err == nil {
		t.Fatal("read succeeded on a relay to a closed port")
	}
}
