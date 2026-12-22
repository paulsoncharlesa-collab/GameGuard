# GameGuard

GameGuard is an Android project for privacy-first, local game-ad filtering.

## Project status

This repository currently contains the Android application foundation and automated debug-build workflow. **Ad blocking is not implemented yet.** The dashboard preview switch is illustrative only and does not filter network traffic.

## Design goals

- No root required.
- Filtering is performed locally on the device.
- No GameGuard traffic relay or analytics collection.
- Be transparent about limits: ads served from the same domains as game content may not be blockable without breaking the game.

## Build

GitHub Actions builds the debug APK on pushes to `main` and on pull requests. The APK is published as a workflow artifact.

## Privacy

The intended architecture uses Android's local VPN capability for on-device filtering. GameGuard is not intended to route user traffic through a remote VPN server.
