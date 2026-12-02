# Android socket-protection bridge design

Status: design verified against the pinned upstream source; implementation and device tests are still pending.

## Goal

Run the Arman VPN core and AYDIN in one Android package without sending the core's own network sockets back into its VPN TUN. AYDIN's ordinary WebView and in-process downloader sockets must remain inside the TUN.

Pinned upstream source: `armanlife/arman-vpn-client` at `feb27ff096b8b200473999c100fa62a184b13972`.

## Confirmed bridge mechanism

The gomobile/gobind documentation explicitly supports passing a Go interface implemented by Java into Go. This means the bridge can be implemented through the existing `core/mobile` AAR API; a custom JNI layer is not inherently required.

Proposed narrow boundary API in the Go mobile package:

```go
type SocketProtector interface {
    Protect(fd int) bool
}

func SetSocketProtector(p SocketProtector)
```

The Android service supplies an implementation whose method calls `VpnService.protect(fd)`. Keep the implementation object strongly reachable for as long as the Go core can open sockets. Register it before starting the core/VPN and clear it only after the core and its outbound workers have stopped.

The generated Java binding details must be confirmed by running the exact pinned gomobile toolchain; do not guess generated class names or method casing in application code.

## Socket creation path

The common protection point should be the Android implementation of the upstream `core/internal/egress` socket-control layer:

- For TCP, use `net.Dialer.Control`; inside its `syscall.RawConn.Control` callback call the registered protector with the raw fd. Return an error if protection fails, before connect proceeds.
- For UDP/QUIC, use `net.ListenConfig.Control` in the same way before the socket is bound/used.
- On Android, do not use desktop interface-binding logic. The Android hook protects the socket from the VPN route rather than binding it to a desktop interface index.
- When the VPN is off, the hook is a no-op.
- When the VPN is on and the callback is missing or returns false, fail closed for core-owned external sockets; silently continuing can create a routing loop.

This protects only sockets that actually use the shared egress layer. It does not magically protect direct `net.Dialer`, `net.DialUDP`, or third-party dialer calls.

## Production call sites to migrate/audit

At the pinned upstream revision:

1. `core/internal/egress/egress.go`: existing `Control`, `Dialer`, `ClientDialer`, and `ListenUDP` abstractions. This is the natural shared integration point.
2. `core/internal/tun/relay.go`: SOCKS5 TCP dialer currently creates a plain `net.Dialer`.
3. `core/internal/tun/socks5udp.go`: SOCKS5 UDP association creates a plain TCP control dialer and a direct UDP relay socket.
4. `core/internal/service/network.go`: custom `resolverDialer` reaches `resolver.Dial`; trace the final socket open and route it through the shared protected dialer.
5. `core/internal/resolver/resolver.go` and upstream proxy dialers: ensure any non-loopback upstream proxy connection is protected; loopback-only local proxy connections do not need to be forced through the physical network.
6. `core/internal/proxy/upstream_h3.go`: QUIC uses `egress.ListenUDP`, so it should inherit the UDP hook.
7. WARP's local SOCKS endpoint is loopback; do not incorrectly protect or reroute its local IPC-style socket. Its subsequent remote connections still need to follow the core's selected route.

Do not protect inbound local listeners, the TUN fd, Unix-domain control sockets, or local dashboard connections. Distinguish those from outbound internet sockets.

## VPN builder change

Only after socket protection is live and tested may `CoreService.applyApps()` stop excluding the AYDIN package from `VpnService.Builder`. In the all-apps mode, AYDIN's own WebView and in-process downloader then enter the TUN, while the Go core's protected sockets bypass it.

Per-app allow-list and bypass modes need a separate policy review: never construct a VPN allow-list that accidentally excludes AYDIN's own browser/download traffic.

## Required tests before enabling the UI

- Go unit tests: fake protector sees every created TCP and UDP fd; a false return aborts connect/bind.
- Android instrumentation: real `VpnService.protect(fd)` returns true for core-owned TCP and UDP sockets.
- Routing test: an in-process request from AYDIN WebView and an in-process downloader reports the VPN exit IP.
- Core test: API/account/bootstrap, TCP proxy and QUIC/HTTP3 remain reachable without looping into the TUN.
- Negative test: missing/failed protector does not silently start a VPN that blackholes traffic.
- Lifecycle: revoke, disconnect, service restart, Wi-Fi/mobile handoff, and VPN stop all clear or re-register the protector safely.
- Build: pin Go, gomobile, Flutter/NDK and native tunnel versions; build all supported ABIs in CI.

## References

- Upstream source: https://github.com/armanlife/arman-vpn-client/tree/feb27ff096b8b200473999c100fa62a184b13972
- gobind's documented Java-to-Go interface callbacks: https://github.com/golang/mobile/blob/master/cmd/gobind/doc.go

This document is not a working VPN implementation. It records the bridge design and test gates so the next code change can be reviewed and verified without risking the working AYDIN main branch.
