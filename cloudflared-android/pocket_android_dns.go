package main

import (
	"context"
	"net"
	"os"
	"time"
)

// Pocket Server modification: Android does not expose DNS servers through a
// conventional /etc/resolv.conf. The Android app discovers the active
// network's resolver and supplies its address in POCKET_DNS_SERVER.
func init() {
	dnsServer := os.Getenv("POCKET_DNS_SERVER")
	if dnsServer == "" {
		return
	}

	net.DefaultResolver = &net.Resolver{
		PreferGo: true,
		Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
			dialer := net.Dialer{Timeout: 5 * time.Second}
			return dialer.DialContext(ctx, network, dnsServer)
		},
	}
}
