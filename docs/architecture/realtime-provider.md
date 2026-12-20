# Realtime Provider Architecture (ADR)

- Status: accepted for implementation
- Date: 2026-12-20
- Scope: P3/P4/P5 provider boundary; real service credentials and cloud E2E remain later gates

## Decision

Keep the existing Qwen WebSocket path working, but do not make WebRTC implement the current `CallTransport` interface. `CallTransport` is a wire-level WSS contract: it pushes 20 ms PCM byte arrays, serializes screen images as protocol events, and receives decoded server events. WebRTC has different media ownership (RTP audio/video tracks) and a separate reliable DataChannel control plane. Forcing both into this interface would leak provider details into `DuplexCall` and invite incorrect buffering/replay semantics.

Add a provider-neutral **call-session** boundary above the wire/media adapters. The application owns user consent, screen projection, tool authorization/confirmation, and session lifecycle. A provider owns connection/signaling details and maps native provider events into KBot's semantic call events. The WSS adapter may continue using PCM/WebSocket internally; a WebRTC adapter may own an `org.webrtc` peer connection, audio device module, RTP tracks, and DataChannel.

```text
LiveHost / call coordinator
  ├── screen consent + ScreenContextProjector + VisualFrameGate
  ├── ToolDispatchGate + PhoneTools + confirmation UI
  └── RealtimeCallProvider.create(request)
        ├── QwenWebSocketProvider (existing implementation, first adapter)
        └── QwenWebRtcProvider (later; independent media/signaling adapter)
              ├── signaling/token source (injected; no long-lived key in APK)
              ├── RTP audio/video media path
              └── DataChannel control events
```

## Contract boundaries

1. **Provider selection/configuration**: a provider validates a typed request and creates one single-use call session. Provider identity, endpoint, model and auth material stay in provider-owned configuration; callers do not construct arbitrary credential-bearing URLs.
2. **Call session**: lifecycle (`open`, semantic events, screen/context input, tool result, response/cancel, `close`) only. It must expose capabilities so a caller can reject unsupported screen/tool paths before granting consent. It must never replay old audio, visual frames, or tool actions after reconnect.
3. **Media**: not part of a generic byte-stream transport. WSS maps PCM frames to its event protocol and uses the existing Android audio path. WebRTC owns negotiated RTP tracks and native audio processing. A shared higher-level interruption policy may request cancellation, but provider-specific playout flushing remains inside the adapter.
4. **Signaling and credentials**: separate injected interfaces. A signaling implementation can be a local fake for tests or a production HTTPS service. The Android app receives only a short-lived scoped credential; the server-side long-term API key is never bundled, persisted in app preferences, logged, or accepted by the provider contract as a production credential.
5. **Application tools**: model function requests are untrusted proposals. They remain normalized events routed through the existing allowlist, dedupe, current-screen revision check, native node revalidation, and explicit confirmation. Neither a provider nor a DataChannel may call Android tools directly.
6. **Observability**: log phase, provider ID, elapsed time, close reason, bounded retry count and sanitized error category. Do not log credentials, prompts, screen contents, audio, image bytes, or tool arguments/results.

## Migration sequence and acceptance

### P0 — contract and inventory (this ADR)

- Record ownership, constraints, typed interfaces and test gates before changing providers.
- Keep current WSS behavior as baseline; no dependency or runtime change in this step.

### P1 — provider/session seam and fake

- **Implemented in this slice:** core provider/request/runtime/session and capability contracts; Qwen WebSocket adapter; LiveHost now receives a provider (defaulting to Qwen WSS) and rejects missing required capabilities; deterministic fake-provider lifecycle and cancellation/close tests. The wire-level `CallTransport` is used only inside the WSS adapter path and is not the provider-facing contract.
- Preserve current Qwen WSS behavior behind its adapter; keep existing protocol tests as regression gates.
- Add app-level provider failure/close-path coverage before beginning WebRTC work.
- Acceptance: existing core/app tests pass; fake tests need no network, microphone, simulator or cloud account; production build still selects WSS explicitly.

### P2 — WebRTC proof of architecture

- Select and pin an Android WebRTC implementation only after checking active maintenance, Android support, ABI/size impact, licensing, and reproducible Maven coordinates.
- Implement connection lifecycle and SDP/signaling against a local controlled fake first; then audio RTP and DataChannel control. Do not claim real-service compatibility from fake signaling.
- Explicitly test ICE/peer failure, cancellation during negotiation, duplicate/late DataChannel events, background/foreground, bounded queues, and release of peer/audio resources.
- Acceptance: Android instrumentation runs on one selected emulator/device; screenshots verify relevant UI state, and packet/audio capture is not collected without explicit test consent.

### P3/P4 screen and tool end-to-end

- Run controlled app-to-app scenarios with synthetic non-sensitive content and screenshots. Verify share-off sends nothing; share-on is revocable; sensitive/editable cases fail closed; stale revision and duplicate tool calls never dispatch; confirmation timeout denies; interruption never auto-replays an action.
- Keep image filtering claims limited to observed rules; it is not general-purpose DLP.

### P4 — real API gate (last)

- Requires a configured token/signaling backend, a test workspace/model with documented WebRTC entitlement, and explicit user-provided test credentials outside source control.
- Validate WebSocket and WebRTC as separate provider paths, collect real-device timing/quality evidence, and update privacy/operational docs. No cloud pass is inferred from a local mock.

## Resource and rollout constraints

- Use the existing low-resource Gradle wrapper, one worker, no parallel builds, and at most one emulator at a time.
- Do not add the native WebRTC dependency until P1's interface and fake tests pass; this avoids repeated large dependency downloads and ABI churn.
- Do not create a branch or worktree. Push small verified commits on the current branch. Merge to `main` only after P3/P4/P5 acceptance and the user-requested real API integration gate.

## Known open decisions

- Exact WebRTC Android artifact and version (must be researched and pinned before P2).
- Whether production signaling/token issuance is provided by an existing service or requires a new independently deployed backend. The Android `remote` module is a LAN control surface and is not presumed to be a public credential issuer.
- Which Qwen Omni Realtime WebRTC model/region/credential flow is enabled for the user's actual Bailian workspace. This must be confirmed during the real API gate, not assumed from client-side mocks.
