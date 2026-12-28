package tailscaleengine

import (
	"bytes"
	"net/http/httptest"
	"net/netip"
	"os"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/tailscale/wireguard-go/tun"
	"tailscale.com/ipn"
	"tailscale.com/ipn/ipnstate"
	"tailscale.com/net/netmon"
	"tailscale.com/tailcfg"
	"tailscale.com/tstest/integration/testcontrol"
	"tailscale.com/types/empty"
	"tailscale.com/types/key"
	"tailscale.com/wgengine/router"
)

type fakeTunDevice struct {
	packets chan []byte
	closed  atomic.Bool
	events  chan tun.Event
}

func newFakeTunDevice() *fakeTunDevice {
	return &fakeTunDevice{
		packets: make(chan []byte, 4),
		events:  make(chan tun.Event, 2),
	}
}

func (f *fakeTunDevice) File() *os.File { return nil }
func (f *fakeTunDevice) Read(bufs [][]byte, sizes []int, offset int) (int, error) {
	pkt, ok := <-f.packets
	if !ok {
		return 0, os.ErrClosed
	}
	copy(bufs[0][offset:], pkt)
	sizes[0] = len(pkt)
	return 1, nil
}
func (f *fakeTunDevice) Write(bufs [][]byte, offset int) (int, error) { return len(bufs), nil }
func (f *fakeTunDevice) MTU() (int, error)                            { return 1280, nil }
func (f *fakeTunDevice) Name() (string, error)                        { return "fake0", nil }
func (f *fakeTunDevice) Events() <-chan tun.Event                     { return f.events }
func (f *fakeTunDevice) BatchSize() int                               { return 1 }
func (f *fakeTunDevice) Close() error {
	if f.closed.CompareAndSwap(false, true) {
		close(f.packets)
		close(f.events)
	}
	return nil
}

func TestResolveExitNodeID_MatchesByIDAndHostNameAndIgnoresNonExitPeers(t *testing.T) {
	k1 := key.NewNode().Public()
	k2 := key.NewNode().Public()
	k3 := key.NewNode().Public()

	st := &ipnstate.Status{
		Peer: map[key.NodePublic]*ipnstate.PeerStatus{
			k1: {
				ID:             "node-uk-1",
				HostName:       "apple-tv-london",
				ExitNodeOption: true,
				Online:         true,
			},
			k2: {
				ID:             "node-au-shared",
				HostName:       "brothers-apple-tv",
				ExitNodeOption: true,
				Online:         true,
			},
			k3: {
				ID:             "node-laptop",
				HostName:       "work-laptop",
				ExitNodeOption: false,
				Online:         true,
			},
		},
	}

	id, name, ok := ResolveExitNodeID(st, "APPLE-TV-LONDON")
	if !ok || id != "node-uk-1" || name != "apple-tv-london" {
		t.Fatalf("expected match by hostname, got id=%q name=%q ok=%v", id, name, ok)
	}

	id, name, ok = ResolveExitNodeID(st, "node-au-shared")
	if !ok || id != "node-au-shared" || name != "brothers-apple-tv" {
		t.Fatalf("expected match by stable ID for shared exit node, got id=%q name=%q ok=%v", id, name, ok)
	}

	if _, _, ok := ResolveExitNodeID(st, "work-laptop"); ok {
		t.Fatalf("expected non-exit peer to be ignored")
	}
}

func TestBuildStatusSnapshot_ExtractsSortedExitNodesAndTailnetMetadata(t *testing.T) {
	k1 := key.NewNode().Public()
	k2 := key.NewNode().Public()

	st := &ipnstate.Status{
		BackendState: "Running",
		Self:         &ipnstate.PeerStatus{HostName: "google-tv-living-room"},
		CurrentTailnet: &ipnstate.TailnetStatus{
			Name: "family.ts.net",
		},
		Peer: map[key.NodePublic]*ipnstate.PeerStatus{
			k1: {
				ID:             "node-syd",
				HostName:       "sydney-apple-tv",
				ExitNodeOption: true,
				ExitNode:       true,
				Online:         true,
				Location: &tailcfg.Location{
					CountryCode: "AU",
					City:        "Sydney",
				},
			},
			k2: {
				ID:             "node-lon",
				HostName:       "london-apple-tv",
				ExitNodeOption: true,
				Online:         false,
				Location: &tailcfg.Location{
					CountryCode: "GB",
					City:        "London",
				},
			},
		},
	}

	snap := BuildStatusSnapshot(st, ipn.Running, "", true, "")
	if snap.BackendState != "Running" || snap.NodeName != "google-tv-living-room" || snap.TailnetName != "family.ts.net" {
		t.Fatalf("unexpected snapshot header: %+v", snap)
	}
	if snap.ActiveExitNode != "sydney-apple-tv" {
		t.Fatalf("expected activeExitNode=sydney-apple-tv, got %q", snap.ActiveExitNode)
	}
	if len(snap.ExitNodes) != 2 {
		t.Fatalf("expected 2 exit nodes, got %d", len(snap.ExitNodes))
	}
	if snap.ExitNodes[0].HostName != "london-apple-tv" || snap.ExitNodes[0].CountryCode != "GB" {
		t.Fatalf("expected london-apple-tv sorted first, got %+v", snap.ExitNodes[0])
	}
	if snap.ExitNodes[1].HostName != "sydney-apple-tv" || !snap.ExitNodes[1].Online {
		t.Fatalf("expected sydney-apple-tv sorted second, got %+v", snap.ExitNodes[1])
	}
}

func TestBuildStatusSnapshot_ReportsWhenTheSignInExpires(t *testing.T) {
	expiry := time.Date(2027, 3, 1, 12, 0, 0, 0, time.UTC)
	st := &ipnstate.Status{
		BackendState: "Running",
		Self:         &ipnstate.PeerStatus{HostName: "google-tv-living-room", KeyExpiry: &expiry},
	}
	if got := BuildStatusSnapshot(st, ipn.Running, "", true, "").KeyExpiryMs; got != expiry.UnixMilli() {
		t.Fatalf("expected keyExpiryMs=%d, got %d", expiry.UnixMilli(), got)
	}

	// Key expiry turned off for this device in the admin console.
	st.Self.KeyExpiry = nil
	if got := BuildStatusSnapshot(st, ipn.Running, "", true, "").KeyExpiryMs; got != 0 {
		t.Fatalf("expected no keyExpiryMs when the key doesn't expire, got %d", got)
	}
}

func TestOnNotify_SigningInAgainWhileRunningClearsTheSignInURL(t *testing.T) {
	e := &Engine{backendState: ipn.Running}
	url := "https://login.tailscale.com/a/0123456789"
	e.onNotify(ipn.Notify{BrowseToURL: &url})
	if e.authURL != url {
		t.Fatalf("expected the sign-in URL while signing in again, got %q", e.authURL)
	}

	// Already running, so no state change follows: only LoginFinished says it's done.
	e.onNotify(ipn.Notify{LoginFinished: &empty.Message{}})
	if e.authURL != "" {
		t.Fatalf("expected the sign-in URL cleared once signed in again, got %q", e.authURL)
	}
}

func TestAndroidRouter_CapturesIPv4AndIPv6Prefixes(t *testing.T) {
	r := &androidRouter{}
	err := r.Set(&router.Config{
		LocalAddrs: []netip.Prefix{
			netip.MustParsePrefix("100.64.0.10/32"),
			netip.MustParsePrefix("fd7a:115c:a1e0::10/128"),
		},
		Routes: []netip.Prefix{
			netip.MustParsePrefix("100.64.0.0/10"),
			netip.MustParsePrefix("fd7a:115c:a1e0::/48"),
		},
		NewMTU: 1280,
	})
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	v4, v6, routesCsv, mtu := r.snapshot()
	if v4 != "100.64.0.10/32" || v6 != "fd7a:115c:a1e0::10/128" || mtu != 1280 {
		t.Fatalf("unexpected router snapshot: v4=%q v6=%q mtu=%d", v4, v6, mtu)
	}
	if routesCsv != "100.64.0.0/10,fd7a:115c:a1e0::/48" {
		t.Fatalf("expected tailnet-only routes without default route, got %q", routesCsv)
	}

	// When an exit node is selected, router.Config includes 0.0.0.0/0 and ::/0.
	if err := r.Set(&router.Config{
		LocalAddrs: []netip.Prefix{netip.MustParsePrefix("100.64.0.10/32")},
		Routes: []netip.Prefix{
			netip.MustParsePrefix("100.64.0.0/10"),
			netip.MustParsePrefix("0.0.0.0/0"),
			netip.MustParsePrefix("::/0"),
		},
		NewMTU: 1280,
	}); err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	_, _, routesCsv, _ = r.snapshot()
	if routesCsv != "100.64.0.0/10,0.0.0.0/0,::/0" {
		t.Fatalf("expected default routes when requested by router, got %q", routesCsv)
	}
}

func TestBuildExitNodePrefs_ResumesWantRunningWhenSelectingNode(t *testing.T) {
	selectPrefs := buildExitNodePrefs("node-uk-1")
	if !selectPrefs.WantRunningSet || !selectPrefs.Prefs.WantRunning {
		t.Fatalf("expected WantRunning=true when selecting an exit node, got %+v", selectPrefs)
	}
	if !selectPrefs.ExitNodeIDSet || selectPrefs.Prefs.ExitNodeID != "node-uk-1" {
		t.Fatalf("expected ExitNodeID=node-uk-1, got %+v", selectPrefs)
	}

	clearPrefs := buildExitNodePrefs("")
	if clearPrefs.WantRunningSet {
		t.Fatalf("expected WantRunningSet=false when clearing exit node")
	}
	if !clearPrefs.ExitNodeIDSet || clearPrefs.Prefs.ExitNodeID != "" {
		t.Fatalf("expected empty ExitNodeID when clearing exit node, got %+v", clearPrefs)
	}
}

func TestSwappableTun_ReadsAfterSetAndClosesOldDeviceOnSwap(t *testing.T) {
	sw := newSwappableTun(1280)
	defer sw.Close()

	// Writes before a TUN is attached drop cleanly without error.
	if n, err := sw.Write([][]byte{[]byte("ping")}, 0); err != nil || n != 1 {
		t.Fatalf("expected clean drop before attach, got n=%d err=%v", n, err)
	}

	first := newFakeTunDevice()
	second := newFakeTunDevice()

	readDone := make(chan []byte, 1)
	go func() {
		buf := make([]byte, 64)
		sizes := make([]int, 1)
		n, err := sw.Read([][]byte{buf}, sizes, 0)
		if err != nil || n != 1 {
			readDone <- nil
			return
		}
		readDone <- append([]byte(nil), buf[:sizes[0]]...)
	}()

	// Attach first device, then immediately swap to second; Read must seamlessly
	// wake up and receive the packet from second while first is closed.
	sw.Set(first, 1400)
	sw.Set(second, 1420)
	if !first.closed.Load() {
		t.Fatalf("expected previous TUN device to be closed on swap")
	}

	second.packets <- []byte("hello-vpn")
	got := <-readDone
	if !bytes.Equal(got, []byte("hello-vpn")) {
		t.Fatalf("expected hello-vpn packet after swap, got %q", string(got))
	}

	if err := sw.Close(); err != nil {
		t.Fatalf("unexpected close error: %v", err)
	}
	if !second.closed.Load() {
		t.Fatalf("expected active TUN device to be closed on swappableTun.Close")
	}
}

type blockingStatusListener struct {
	started chan struct{}
	release chan struct{}
	got     chan string
}

func (l *blockingStatusListener) OnStatusChanged(statusJSON string) {
	select {
	case l.started <- struct{}{}:
	default:
	}
	<-l.release
	l.got <- statusJSON
}

func TestEmitStatus_PublishesAsynchronouslyWithoutBlockingCaller(t *testing.T) {
	listener := &blockingStatusListener{
		started: make(chan struct{}, 2),
		release: make(chan struct{}),
		got:     make(chan string, 4),
	}
	e := &Engine{
		listener:   listener,
		notifyCh:   make(chan struct{}, 1),
		vpnRunning: true,
	}
	go e.statusPublisherLoop()
	defer close(e.notifyCh)

	// Calling emitStatus twice while the listener is blocked must return immediately.
	e.emitStatus()
	<-listener.started
	e.emitStatus()

	close(listener.release)
	snapshot := <-listener.got
	if !bytes.Contains([]byte(snapshot), []byte(`"vpnRunning":true`)) {
		t.Fatalf("expected vpnRunning:true in published snapshot, got %s", snapshot)
	}
}

type failingTunProvider struct{}

func (failingTunProvider) OpenTun(string, string, string, string, int) int { return -1 }
func (failingTunProvider) ProtectSocket(int) bool                          { return true }
func (failingTunProvider) InterfacesJSON() string                          { return "" }

func TestReconfigureAndroidVPN_FailureInvalidatesReadinessAndClosesStaleTun(t *testing.T) {
	staleTun := newFakeTunDevice()
	sw := newSwappableTun(1280)
	defer sw.Close()
	sw.Set(staleTun, 1280)

	r := &androidRouter{}
	_ = r.Set(&router.Config{
		LocalAddrs: []netip.Prefix{netip.MustParsePrefix("100.64.0.10/32")},
		Routes:     []netip.Prefix{netip.MustParsePrefix("0.0.0.0/0")},
		NewMTU:     1280,
	})

	e := &Engine{
		tunProvider:    failingTunProvider{},
		routerCfg:      r,
		dnsCfg:         &androidDNS{},
		tunDev:         sw,
		notifyCh:       make(chan struct{}, 1),
		vpnRunning:     true,
		activeExitNode: "apple-tv-london",
	}

	err := e.reconfigureAndroidVPN()
	if err == nil {
		t.Fatalf("expected error when OpenTun returns -1")
	}
	if !staleTun.closed.Load() {
		t.Fatalf("expected stale TUN device to be closed when reconfiguration fails")
	}
	if e.vpnRunning {
		t.Fatalf("expected vpnRunning=false after reconfiguration failure")
	}
	if e.activeExitNode != "" {
		t.Fatalf("expected activeExitNode cleared after reconfiguration failure, got %q", e.activeExitNode)
	}
	if e.reconfigErr == "" || e.lastErr == "" {
		t.Fatalf("expected reconfigErr and lastErr populated, got reconfigErr=%q lastErr=%q", e.reconfigErr, e.lastErr)
	}
}

// testDevice stands in for Android: it reports a network that may be down, records each
// tunnel the engine asks for, and declines it.
type testDevice struct {
	online atomic.Bool
	opened chan string
}

func (d *testDevice) OpenTun(ipv4, _, _, _ string, _ int) int {
	select {
	case d.opened <- ipv4:
	default:
	}
	return -1
}
func (d *testDevice) ProtectSocket(int) bool { return true }
func (d *testDevice) InterfacesJSON() string {
	lo := `{"name":"lo","index":1,"mtu":65536,"up":true,"loopback":true,"addresses":["127.0.0.1/8"]}`
	if !d.online.Load() {
		return "[" + lo + "]"
	}
	return "[" + lo + `,{"name":"eth0","index":2,"mtu":1500,"up":true,"addresses":["192.0.2.5/24","fe80::1/64"]}]`
}

func startTestEngine(t *testing.T, device *testDevice) *Engine {
	t.Helper()
	t.Cleanup(func() { netmon.RegisterInterfaceGetter(nil) })
	e, err := NewEngine(t.TempDir(), "test-tv", device, nil)
	if err != nil {
		t.Fatalf("NewEngine: %v", err)
	}
	t.Cleanup(func() {
		e.backend.Shutdown()
		e.netMon.Close()
	})
	return e
}

// Starts the real Tailscale backend against a local control server, because a Tailscale
// update can compile and still panic or stall while starting.
func TestEngine_StartsAndSignsIn(t *testing.T) {
	control := &testcontrol.Server{DERPMap: &tailcfg.DERPMap{}, Logf: t.Logf}
	control.HTTPTestServer = httptest.NewServer(control)
	defer control.HTTPTestServer.Close()

	device := &testDevice{opened: make(chan string, 1)}
	device.online.Store(true)
	e := startTestEngine(t, device)
	if err := e.RestoreSession(); err != nil {
		t.Fatalf("RestoreSession: %v", err)
	}
	if state := e.buildCurrentSnapshot().BackendState; state != ipn.NeedsLogin.String() {
		t.Fatalf("a signed-out engine should need sign-in, got %s", state)
	}

	prefs := ipn.NewPrefs()
	prefs.ControlURL = control.HTTPTestServer.URL
	prefs.WantRunning = true
	if err := e.backend.Start(ipn.Options{UpdatePrefs: prefs}); err != nil {
		t.Fatalf("Start: %v", err)
	}
	if err := e.Reauthenticate(); err != nil {
		t.Fatalf("Reauthenticate: %v", err)
	}
	select {
	case ipv4 := <-device.opened:
		if !strings.HasPrefix(ipv4, "100.") {
			t.Fatalf("expected a tailnet address, got %q", ipv4)
		}
	case <-time.After(30 * time.Second):
		t.Fatalf("no tunnel was requested after signing in: %s", e.StatusJSON())
	}
	if err := e.Stop(); err != nil {
		t.Fatalf("Stop: %v", err)
	}
	if err := e.Logout(); err != nil {
		t.Fatalf("Logout: %v", err)
	}
}

// A TV can start Tellyport before its Wi-Fi is up.
func TestNetworkChanged_NoticesANetworkThatComesUpLater(t *testing.T) {
	device := &testDevice{opened: make(chan string, 1)}
	e := startTestEngine(t, device)
	if e.netMon.InterfaceState().AnyInterfaceUp() {
		t.Fatalf("expected no network at first")
	}
	changed := make(chan struct{}, 1)
	defer e.netMon.RegisterChangeCallback(func(delta *netmon.ChangeDelta) {
		if e.netMon.InterfaceState().AnyInterfaceUp() {
			select {
			case changed <- struct{}{}:
			default:
			}
		}
	})()

	device.online.Store(true)
	e.NetworkChanged()
	select {
	case <-changed:
	case <-time.After(30 * time.Second):
		t.Fatalf("Tailscale never noticed the network")
	}
}

func TestParseInterfaces_KeepsFlagsAndAddresses(t *testing.T) {
	got, err := parseInterfaces(`[{"name":"wlan0","index":7,"mtu":1500,"up":true,"addresses":["192.0.2.5/24"]},{"name":"dummy0","index":3,"mtu":1500,"addresses":[]}]`)
	if err != nil {
		t.Fatalf("parseInterfaces: %v", err)
	}
	if len(got) != 2 || got[0].Name != "wlan0" || got[0].Index != 7 || !got[0].IsUp() || got[1].IsUp() {
		t.Fatalf("unexpected interfaces: %+v", got)
	}
	if addrs, _ := got[0].Addrs(); len(addrs) != 1 || addrs[0].String() != "192.0.2.5/24" {
		t.Fatalf("unexpected addresses: %v", addrs)
	}
	if got[1].AltAddrs == nil {
		t.Fatalf("an interface with no address must not fall back to asking Go")
	}
	for _, bad := range []string{"", `[{"name":"wlan0","addresses":["fe80::1%wlan0/64"]}]`} {
		if _, err := parseInterfaces(bad); err == nil {
			t.Fatalf("expected an error for %q", bad)
		}
	}
}
