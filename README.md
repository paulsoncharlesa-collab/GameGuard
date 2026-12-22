# GameGuard

GameGuard is a privacy-first Android prototype for local ad-domain filtering without root access.

## Current milestone

- Local hostname rule matching with unit tests.
- Android VPN service with a foreground notification and start/stop controls.
- DNS-only routing: only queries to GameGuard's private DNS endpoint enter the VPN; other app traffic is not routed through it.
- Matching domains receive an NXDOMAIN response. Other DNS queries are forwarded directly from the device to Cloudflare DNS using a VPN-protected socket.
- Unit tests cover blocked queries, forwarded queries, and ignoring non-DNS packets.

**This is an early prototype, not a finished ad blocker.** The starter blocklist is small. DNS-over-HTTPS, DNS-over-TLS, IPv6 DNS, DNS-over-TCP, encrypted in-app ad delivery, and ads served from first-party content domains are not comprehensively filtered. Some Android apps may use their own encrypted DNS and bypass this DNS-only filter. Device testing is required before relying on it.

## Privacy

GameGuard does not operate a proxy server and does not collect or upload traffic logs. DNS queries not blocked locally are sent directly from the device to the configured upstream resolver.

## Build

GitHub Actions runs unit tests and builds a debug APK on pushes to the main branch.
