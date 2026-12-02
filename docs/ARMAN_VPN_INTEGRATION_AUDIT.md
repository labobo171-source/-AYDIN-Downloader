# Arman VPN integration audit for AYDIN

Status: investigation only. This branch is intentionally separate from `main`.
No VPN implementation or APK is claimed by this document.

## Repositories and pinned upstream source

- Host app: `labobo171-source/-AYDIN-Downloader`
- Upstream: `armanlife/arman-vpn-client`
- Audited upstream commit: `feb27ff096b8b200473999c100fa62a184b13972`
- Upstream license: GPL-3.0 (retain notices and provide corresponding source for distributed derivatives).

## Verified upstream Android architecture

- The Go core is built from `core/mobile` with gomobile into `app/android/app/libs/core.aar`; that AAR is not committed to upstream Git.
- The Android VPN interface is `CoreService.kt`, a `VpnService`.
- Packet forwarding is performed by the native `hev-socks5-tunnel` library, loaded by `Tun2Socks.kt`; upstream builds it with Android NDK/ndk-build.
- The Flutter UI communicates with the Go core through a local dashboard API and a native method channel named `app/android`.
- Upstream Android build currently pins NDK `30.0.16248370`; the Go module declares `1.27.2`; the Flutter package requires Dart SDK `^3.13.5`.
- Upstream Android manifest declares the VPN service with `BIND_VPN_SERVICE`, foreground service permissions, and a special-use foreground service type.

## Critical same-package routing constraint

Upstream `CoreService.applyApps()` excludes `packageName` from the VPN when routing is disabled, and excludes it in the normal bypass mode. Its comments explain that the core's own outbound connections must not be sent back into its own TUN interface.

AYDIN's browser and downloader share AYDIN's Android package/UID. If the upstream service is copied unchanged, excluding the host package also excludes AYDIN's own WebView and download traffic. Simply embedding the service or adding a Compose connect button would therefore not satisfy the requirement that AYDIN traffic traverses the VPN.

A true single-APK integration needs a tested per-socket bypass design: the Go core's outbound sockets must be protected with Android `VpnService.protect(fd)` before connect, while ordinary AYDIN browser/download sockets remain routed through the TUN. The upstream mobile core currently documents package-level self-exclusion as its loop-prevention mechanism; this audit has not found an existing socket-protection callback in its mobile API. All outbound paths (including TCP, TLS/HTTP2 and QUIC/UDP) would need coverage and regression tests before package-level exclusion can safely be removed.

## Host app baseline

- AYDIN is a Kotlin + Jetpack Compose application, minSdk 26, applicationId `com.aydin.downloader`.
- Its current Gradle build is a single Android application module and does not include Flutter, gomobile, or the upstream native tunnel.
- Its current Android manifest only declares Internet/network permissions and the launcher activity.

## Implementation gates

1. Design and test Go-core socket protection for every outbound transport; do not remove the package exclusion until this works.
2. Build the pinned Go mobile AAR and the upstream native tunnel for the required Android ABIs.
3. Integrate the VPN foreground service, VPN consent flow, lifecycle/network-change handling, local core API, and account/server UI into AYDIN.
4. Add GPL-3.0 notices and preserve upstream notices for all reused/modified code and dependencies.
5. Build the debug APK in GitHub Actions, inspect the artifact, and test real traffic from both AYDIN WebView and its downloader while connected.
6. Verify disconnect/revoke behavior, network changes, and that core traffic itself does not loop into the VPN.

Until all gates pass, do not label a UI control as a working VPN connection.

## Additional socket-protection finding

The Go core already centralizes several direct socket paths through `core/internal/egress` (`Dialer`, `ClientDialer`, and `ListenUDP`), whose `Control` callback runs before connect. However, Android currently compiles `egress_other.go` (`//go:build !windows && !darwin && (!linux || android)`), whose comment explicitly says Android relies on the app excluding itself from the VPN; the desktop interface-binding implementation is not built on Android. A possible single-package design is therefore to add an Android-specific socket-protection hook to this egress layer and wire it to `VpnService.protect(fd)` through the gomobile/native boundary. This is only a candidate design: it is not sufficient until every core outbound path, including UDP/QUIC and any dialer that bypasses egress, is audited and tested. The package's existing desktop `Control` support is not proof that Android sockets are currently protected.
