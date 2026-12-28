package tailscaleengine

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net/netip"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"

	"github.com/tailscale/wireguard-go/tun"
	"tailscale.com/control/controlclient"
	"tailscale.com/ipn"
	"tailscale.com/ipn/ipnauth"
	"tailscale.com/ipn/ipnlocal"
	"tailscale.com/ipn/ipnstate"
	"tailscale.com/ipn/store"
	"tailscale.com/net/dns"
	"tailscale.com/net/netmon"
	"tailscale.com/net/tsdial"
	"tailscale.com/tailcfg"
	"tailscale.com/tsd"
	"tailscale.com/types/logid"
	"tailscale.com/wgengine"
	"tailscale.com/wgengine/router"

	// Tailscale leaves these out unless they're imported: remote diagnostics from the
	// admin console, direct connections through home routers, and system proxies.
	_ "tailscale.com/feature/c2n"
	_ "tailscale.com/feature/condregister/portmapper"
	_ "tailscale.com/feature/condregister/useproxy"
)

// TunProvider is implemented by Android's TellyportTailscaleVpnService to manage
// the Android VpnService TUN file descriptor and protect outbound Tailscale sockets.
type TunProvider interface {
	// OpenTun opens or reconfigures the Android VpnService TUN interface and returns
	// the detached file descriptor (>= 0), or -1 on error. routesCsv is a comma-separated
	// list of CIDR prefixes (e.g. "100.64.0.0/10,0.0.0.0/0") requested by Tailscale's router.
	OpenTun(ipv4Cidr string, ipv6Cidr string, routesCsv string, dnsServer string, mtu int) int
	// ProtectSocket calls Android VpnService.protect(fd) to prevent routing loops.
	ProtectSocket(fd int) bool
	// InterfacesJSON returns the device's network interfaces as a JSON array (see
	// interfaceInfo), or an empty string when they can't be read.
	InterfacesJSON() string
}

// StatusListener receives serialized JSON StatusSnapshot updates whenever auth state,
// exit nodes, or VPN running state changes.
type StatusListener interface {
	OnStatusChanged(statusJSON string)
}

// ExitNodeInfo is the portable JSON representation of a discovered tailnet exit node
// (including both own exit nodes and exit nodes shared from other tailnets).
type ExitNodeInfo struct {
	ID          string `json:"id"`
	HostName    string `json:"hostName"`
	CountryCode string `json:"countryCode,omitempty"`
	City        string `json:"city,omitempty"`
	Online      bool   `json:"online"`
}

// StatusSnapshot is serialized to JSON and consumed by Kotlin's LibtailscaleStatusParser.
type StatusSnapshot struct {
	BackendState string `json:"backendState"`
	AuthURL      string `json:"authUrl,omitempty"`
	VpnRunning   bool   `json:"vpnRunning"`
	NodeName     string `json:"nodeName,omitempty"`
	TailnetName  string `json:"tailnetName,omitempty"`
	// KeyExpiryMs is when this device's sign-in expires (Unix milliseconds), or 0 when it doesn't.
	KeyExpiryMs    int64          `json:"keyExpiryMs,omitempty"`
	ActiveExitNode string         `json:"activeExitNode,omitempty"`
	ExitNodes      []ExitNodeInfo `json:"exitNodes"`
	ErrorMessage   string         `json:"errorMessage,omitempty"`
}

// Engine hosts an embedded Tailscale client (ipnlocal.LocalBackend + wgengine) for Tellyport.
type Engine struct {
	mu             sync.Mutex
	stateDir       string
	hostname       string
	tunProvider    TunProvider
	listener       StatusListener
	backend        *ipnlocal.LocalBackend
	netMon         *netmon.Monitor
	routerCfg      *androidRouter
	dnsCfg         *androidDNS
	tunDev         *swappableTun
	notifyCh       chan struct{}
	started        bool
	vpnRunning     bool
	backendState   ipn.State
	authURL        string
	activeExitNode string
	lastErr        string
	reconfigErr    string
}

// NewEngine constructs an embedded Tailscale client backed by stateDir.
func NewEngine(stateDir string, hostname string, tunProvider TunProvider, listener StatusListener) (*Engine, error) {
	if strings.TrimSpace(stateDir) == "" {
		return nil, errors.New("stateDir must not be empty")
	}
	if err := os.MkdirAll(stateDir, 0o700); err != nil {
		return nil, fmt.Errorf("create state dir: %w", err)
	}
	if strings.TrimSpace(hostname) == "" {
		hostname = "tellyport-tv"
	}

	e := &Engine{
		stateDir:    stateDir,
		hostname:    strings.TrimSpace(hostname),
		tunProvider: tunProvider,
		listener:    listener,
		routerCfg:   &androidRouter{},
		dnsCfg:      &androidDNS{},
		tunDev:      newSwappableTun(1280),
		notifyCh:    make(chan struct{}, 1),
	}

	registerAndroidSocketProtect(tunProvider)
	registerInterfaces(tunProvider)
	if err := e.initBackend(); err != nil {
		return nil, err
	}
	go e.statusPublisherLoop()
	return e, nil
}

func (e *Engine) initBackend() error {
	logf := func(format string, args ...any) {
		log.Printf("tailscaleengine: "+format, args...)
	}

	statePath := filepath.Join(e.stateDir, "tailscale.state")
	st, err := store.New(logf, statePath)
	if err != nil {
		return fmt.Errorf("open state store: %w", err)
	}

	sys := tsd.NewSystem()
	bus := sys.Bus.Get()
	sys.Set(st)

	netMon, err := netmon.New(bus, logf)
	if err != nil {
		return fmt.Errorf("read network interfaces: %w", err)
	}
	sys.Set(netMon)

	dialer := &tsdial.Dialer{Logf: logf}
	dialer.SetNetMon(netMon)
	dialer.SetBus(bus)
	sys.Set(dialer)

	metrics := sys.UserMetricsRegistry()
	ht := sys.HealthTracker.Get()
	ht.SetMetricsRegistry(metrics)

	eng, err := wgengine.NewUserspaceEngine(logf, wgengine.Config{
		EventBus:       bus,
		Tun:            e.tunDev,
		Router:         e.routerCfg,
		DNS:            e.dnsCfg,
		NetMon:         netMon,
		HealthTracker:  ht,
		Metrics:        metrics,
		Dialer:         dialer,
		ReconfigureVPN: e.reconfigureAndroidVPN,
		SetSubsystem:   sys.Set,
	})
	if err != nil {
		netMon.Close()
		return fmt.Errorf("create userspace wgengine: %w", err)
	}
	sys.Set(eng)

	var pubID logid.PublicID
	lb, err := ipnlocal.NewLocalBackend(logf, pubID, sys, controlclient.LoginDefault)
	if err != nil {
		eng.Close()
		netMon.Close()
		return fmt.Errorf("create local backend: %w", err)
	}
	lb.SetNotifyCallback(e.onNotify)
	e.backend = lb
	e.netMon = netMon
	return nil
}

func (e *Engine) failVPNReconfigure(err error) error {
	if e.tunDev != nil {
		e.tunDev.Set(nil, 0)
	}
	e.mu.Lock()
	e.vpnRunning = false
	e.activeExitNode = ""
	e.reconfigErr = err.Error()
	e.lastErr = err.Error()
	e.mu.Unlock()
	e.emitStatus()
	return err
}

func (e *Engine) reconfigureAndroidVPN() error {
	e.mu.Lock()
	provider := e.tunProvider
	ipv4, ipv6, routesCsv, mtu := e.routerCfg.snapshot()
	dnsServer := e.dnsCfg.primaryDNS()
	e.mu.Unlock()

	if provider == nil || (ipv4 == "" && ipv6 == "") {
		return nil
	}
	fd := provider.OpenTun(ipv4, ipv6, routesCsv, dnsServer, mtu)
	if fd < 0 {
		return e.failVPNReconfigure(errors.New("android VpnService.Builder.establish() returned invalid fd"))
	}

	tunDev, _, err := tun.CreateUnmonitoredTUNFromFD(fd)
	if err != nil {
		return e.failVPNReconfigure(fmt.Errorf("attach tun fd: %w", err))
	}

	e.tunDev.Set(tunDev, mtu)
	e.mu.Lock()
	e.vpnRunning = true
	e.reconfigErr = ""
	e.lastErr = ""
	e.mu.Unlock()

	e.emitStatus()
	return nil
}

// RestoreSession loads persisted Tailscale credentials and tailnet state without
// triggering interactive login, enabling zero-touch recovery after app restart or reboot.
func (e *Engine) RestoreSession() error {
	e.mu.Lock()
	lb := e.backend
	if lb == nil {
		e.mu.Unlock()
		return errors.New("tailscale backend is not initialized")
	}
	alreadyStarted := e.started
	e.mu.Unlock()

	if !alreadyStarted {
		if err := lb.Start(ipn.Options{}); err != nil {
			e.setError(err.Error())
			return err
		}
		e.mu.Lock()
		e.started = true
		e.mu.Unlock()
	}
	e.emitStatus()
	return nil
}

// Start brings the embedded Tailscale backend online. When authKey is empty, interactive
// browser sign-in is triggered if the node is not yet authenticated.
func (e *Engine) Start(authKey string) error {
	e.mu.Lock()
	lb := e.backend
	if lb == nil {
		e.mu.Unlock()
		return errors.New("tailscale backend is not initialized")
	}
	hostname := e.hostname
	e.lastErr = ""
	e.mu.Unlock()

	prefs := ipn.NewPrefs()
	prefs.WantRunning = true
	prefs.Hostname = hostname
	prefs.RouteAll = true
	prefs.CorpDNS = true

	opts := ipn.Options{
		UpdatePrefs: prefs,
		AuthKey:     strings.TrimSpace(authKey),
	}
	if err := lb.Start(opts); err != nil {
		e.setError(err.Error())
		return err
	}

	e.mu.Lock()
	e.started = true
	e.mu.Unlock()

	if strings.TrimSpace(authKey) == "" {
		st := lb.StatusWithoutPeers()
		if st != nil && st.BackendState == ipn.NeedsLogin.String() {
			lb.StartLoginInteractive(context.Background())
		}
	}
	e.emitStatus()
	return nil
}

// buildExitNodePrefs builds the MaskedPrefs update for SelectExitNode.
// When selecting an exit node, WantRunning is also set to true so the backend
// resumes cleanly if it was previously stopped (e.g. after switching to No VPN).
func buildExitNodePrefs(nodeID tailcfg.StableNodeID) *ipn.MaskedPrefs {
	mp := &ipn.MaskedPrefs{
		ExitNodeIDSet: true,
		ExitNodeIPSet: true,
	}
	if nodeID == "" {
		mp.Prefs.ExitNodeID = ""
		mp.Prefs.ExitNodeIP = netip.Addr{}
	} else {
		mp.WantRunningSet = true
		mp.Prefs.WantRunning = true
		mp.Prefs.ExitNodeID = nodeID
		mp.Prefs.ExitNodeIP = netip.Addr{}
	}
	return mp
}

// SelectExitNode switches the active Tailscale exit node in-place without tearing down the VPN.
// Pass an empty string to clear the exit node.
func (e *Engine) SelectExitNode(exitNodeIDOrName string) error {
	e.mu.Lock()
	lb := e.backend
	started := e.started
	e.mu.Unlock()
	if lb == nil {
		return errors.New("tailscale backend is not initialized")
	}

	if !started {
		if err := e.RestoreSession(); err != nil {
			return err
		}
	}

	target := strings.TrimSpace(exitNodeIDOrName)
	var nodeID tailcfg.StableNodeID
	var displayName string

	if target != "" {
		st := lb.Status()
		var ok bool
		nodeID, displayName, ok = ResolveExitNodeID(st, target)
		if !ok {
			msg := fmt.Sprintf("exit node %q not found on tailnet", target)
			e.setError(msg)
			return errors.New(msg)
		}
	}

	e.mu.Lock()
	e.reconfigErr = ""
	e.mu.Unlock()

	mp := buildExitNodePrefs(nodeID)
	if _, err := lb.EditPrefs(mp); err != nil {
		e.setError(err.Error())
		return err
	}

	e.mu.Lock()
	needsReplay := target != "" && !e.vpnRunning && e.reconfigErr == ""
	e.mu.Unlock()
	if needsReplay {
		if err := e.reconfigureAndroidVPN(); err != nil {
			return err
		}
	}

	e.mu.Lock()
	reconfigErr := e.reconfigErr
	if reconfigErr != "" {
		e.activeExitNode = ""
		e.lastErr = reconfigErr
		e.mu.Unlock()
		e.emitStatus()
		return errors.New(reconfigErr)
	}
	if target == "" {
		e.activeExitNode = ""
	} else {
		e.activeExitNode = displayName
	}
	e.lastErr = ""
	e.mu.Unlock()
	e.emitStatus()
	return nil
}

// Reauthenticate asks for a fresh interactive sign-in while staying signed in, renewing this
// device's key before it expires. The new sign-in URL arrives in the next status snapshot.
func (e *Engine) Reauthenticate() error {
	e.mu.Lock()
	lb := e.backend
	e.lastErr = ""
	e.mu.Unlock()
	if lb == nil {
		return errors.New("tailscale backend is not initialized")
	}
	if err := lb.StartLoginInteractive(context.Background()); err != nil {
		e.setError(err.Error())
		return err
	}
	e.emitStatus()
	return nil
}

// Logout signs out of the tailnet and clears local credentials.
func (e *Engine) Logout() error {
	e.mu.Lock()
	lb := e.backend
	e.mu.Unlock()
	if lb == nil {
		return nil
	}
	if err := lb.Logout(context.Background(), ipnauth.Self); err != nil {
		e.setError(err.Error())
		return err
	}
	e.tunDev.Set(nil, 0)
	e.mu.Lock()
	e.vpnRunning = false
	e.activeExitNode = ""
	e.authURL = ""
	e.mu.Unlock()
	e.emitStatus()
	return nil
}

// Stop disconnects the embedded Tailscale tunnel and closes the active Android TUN fd.
func (e *Engine) Stop() error {
	e.mu.Lock()
	lb := e.backend
	e.vpnRunning = false
	e.activeExitNode = ""
	e.mu.Unlock()

	if lb != nil {
		if _, err := lb.EditPrefs(&ipn.MaskedPrefs{
			WantRunningSet: true,
			Prefs:          ipn.Prefs{WantRunning: false},
		}); err != nil {
			log.Printf("tailscaleengine: failed to set WantRunning=false during Stop: %v", err)
		}
	}
	e.tunDev.Set(nil, 0)
	e.emitStatus()
	return nil
}

// NetworkChanged tells Tailscale to look at the network again. Android calls it when a
// network comes, goes or changes, since Tailscale itself only looks every ten minutes there.
func (e *Engine) NetworkChanged() {
	if e.netMon != nil {
		e.netMon.InjectEvent()
	}
}

// StatusJSON returns the current StatusSnapshot encoded as JSON.
func (e *Engine) StatusJSON() string {
	snap := e.buildCurrentSnapshot()
	raw, err := json.Marshal(snap)
	if err != nil {
		return "{}"
	}
	return string(raw)
}

func (e *Engine) onNotify(n ipn.Notify) {
	changed := false
	e.mu.Lock()
	if n.State != nil {
		e.backendState = *n.State
		if *n.State == ipn.Running {
			e.authURL = ""
		}
		changed = true
	}
	if n.BrowseToURL != nil && *n.BrowseToURL != "" {
		e.authURL = *n.BrowseToURL
		changed = true
	}
	// Signing in again while already running finishes without a state change: clear the URL here.
	if n.LoginFinished != nil {
		e.authURL = ""
		changed = true
	}
	if n.ErrMessage != nil && *n.ErrMessage != "" {
		e.lastErr = *n.ErrMessage
		changed = true
	}
	if n.NetMap != nil {
		changed = true
	}
	e.mu.Unlock()

	if changed {
		e.emitStatus()
	}
}

func (e *Engine) setError(msg string) {
	e.mu.Lock()
	e.lastErr = msg
	e.mu.Unlock()
	e.emitStatus()
}

// emitStatus schedules an asynchronous status publication outside any Tailscale
// callback (such as wgengine's ReconfigureVPN, which holds wgLock).
func (e *Engine) emitStatus() {
	if e.notifyCh == nil {
		return
	}
	select {
	case e.notifyCh <- struct{}{}:
	default:
	}
}

func (e *Engine) statusPublisherLoop() {
	for range e.notifyCh {
		e.mu.Lock()
		listener := e.listener
		e.mu.Unlock()
		if listener == nil {
			continue
		}
		listener.OnStatusChanged(e.StatusJSON())
	}
}

func (e *Engine) buildCurrentSnapshot() StatusSnapshot {
	e.mu.Lock()
	lb := e.backend
	state := e.backendState
	authURL := e.authURL
	vpnRunning := e.vpnRunning
	activeExitNode := e.activeExitNode
	errMsg := e.lastErr
	e.mu.Unlock()

	var st *ipnstate.Status
	if lb != nil {
		st = lb.Status()
	}
	snap := BuildStatusSnapshot(st, state, authURL, vpnRunning, activeExitNode)
	snap.ErrorMessage = errMsg
	return snap
}

// ResolveExitNodeID matches an exit node identifier (StableNodeID or HostName, case-insensitive)
// against all advertised exit nodes on the tailnet, including nodes shared from other tailnets.
func ResolveExitNodeID(st *ipnstate.Status, identifier string) (tailcfg.StableNodeID, string, bool) {
	if st == nil {
		return "", "", false
	}
	target := strings.TrimSpace(identifier)
	if target == "" {
		return "", "", false
	}
	for _, peer := range st.Peer {
		if peer == nil || !peer.ExitNodeOption {
			continue
		}
		if strings.EqualFold(string(peer.ID), target) || strings.EqualFold(peer.HostName, target) {
			name := strings.TrimSpace(peer.HostName)
			if name == "" {
				name = string(peer.ID)
			}
			return peer.ID, name, true
		}
	}
	return "", "", false
}

// BuildStatusSnapshot builds a portable StatusSnapshot from a Tailscale ipnstate.Status.
func BuildStatusSnapshot(
	st *ipnstate.Status,
	backendState ipn.State,
	authURL string,
	vpnRunning bool,
	activeExitNode string,
) StatusSnapshot {
	stateLabel := backendState.String()
	if st != nil && st.BackendState != "" {
		stateLabel = st.BackendState
	}

	snap := StatusSnapshot{
		BackendState:   stateLabel,
		AuthURL:        authURL,
		VpnRunning:     vpnRunning,
		ActiveExitNode: activeExitNode,
		ExitNodes:      make([]ExitNodeInfo, 0),
	}
	if st == nil {
		return snap
	}

	if st.Self != nil {
		snap.NodeName = st.Self.HostName
		if st.Self.KeyExpiry != nil && !st.Self.KeyExpiry.IsZero() {
			snap.KeyExpiryMs = st.Self.KeyExpiry.UnixMilli()
		}
	}
	if st.CurrentTailnet != nil {
		snap.TailnetName = st.CurrentTailnet.Name
	}
	if st.AuthURL != "" && snap.AuthURL == "" {
		snap.AuthURL = st.AuthURL
	}

	for _, peer := range st.Peer {
		if peer == nil || !peer.ExitNodeOption {
			continue
		}
		info := ExitNodeInfo{
			ID:       string(peer.ID),
			HostName: peer.HostName,
			Online:   peer.Online,
		}
		if peer.Location != nil {
			info.CountryCode = peer.Location.CountryCode
			info.City = peer.Location.City
		}
		snap.ExitNodes = append(snap.ExitNodes, info)
		if peer.ExitNode && snap.ActiveExitNode == "" {
			snap.ActiveExitNode = peer.HostName
		}
	}

	sort.Slice(snap.ExitNodes, func(i, j int) bool {
		return strings.ToLower(snap.ExitNodes[i].HostName) < strings.ToLower(snap.ExitNodes[j].HostName)
	})
	return snap
}

type androidRouter struct {
	mu     sync.Mutex
	ipv4   string
	ipv6   string
	routes []string
	mtu    int
}

func (r *androidRouter) Up() error { return nil }

func (r *androidRouter) Set(cfg *router.Config) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	if cfg == nil {
		r.ipv4 = ""
		r.ipv6 = ""
		r.routes = nil
		return nil
	}
	r.ipv4 = ""
	r.ipv6 = ""
	for _, addr := range cfg.LocalAddrs {
		if addr.Addr().Is4() && r.ipv4 == "" {
			r.ipv4 = addr.String()
		} else if addr.Addr().Is6() && r.ipv6 == "" {
			r.ipv6 = addr.String()
		}
	}
	routes := make([]string, 0, len(cfg.Routes))
	seen := make(map[string]struct{}, len(cfg.Routes))
	for _, pfx := range cfg.Routes {
		if !pfx.IsValid() {
			continue
		}
		s := pfx.Masked().String()
		if _, dup := seen[s]; !dup {
			seen[s] = struct{}{}
			routes = append(routes, s)
		}
	}
	r.routes = routes
	if cfg.NewMTU > 0 {
		r.mtu = cfg.NewMTU
	} else if r.mtu == 0 {
		r.mtu = 1280
	}
	return nil
}

func (r *androidRouter) UpdateMagicsockPort(uint16, string) error { return nil }
func (r *androidRouter) Close() error                             { return nil }

func (r *androidRouter) snapshot() (string, string, string, int) {
	r.mu.Lock()
	defer r.mu.Unlock()
	mtu := r.mtu
	if mtu <= 0 {
		mtu = 1280
	}
	return r.ipv4, r.ipv6, strings.Join(r.routes, ","), mtu
}

type androidDNS struct {
	mu      sync.Mutex
	primary string
}

func (d *androidDNS) SetDNS(cfg dns.OSConfig) error {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.primary = ""
	if len(cfg.Nameservers) > 0 {
		d.primary = cfg.Nameservers[0].String()
	}
	return nil
}

func (d *androidDNS) SupportsSplitDNS() bool { return false }
func (d *androidDNS) GetBaseConfig() (dns.OSConfig, error) {
	return dns.OSConfig{}, dns.ErrGetBaseConfigNotSupported
}
func (d *androidDNS) Close() error { return nil }

func (d *androidDNS) primaryDNS() string {
	d.mu.Lock()
	defer d.mu.Unlock()
	return d.primary
}

// swappableTun implements wireguard-go's tun.Device so wgengine can run continuously
// while Android's VpnService opens, reconfigures, or tears down TUN file descriptors.
type swappableTun struct {
	mu     sync.Mutex
	dev    tun.Device
	mtu    int
	events chan tun.Event
	ready  chan struct{}
	closed bool
}

func newSwappableTun(defaultMTU int) *swappableTun {
	if defaultMTU <= 0 {
		defaultMTU = 1280
	}
	return &swappableTun{
		mtu:    defaultMTU,
		events: make(chan tun.Event, 4),
		ready:  make(chan struct{}),
	}
}

func (s *swappableTun) Set(newDev tun.Device, mtu int) {
	s.mu.Lock()
	if s.closed {
		s.mu.Unlock()
		if newDev != nil {
			_ = newDev.Close()
		}
		return
	}
	old := s.dev
	s.dev = newDev
	if mtu > 0 {
		s.mtu = mtu
	}
	oldReady := s.ready
	s.ready = make(chan struct{})
	close(oldReady)
	ev := tun.Event(tun.EventDown)
	if newDev != nil {
		ev = tun.Event(tun.EventUp)
	}
	select {
	case s.events <- ev:
	default:
	}
	s.mu.Unlock()

	if old != nil {
		if err := old.Close(); err != nil {
			log.Printf("tailscaleengine: closing previous Android TUN fd returned error: %v", err)
		}
	}
}

func (s *swappableTun) File() *os.File {
	s.mu.Lock()
	dev := s.dev
	s.mu.Unlock()
	if dev == nil {
		return nil
	}
	return dev.File()
}

func (s *swappableTun) Read(bufs [][]byte, sizes []int, offset int) (int, error) {
	for {
		s.mu.Lock()
		if s.closed {
			s.mu.Unlock()
			return 0, os.ErrClosed
		}
		dev := s.dev
		ready := s.ready
		s.mu.Unlock()

		if dev == nil {
			<-ready
			continue
		}

		n, err := dev.Read(bufs, sizes, offset)
		if err == nil {
			return n, nil
		}

		s.mu.Lock()
		closed := s.closed
		swapped := s.dev != dev
		s.mu.Unlock()
		if closed {
			return 0, os.ErrClosed
		}
		if swapped {
			continue
		}
		return n, err
	}
}

func (s *swappableTun) Write(bufs [][]byte, offset int) (int, error) {
	s.mu.Lock()
	if s.closed {
		s.mu.Unlock()
		return 0, os.ErrClosed
	}
	dev := s.dev
	s.mu.Unlock()
	if dev == nil {
		return len(bufs), nil
	}
	return dev.Write(bufs, offset)
}

func (s *swappableTun) MTU() (int, error) {
	s.mu.Lock()
	dev := s.dev
	mtu := s.mtu
	s.mu.Unlock()
	if dev != nil {
		if devMTU, err := dev.MTU(); err == nil && devMTU > 0 {
			return devMTU, nil
		}
	}
	return mtu, nil
}

func (s *swappableTun) Name() (string, error) {
	s.mu.Lock()
	dev := s.dev
	s.mu.Unlock()
	if dev != nil {
		if name, err := dev.Name(); err == nil && name != "" {
			return name, nil
		}
	}
	return "tun0", nil
}

func (s *swappableTun) Events() <-chan tun.Event {
	return s.events
}

func (s *swappableTun) BatchSize() int {
	return 1
}

func (s *swappableTun) Close() error {
	s.mu.Lock()
	if s.closed {
		s.mu.Unlock()
		return nil
	}
	s.closed = true
	old := s.dev
	s.dev = nil
	close(s.ready)
	close(s.events)
	s.mu.Unlock()

	if old != nil {
		return old.Close()
	}
	return nil
}
