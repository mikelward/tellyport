package tailscaleengine

import (
	"encoding/json"
	"fmt"
	"net"
	"net/netip"

	"tailscale.com/net/netmon"
)

// interfaceInfo is one network interface as Kotlin's networkInterfacesJson describes it.
type interfaceInfo struct {
	Name         string   `json:"name"`
	Index        int      `json:"index"`
	MTU          int      `json:"mtu"`
	Up           bool     `json:"up"`
	Loopback     bool     `json:"loopback"`
	PointToPoint bool     `json:"pointToPoint"`
	Addresses    []string `json:"addresses"`
}

// parseInterfaces converts Android's interface list to the form Tailscale's monitor reads.
func parseInterfaces(raw string) ([]netmon.Interface, error) {
	var infos []interfaceInfo
	if err := json.Unmarshal([]byte(raw), &infos); err != nil {
		return nil, fmt.Errorf("parse network interfaces: %w", err)
	}
	ret := make([]netmon.Interface, 0, len(infos))
	for _, info := range infos {
		var flags net.Flags
		if info.Up {
			flags |= net.FlagUp
		}
		if info.Loopback {
			flags |= net.FlagLoopback
		}
		if info.PointToPoint {
			flags |= net.FlagPointToPoint
		}
		// Never nil: Tailscale would then ask Go for the addresses, which Android refuses.
		addrs := make([]net.Addr, 0, len(info.Addresses))
		for _, a := range info.Addresses {
			pfx, err := netip.ParsePrefix(a)
			if err != nil {
				return nil, fmt.Errorf("parse an address of %s: %w", info.Name, err)
			}
			addrs = append(addrs, &net.IPNet{
				IP:   pfx.Addr().AsSlice(),
				Mask: net.CIDRMask(pfx.Bits(), pfx.Addr().BitLen()),
			})
		}
		ret = append(ret, netmon.Interface{
			Interface: &net.Interface{Index: info.Index, MTU: info.MTU, Name: info.Name, Flags: flags},
			AltAddrs:  addrs,
		})
	}
	return ret, nil
}

// registerInterfaces has Tailscale ask Android for the interfaces, because Android doesn't
// let Go's net.Interfaces read them.
func registerInterfaces(provider TunProvider) {
	if provider == nil {
		return
	}
	netmon.RegisterInterfaceGetter(func() ([]netmon.Interface, error) {
		return parseInterfaces(provider.InterfacesJSON())
	})
}
