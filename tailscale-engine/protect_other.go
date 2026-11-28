//go:build !android

package tailscaleengine

func registerAndroidSocketProtect(_ TunProvider) {
	// Android VpnService.protect(fd) is only needed on android builds.
}
