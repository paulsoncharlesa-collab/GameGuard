# GameGuard

GameGuard is a privacy-first Android project exploring local ad-domain filtering without root access.

## Project status

The Android app foundation and GitHub Actions build pipeline are in place. The current development milestone adds and tests the local hostname matching logic used by a future filtering service.

**The app does not yet block network traffic.** A working Android VPN service, DNS handling, rule management, and device testing are still required before ad blocking is available.

## Design goals

- Run filtering locally on the Android device.
- Do not route user traffic through GameGuard-operated servers.
- Do not collect browsing, app-usage, or traffic data.
- Support user-controlled allow/block rules.
- Be transparent that domain filtering cannot reliably block ads served from the same domains as app content.

## Build

GitHub Actions runs unit tests and builds a debug APK on pushes to `main`. The APK is published as a workflow artifact.

## Current technical milestone

`AdDomainFilter` performs exact-domain and subdomain matching with case-insensitive hostname normalization. It is a local rule-matching component only; it is not connected to Android network traffic yet.
