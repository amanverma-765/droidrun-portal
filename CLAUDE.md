# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

Droidrun Portal is an Android accessibility service app that provides real-time UI element data collection and device control for automation. It exposes device state and actions through three local APIs (HTTP REST, WebSocket JSON-RPC, ContentProvider/ADB) and supports outbound reverse WebSocket connections for cloud control. It also streams the screen via WebRTC.

## Build & Development Commands

```bash
# Build debug APK
./gradlew assembleDebug

# Build release APK
./gradlew assembleRelease

# Run unit tests (both :app and :app:controller)
./gradlew test

# Run a single test class
./gradlew test --tests "com.droidrun.portal.events.EventHubTest"

# Install debug APK to connected device
./gradlew installDebug
```

- JDK 17 required (CI uses `temurin` distribution)
- Version is managed in `gradle.properties` (`versionCode`/`versionName`)
- Multi-module project: `:app` (host) + `:app:controller` (Riva Controller SDK)

## Architecture

### Module Structure

- **`:app:controller`** (`com.riva.core.controller`) — Riva Controller SDK. All accessibility automation logic: element scanning, gesture dispatch, text input, screenshots, overlay rendering. Designed as an agent-first automation API.
- **`:app`** (`com.droidrun.portal`) — Thin host app providing Android services (AccessibilityService, IME, servers), UI, and API transports.

### Riva Controller SDK (`:app:controller`)

Entry point: `RivaController.create(context, bridge, keyboard?, config)` — singleton via `getInstance()`.

**Public API**: `getElements()`, `getFullTree()`, `getDeviceState()`, `tap()`/`swipe()`/`scroll()`, `typeText()`/`clearText()`/`deleteText()`, `navigate()`, `takeScreenshot()`, overlay control.

**Host interfaces** (implemented by the app):
- `AccessibilityServiceBridge` — wraps framework AccessibilityService methods
- `KeyboardBridge` — optional, wraps custom IME

**Models**: `UiElement` (pure data, no nodeInfo), `Bounds`, `DeviceState`, `ScreenInfo`, `ElementType`
**Actions**: `ActionResult` (sealed: Success/Failure), `ScrollDirection`, `NavigationAction`

**Internal components** (not public):
- `ElementScanner` — tree walk → `ScanResult(elements, rawNodes, indexMap)`
- `NodePool` — double-buffer nodeInfo lifecycle management
- `GestureDispatcher` — builds GestureDescription, delegates to bridge
- `TextInputController` — IME-first, ACTION_SET_TEXT fallback
- `ScreenshotController` — overlay hide/restore + bridge.takeScreenshot()
- `RefreshLoop` — Handler+Runnable 250ms periodic scan
- `AccessibilityTreeBuilder` — full tree → JSONObject
- `OverlayController` / `OverlayRenderer` — TYPE_ACCESSIBILITY_OVERLAY rendering

### Core Request Flow

All four API surfaces converge on the same execution path:

```
DroidrunContentProvider (ADB)  ──┐
SocketServer (HTTP)            ──┤──→ ActionDispatcher ──→ ApiHandler ──→ StateRepository ──→ RivaController
PortalWebSocketServer          ──┘                              ├──→ ForceStopAutomation
ReverseConnectionService       ─┘                               ├──→ InstallManager
                                                                └──→ StreamApiHandler
```

- **`ActionDispatcher`** (`api/`) — Normalizes action names via `normalizeMethod()` and routes to `ApiHandler`. Used by all server transports.
- **`ApiHandler`** (`api/`) — Core API handler for taps, swipes, screenshots, text input, package listing, etc. Delegates to extracted modules: `ForceStopAutomation`, `InstallManager`, `StreamApiHandler`.
- **`ForceStopAutomation`** (`api/`) — UI automation for force-stopping apps via Settings accessibility tree inspection. Has own `FsNode` class + `scanCurrentTree()` for raw nodeInfo ACTION_CLICK.
- **`InstallManager`** (`api/`) — APK installation via PackageInstaller API with URL download, split APK support, and permission checks.
- **`StreamApiHandler`** (`api/`) — WebRTC streaming API: start/stop stream, offer/answer/ICE signaling.
- **`StateRepository`** (`state/`) — Thin facade wrapping `RivaController` for accessibility tree data, device state, and overlay control.

### Server Layer

- **`SocketServer`** (`server/`) — HTTP REST server for API access.
- **`PortalWebSocketServer`** (`server/`) — Local WebSocket JSON-RPC server with event broadcasting via `EventHub`.
- **`DroidrunContentProvider`** (`server/`) — Handles ADB `content query`/`content insert` commands via URI matching.
- **`ReverseConnectionService`** (`server/`) — Foreground service maintaining outbound WebSocket to cloud host with reconnection and auth.

### Key Services

- **`DroidrunAccessibilityService`** (`service/`) — Host service implementing `AccessibilityServiceBridge`. Creates `RivaController` on startup, forwards accessibility events, manages server lifecycle. Delegates all automation logic to the SDK.
- **`DroidrunKeyboardHostAdapter`** (`input/`) — Implements `KeyboardBridge`, wrapping `DroidrunKeyboardIME`.
- **`ScreenCaptureService`** (`streaming/`) — Foreground service for MediaProjection-based screen capture, used by WebRTC.
- **`DroidrunNotificationListener`** (`events/`) — `NotificationListenerService` that emits notifications through `EventHub`.

### Auto-Accept

- **`AutoAcceptGate`** (`autoaccept/`) — Arms/disarms auto-accept for install and media projection dialogs.
- **`MediaProjectionAutoAccept`** (`autoaccept/`) — Auto-accepts media projection permission dialogs.
- **`PackageInstallerAutoAccept`** (`autoaccept/`) — Auto-accepts package installer dialogs.

### Configuration & State

- **`ConfigManager`** (`config/`) — Thread-safe singleton wrapping `SharedPreferences`. Notifies `ConfigChangeListener`s on changes.
- **`EventHub`** (`events/`) — Single-subscriber event bus. `DroidrunNotificationListener` emits `PortalEvent`s; WebSocket server broadcasts them.

### UI

- **`MainActivity`** (`ui/`) — Main UI with service status, auth token display, deep link handling.
- **`SettingsActivity`** (`ui/settings/`) — Configuration UI for all settings.

### Streaming

- **`WebRtcManager`** (`streaming/`) — Singleton managing WebRTC peer connections. Uses `SdpManipulator` for H264 preference and `WebRtcStatsLogger` for stats.
- **`SdpManipulator`** (`streaming/`) — Pure utility for SDP manipulation (prefer/force H264).
- **`WebRtcStatsLogger`** (`streaming/`) — Periodic WebRTC stats collection and logging.
- **`ScrcpyControlChannel`** (`streaming/`) — Processes scrcpy-compatible binary control messages. Uses `RivaController.getInstance()` for gestures, navigation, text input.

### Input

- **`DroidrunKeyboardIME`** (`input/`) — Custom InputMethodService for programmatic text input.

### Utilities

- **`NotificationHelper`** (`util/`) — Shared notification channel creation.
- **`PermissionUtils`** (`util/`) — Shared permission checks (notification listener, install permissions).

## Key Patterns

- **Singletons with `getInstance()`**: `ConfigManager`, `WebRtcManager`, `DroidrunAccessibilityService`, `RivaController`, `ReverseConnectionService` all use volatile double-checked locking or companion object instance patterns.
- **Bridge pattern**: `DroidrunAccessibilityService` implements `AccessibilityServiceBridge` (SDK host interface). `DroidrunKeyboardHostAdapter` implements `KeyboardBridge`.
- **RivaController facade**: All automation goes through single entry point. `StateRepository` wraps it for the API layer.
- **NodePool double-buffer**: Current cycle's nodeInfos for ACTION_CLICK, previous cycle recycled on next scan.
- **Observer pattern**: `ConfigManager.ConfigChangeListener` interface for reactive config updates. `EventHub` uses a single-subscriber callback.
- **Auth token**: Auto-generated UUID stored in SharedPreferences. Required as Bearer token for HTTP/WebSocket APIs. ContentProvider (ADB) is unauthenticated.
- **JSON throughout**: All API responses use `org.json.JSONObject`/`JSONArray` (not Gson/Moshi). The `ApiResponse` sealed class wraps success/error results. SDK provides `JsonBuilders` utility.

## Testing

Tests use JUnit 4 + MockK across both modules:

**App tests** (`app/src/test/`):
- `EventHubTest` — Event filtering and emission
- `PortalEventTest` — Event serialization
- `ActionDispatcherTest` — Command routing

**SDK tests** (`app/controller/src/test/`):
- `TextInputControllerTest` — Input text calculation logic (7 tests)
- `BoundsTest` — Bounds computed properties (6 tests)
- `JsonBuildersTest` — JSON serialization of UiElement/DeviceState (4 tests)

No Espresso/instrumentation tests are actively used despite being configured.

## API Transports

| Transport | Default Port | Auth | Protocol |
|-----------|-------------|------|----------|
| HTTP REST (SocketServer) | 8080 | Bearer token | GET/POST endpoints |
| WebSocket (PortalWebSocketServer) | 8081 | Bearer token in first message | JSON-RPC |
| ContentProvider (ADB) | N/A | None | `adb shell content query/insert` |
| Reverse WebSocket | Outbound | Token + service key headers | JSON-RPC (same as local WS) |

All servers are disabled by default and must be enabled via Settings or ADB commands.
