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


## Second-pass outbound-socket audit (upstream commit feb27ff096b8b200473999c100fa62a184b13972)

A repository-wide code search found additional core-owned sockets that do not all pass through the existing `egress` abstraction:

- `core/internal/tun/relay.go`: SOCKS5 TCP dialer is constructed with a plain `net.Dialer`.
- `core/internal/tun/socks5udp.go`: SOCKS5 UDP association opens its control TCP socket with a plain `net.Dialer`, then opens its relay socket with `net.DialUDP`.
- `core/internal/proxy/socks_udp.go`: server-side UDP associate binds a UDP listener with `net.ListenUDP`; this socket is an inbound local listener and should not be mistaken for an outbound core socket.
- `core/internal/proxy/upstream_h3.go`: HTTP/3 proxy uses `egress.ListenUDP`; this is an existing centralized egress path.
- `core/internal/controlplane/client.go` and `core/internal/service/network.go`: API and relay TCP connections use custom dialers/resolver paths; these need to be traced to the final socket creation call, not assumed protected from the type name alone.
- `core/internal/tunapi/socket_unix.go`: local Unix-domain control socket; it is not internet egress.
- Tests and diagnostic CLI commands also use direct `net.Dial` / `quic.DialAddr`; these must be separated from production Android call paths.

The Android build tag selects `egress_other.go`, whose documented design assumes whole-package self-exclusion. Thus the proposed Android hook cannot be limited to `egress.Control`: production paths using `net.Dialer`, `net.DialUDP`, and any resolver-specific dialers must be migrated or otherwise protected. UDP/QUIC is particularly important because a TCP-only fix would leave VPN bootstrap or HTTP/3 unable to reach its upstream.

## Safe next implementation sequence

1. Keep this branch as an audit/integration branch; do not merge a partially working VPN.
2. Add an Android-only socket-protection bridge to the native service and expose a narrow callback to the Go mobile core.
3. Replace every production core-owned outbound TCP/UDP socket creation with a shared Android-aware dialer/socket factory; leave inbound TUN/SOCKS listeners and local Unix sockets alone.
4. Add tests proving protected core sockets reach the physical network while ordinary AYDIN WebView/downloader traffic enters the TUN.
5. Only then change the VPN builder so the AYDIN package is no longer excluded.
6. Port the upstream VPN service lifecycle, consent flow, foreground notification and native tunnel library; integrate its Go AAR and NDK build in CI.
7. Test on a real Android device with packet/endpoint checks before producing a distributable APK.

This second-pass audit is not a code implementation. It narrows the blocker: socket protection must cover more than the Go `egress` package.
