//go:build android

package tailscaleengine

import (
	"log"

	"tailscale.com/net/netns"
)

func registerAndroidSocketProtect(provider TunProvider) {
	if provider == nil {
		return
	}
	netns.SetAndroidProtectFunc(func(fd int) error {
		if !provider.ProtectSocket(fd) {
			log.Printf("tailscaleengine: VpnService.protect(%d) returned false", fd)
		}
		return nil
	})
}
