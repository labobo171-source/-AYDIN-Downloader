# Firefox Spider VPN integration status

Status: staged integration; not yet a working VPN inside AYDIN and no APK is claimed.

## Selected source

- AYDIN host: `labobo171-source/-AYDIN-Downloader`
- VPN source: `labobo171-source/firefox-spider-vpn`
- VPN source branch: `feature/aydin-socket-protection`
- Audited source commit: `f39479d493ca76646a766654239f65f2a987d957`
- The selected project is a standalone Flutter/Go VPN client. It is not a Firefox browser extension. Its Firefox Account sign-in and VPN engine are the parts being evaluated for native AYDIN integration.
- The VPN source is GPL-3.0; preserve the license and third-party notices and provide corresponding source for distributed derivatives.

## Socket-protection work completed in the VPN source branch

- Added a gomobile-facing `mobile.SocketProtector` interface and setters for a required-protection mode.
- Added a shared egress hook that calls Android `VpnService.protect(fd)` on outgoing TCP and UDP sockets and fails closed if protection is required but missing or rejected.
- Wired the Android `CoreService` to register the protector after establishing the VPN interface and before starting the TUN-to-SOCKS tunnel; the hook is cleared when stopping.
- Migrated the SOCKS5 UDP association's TCP control connection and UDP relay connection to `egress.ClientDialer`.
- Added unit tests for missing/failed protection and for the SOCKS5 association protecting both its TCP and UDP sockets.
- The HTTP/3 QUIC path already uses `egress.ListenUDP`. Resolver and control-plane paths were traced to the shared egress dialer. The server-side SOCKS UDP listener is an inbound local socket, not an outbound core socket; the Unix control socket is local IPC.

Relevant VPN-source commits:
- `00eeb74c196fc0743b4a8dd72e0d0a13043bbb41` — initial Android socket-protection bridge.
- `0eed59c4cc89a48bb7fa0ad5394d494efa4b3bee` — corrected validation workflow.
- `cac8a3d65b5d2f0686e800442b07758d3b9e3172` — protected SOCKS5 TCP/UDP association sockets.
- `5692643dd1563a1df380cb9923ed456cfce67535` — tests for both association sockets.
- `8a82636f0a33edf13d2f5361b518910ac5aaccfb` — register socket protection before establishing the VPN interface, closing a startup race.

## AYDIN host preparation completed on the feature branch

- Added `third_party/firefox-spider-vpn` as a Git submodule pinned to the audited source commit above.
- Added the native `Tun2Socks.kt` JNI wrapper under AYDIN's own package, `com.aydin.downloader`.
- Configured AYDIN's Android Gradle build to compile the upstream `hev-socks5-tunnel` native library with the AYDIN JNI package/class names and include the generated Go `core.aar`.
- Updated GitHub Actions to check out submodules, install the pinned Go/mobile toolchain and Android NDK, generate `core.aar`, and then assemble the debug APK.
- These are build preparations only. The VPN service, consent flow, core startup/configuration, AYDIN-in-VPN routing policy, and UI controls are not yet integrated.

## Native AYDIN VPN service added (not yet build-verified)

- Added `AydinVpnService`, an Android `VpnService` that starts the pinned Go mobile core, opens the core's TUN listener, establishes IPv4/IPv6 routes, starts the native tun2socks bridge, and registers the socket-protection callback.
- The AYDIN package is not excluded from the VPN: ordinary AYDIN browser/download traffic is intended to traverse the VPN, while core-owned sockets use Android `VpnService.protect(fd)`.
- Added foreground notification with a stop action, VPN consent flow, basic tunnel health polling, and physical-network handoff notifications to the core.
- Added a connect/disconnect control to AYDIN's home screen and registered the service and Android foreground-service permissions in the manifest.
- Fixed the CI order so JDK is installed before `gomobile bind`.
- These changes have only been committed to the feature branch. GitHub currently reports zero Actions runs for this branch, so Kotlin compilation, native linking, AAR generation and APK assembly are not verified.

## Firefox Account sign-in added (not yet build/device verified)

- Added a native Android sign-in screen that opens Mozilla's official `accounts.firefox.com` page inside AYDIN.
- Added an origin-restricted AndroidX WebMessageListener for the Firefox WebChannel. It accepts only the 64-character FxA session token message from the top-level Firefox Accounts origin; the token is kept in memory and sent directly to the core's authenticated loopback API.
- Added the Spider core API client for opening/closing its sign-in proxy, starting browser sign-in, polling the sign-in state, and cancelling an unfinished sign-in.
- Added a local-only Android network security exception for the core API at 127.0.0.1; all other cleartext traffic remains disabled.
- Added an AYDIN home-screen action to sign in/add a Firefox account.
- VPN startup now checks for an enabled account in the ready state before establishing the device-wide tunnel.
- The WebView uses the core's sign-in proxy when AndroidX WebKit supports proxy override; otherwise it falls back to the WebView's normal network path.

## Remaining verification gates

The sign-in and VPN service source changes are committed, but no Android build or device test has run yet. In particular, we have not verified the AndroidX WebKit WebMessageListener/ProxyController integration against the actual installed WebView, the generated gomobile API signatures, the native tun2socks link, the Firefox WebChannel token exchange, or a successful end-to-end VPN route. Do not treat this branch as a release APK until those checks pass.

## AYDIN integration gates

1. Pin the selected VPN source in AYDIN and build its Go mobile AAR with the exact gomobile/Go toolchain.
2. Build the upstream `hev-socks5-tunnel` native library for AYDIN's supported Android ABIs.
3. Port the minimal Android `VpnService` lifecycle into Kotlin/Compose without replacing AYDIN's `applicationId`, launcher, browser, or download manager.
4. Adapt the upstream routing policy: AYDIN itself must be included in the VPN so its WebView and downloads use the tunnel; core-owned sockets must bypass it through `protect(fd)`. Do not remove package exclusion until the bridge is compiled and verified.
5. Add VPN consent, foreground-service notification, disconnect/revoke handling, network handoff, account/server controls, and persistent core configuration.
6. Run Go tests, Android native builds, and APK assembly in CI; then test real browser and download traffic on a device and verify the exit IP.

## Current CI and release status

- AYDIN's Android workflow now includes `feature/firefox-spider-vpn-integration` in its push triggers and retains manual `workflow_dispatch`.
- The VPN-source validation workflow has not yet registered a new run for the latest branch commits. Therefore its latest Go tests are not confirmed green.
- No VPN integration has been merged into AYDIN's `main` branch.
- No APK containing Firefox Spider VPN has been built or tested.
