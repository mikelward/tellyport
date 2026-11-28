//go:build tools

package tailscaleengine

import (
	// Required by `gomobile bind` in Go module mode.
	_ "golang.org/x/mobile/bind"
)
