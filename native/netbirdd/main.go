// Command netbirdd joins Homedroid to a NetBird network without root or a VPN slot.
//
// It runs the NetBird client on a userspace network stack with local forwarding on, so a
// connection to the phone's NetBird address is dialed to 127.0.0.1 on the same port and
// every module is reachable at <netbird-ip>:<port>, as with Tailscale. Which peers may
// connect is up to the NetBird access policies. An optional SOCKS5 proxy on loopback lets
// modules reach the network. Status is served as JSON over a Unix socket.
package main

import (
	"context"
	"encoding/json"
	"errors"
	"flag"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/netbirdio/netbird/client/embed"
	"github.com/things-go/go-socks5"
)

var (
	stateDir      = flag.String("statedir", ".", "directory for the peer's config and state")
	socketPath    = flag.String("socket", "netbirdd.sock", "Unix socket serving GET /status")
	hostname      = flag.String("hostname", "homedroid", "peer name in the NetBird network")
	managementURL = flag.String("management-url", "", "management server; empty for NetBird Cloud")
	socksAddr     = flag.String("socks5", "", "loopback address for an outbound SOCKS5 proxy; empty for none")
	logLevel      = flag.String("log-level", "info", "log level")
)

// envSetupKey carries the setup key, kept out of argv so other processes can't read it.
const envSetupKey = "NB_SETUP_KEY"

type daemon struct {
	mu      sync.Mutex
	client  *embed.Client
	running bool
	lastErr string
}

func main() {
	flag.Parse()
	log.SetFlags(0)

	key := os.Getenv(envSetupKey)
	_ = os.Unsetenv(envSetupKey)
	if key == "" {
		log.Fatalf("%s is not set", envSetupKey)
	}
	// Read by the packet filter when the engine starts.
	if err := os.Setenv("NB_ENABLE_NETSTACK_LOCAL_FORWARDING", "true"); err != nil {
		log.Fatal(err)
	}

	client, err := embed.New(embed.Options{
		DeviceName:    *hostname,
		SetupKey:      key,
		ManagementURL: *managementURL,
		ConfigPath:    filepath.Join(*stateDir, "config.json"),
		StatePath:     filepath.Join(*stateDir, "state.json"),
		LogOutput:     os.Stderr,
		LogLevel:      *logLevel,
	})
	if err != nil {
		log.Fatalf("netbird: %v", err)
	}
	d := &daemon{client: client}

	ln, err := listenUnix(*socketPath)
	if err != nil {
		log.Fatal(err)
	}
	go func() { log.Print(http.Serve(ln, http.HandlerFunc(d.serveStatus))) }()

	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGTERM, syscall.SIGINT)
	defer stop()
	if !d.start(ctx) {
		return
	}
	if *socksAddr != "" {
		go serveSocks(*socksAddr, client)
	}
	<-ctx.Done()

	stopCtx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	if err := client.Stop(stopCtx); err != nil {
		log.Printf("stop: %v", err)
	}
}

// start retries until the client is up or ctx ends, keeping the last error for /status.
// A bad setup key or an unreachable server would otherwise only show up in the log.
func (d *daemon) start(ctx context.Context) bool {
	wait := 10 * time.Second
	for {
		startCtx, cancel := context.WithTimeout(ctx, 2*time.Minute)
		err := d.client.Start(startCtx)
		cancel()
		d.mu.Lock()
		d.running = err == nil
		if err != nil {
			d.lastErr = err.Error()
		} else {
			d.lastErr = ""
		}
		d.mu.Unlock()
		if err == nil {
			log.Print("connected")
			return true
		}
		log.Printf("start: %v (retrying in %s)", err, wait)
		select {
		case <-ctx.Done():
			return false
		case <-time.After(wait):
		}
		wait = min(wait*2, 5*time.Minute)
	}
}

type status struct {
	State          string `json:"state"` // Starting, Running or Error
	Error          string `json:"error,omitempty"`
	IP             string `json:"ip,omitempty"`
	FQDN           string `json:"fqdn,omitempty"`
	Management     bool   `json:"management"`
	Signal         bool   `json:"signal"`
	Peers          int    `json:"peers"`
	PeersConnected int    `json:"peersConnected"`
}

func (d *daemon) serveStatus(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet || r.URL.Path != "/status" {
		http.NotFound(w, r)
		return
	}
	d.mu.Lock()
	running, lastErr := d.running, d.lastErr
	d.mu.Unlock()

	s := status{State: "Starting", Error: lastErr}
	if lastErr != "" {
		s.State = "Error"
	}
	if running {
		s.State = "Running"
		// The status type lives in netbird's internal/peer, which can't be named from here.
		if full, err := d.client.Status(); err == nil {
			s.IP, _, _ = strings.Cut(full.LocalPeerState.IP, "/")
			s.FQDN = full.LocalPeerState.FQDN
			s.Management = full.ManagementState.Connected
			s.Signal = full.SignalState.Connected
			s.Peers = len(full.Peers)
			for _, p := range full.Peers {
				if p.ConnStatus.String() == "Connected" {
					s.PeersConnected++
				}
			}
		}
	}
	w.Header().Set("Content-Type", "application/json")
	if err := json.NewEncoder(w).Encode(s); err != nil {
		log.Printf("status: %v", err)
	}
}

func listenUnix(path string) (net.Listener, error) {
	// "@name" is Linux's abstract namespace: no file to clean up or restrict.
	if strings.HasPrefix(path, "@") {
		return net.Listen("unix", path)
	}
	if err := os.Remove(path); err != nil && !errors.Is(err, os.ErrNotExist) {
		return nil, err
	}
	ln, err := net.Listen("unix", path)
	if err != nil {
		return nil, err
	}
	return ln, os.Chmod(path, 0o600)
}

// serveSocks only binds loopback: the proxy has no authentication.
func serveSocks(addr string, client *embed.Client) {
	host, _, err := net.SplitHostPort(addr)
	if err != nil || !net.ParseIP(host).IsLoopback() {
		log.Printf("socks5: %q is not a loopback address, proxy disabled", addr)
		return
	}
	server := socks5.NewServer(
		socks5.WithDial(client.DialContext),
		socks5.WithLogger(socks5.NewLogger(log.New(io.Discard, "", 0))),
	)
	log.Printf("socks5 proxy on %s", addr)
	if err := server.ListenAndServe("tcp", addr); err != nil {
		log.Printf("socks5: %v", err)
	}
}
