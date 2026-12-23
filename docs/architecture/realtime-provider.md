# Realtime Provider Architecture (ADR)

- Status: implemented; local verification only
- Date: 2026-12-21
- Scope: P3/P4/P5 provider boundary; real service credentials and cloud E2E remain later gates

## Decision

Keep the existing Qwen WebSocket path working, but do not make WebRTC implement the current `CallTransport` interface. `CallTransport` is a wire-level WSS contract: it pushes 20 ms PCM byte arrays, serializes screen images as protocol events, and receives decoded server events. WebRTC has different media ownership (RTP audio/video tracks) and a separate reliable DataChannel control plane. Forcing both into this interface would leak provider details into `DuplexCall` and invite incorrect buffering/replay semantics.

Use a provider-neutral **call-session** boundary above the wire/media adapters. The application owns user consent, screen projection, tool authorization/confirmation, and session lifecycle. A provider owns connection/signaling details and maps native provider events into KBot's semantic call events. The WSS adapter may continue using PCM/WebSocket internally; the WebRTC adapter owns an `org.webrtc` peer connection, audio device module, RTP tracks, and DataChannel.

```text
LiveHost / call coordinator
  ├── screen consent + ScreenContextProjector + VisualFrameGate
  ├── ToolDispatchGate + PhoneTools + confirmation UI
  └── RealtimeCallProvider.create(request)
        ├── QwenWebSocketProvider (existing implementation, first adapter)
        └── QwenWebRtcProvider (independent media/signaling adapter)
              ├── signaling/token source (injected; no long-lived key in APK)
              ├── RTP audio/video media path
              └── DataChannel control events
```

## Contract boundaries

1. **Provider selection/configuration**: a provider validates a typed request and creates one single-use call session. Provider identity, endpoint, model and auth material stay in provider-owned configuration; callers do not construct arbitrary credential-bearing URLs.
2. **Call session**: lifecycle (`open`, semantic events, screen/context input, tool result, response/cancel, `close`) only. It must expose capabilities so a caller can reject unsupported screen/tool paths before starting capture. It must never replay old audio, visual frames, or tool actions after reconnect.
3. **Media**: not part of a generic byte-stream transport. WSS maps PCM frames to its event protocol and uses the existing Android audio path. WebRTC owns negotiated RTP tracks and native audio processing. A shared higher-level interruption policy may request cancellation, but provider-specific playout flushing remains inside the adapter.
4. **Signaling and credentials**: separate injected interfaces. A signaling implementation can be a local fake for tests or a production HTTPS service. The Android app receives only a short-lived upstream credential for WSS (it inherits the upstream key’s permissions) or an SDP answer for WebRTC; the server-side long-term API key is never bundled, persisted in app preferences, logged, or accepted by the provider contract as a production credential.
5. **Application tools**: model function requests are untrusted proposals. They remain normalized events routed through the existing allowlist and dedupe, a comparison between the control the model last saw and the live one, native node revalidation, and explicit confirmation. Neither a provider nor a DataChannel may call Android tools directly.
6. **Observability**: log phase, provider ID, elapsed time, close reason, bounded retry count and sanitized error category. Do not log credentials, prompts, screen contents, audio, image bytes, or tool arguments/results.

## Implemented paths and limits

- `CloudRoutes` selects direct WSS, managed WSS or WebRTC. A missing build-time HTTPS origin disables managed modes. There is no silent fallback. The [Go gateway](../../server/realtime/README.md) is an independent single-owner process, not part of the phone’s LAN controller. The owner access code is sensitive, entered for one call, and must be rotated separately from the upstream key.
- `CloudConnections` owns each attempt. Its screen observer is a child of the attempt, and the model starts having seen no screen. The observer is joined and the session closed before backoff. The call-scoped tool gate keeps bounded duplicate history across reconnects. A changed target control, a different foreground app or a lost service refuses the action; changes elsewhere on the page do not. A tool result cannot undo a dispatched gesture.
- `QwenControl` shares the JSON event codec; `Conversation` shares reply IDs, interruption and a bounded FIFO for tool results. WSS uses `DuplexCall` for PCM. WebRTC uses `AndroidRtcPeer`, `RtcSound` and `ScreenVideo` for native audio and optional screen-only video. No camera or arbitrary capture source. The first incoming model channel selects the control channel. `session.updated` gates media. This is non-trickle ICE with no third-party STUN/TURN service configured.
- `io.github.webrtc-sdk:android:150.7871.10` is pinned in the catalog. The AAR contains armeabi-v7a, arm64-v8a, x86 and x86_64; the arm64 library is 12,328,304 bytes uncompressed. The universal debug APK grows by about 45 MiB. The Maven POM lists BSD-3-Clause; upstream WebRTC and wrapper notices are packaged under `assets/licenses`. See [upstream](https://github.com/webrtc-sdk/android). Only Android 14 arm64 was exercised here.

## Verification matrix

| Path | Evidence | Not proven |
|---|---|---|
| WSS + credentials | MockWebServer, `RealtimeProtocolTest`, `DuplexCallTest`, `RealtimeGatewayTest`, Go `httptest` | Actual workspace entitlement or session duration |
| WebRTC | `WebRtcTest` fake signaling and Android `RtcLoopbackTest` with two native peers, incoming RTP audio packet count, decoded synthetic video, DataChannel control/tool output | Cloud SDP compatibility, network traversal, intelligibility, real speaker/AEC |
| App | `CloudConnectionsTest`, `CloudConfirmationTest`, Android `ScreenBridgeTest` on the Settings display page | A live model initiating real cross-app actions or successful approval after a window change |
| Release | Single-worker unit tests, debug APK, one disposable emulator | Real account, physical device, 30-minute soak, external first-sound / stop-sound timing |

For reproduction and rollout constraints see [Live](../live.md). Production promotion requires the real-service and device gates, not just a passing local loopback.
