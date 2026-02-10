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

# Run unit tests
./gradlew test

# Run a single test class
./gradlew test --tests "com.droidrun.portal.events.EventHubTest"

# Install debug APK to connected device
./gradlew installDebug
```

- JDK 17 required (CI uses `temurin` distribution)
- Version is managed in `gradle.properties` (`versionCode`/`versionName`)
- Single module project (`:app` only)

## Architecture

### Core Request Flow

All four API surfaces converge on the same execution path:

```
DroidrunContentProvider (ADB)  ──┐
SocketServer (HTTP)            ──┤──→ ActionDispatcher ──→ ApiHandler ──→ StateRepository
PortalWebSocketServer          ──┘                              ├──→ ForceStopAutomation
ReverseConnectionService       ─┘                               ├──→ InstallManager
                                                                └──→ StreamApiHandler
```

- **`ActionDispatcher`** (`api/`) — Normalizes action names via `normalizeMethod()` and routes to `ApiHandler`. Used by all server transports.
- **`ApiHandler`** (`api/`) — Core API handler for taps, swipes, screenshots, text input, package listing, etc. Delegates to extracted modules: `ForceStopAutomation`, `InstallManager`, `StreamApiHandler`.
- **`ForceStopAutomation`** (`api/`) — UI automation for force-stopping apps via Settings accessibility tree inspection.
- **`InstallManager`** (`api/`) — APK installation via PackageInstaller API with URL download, split APK support, and permission checks.
- **`StreamApiHandler`** (`api/`) — WebRTC streaming API: start/stop stream, offer/answer/ICE signaling.
- **`StateRepository`** (`state/`) — Thin facade over `DroidrunAccessibilityService` for accessibility tree data, phone state, and overlay control.

### Server Layer

- **`SocketServer`** (`server/`) — HTTP REST server for API access.
- **`PortalWebSocketServer`** (`server/`) — Local WebSocket JSON-RPC server with event broadcasting via `EventHub`.
- **`DroidrunContentProvider`** (`server/`) — Handles ADB `content query`/`content insert` commands via URI matching.
- **`ReverseConnectionService`** (`server/`) — Foreground service maintaining outbound WebSocket to cloud host with reconnection and auth.

### Key Services

- **`DroidrunAccessibilityService`** (`service/`) — The heart of the app. Captures the UI tree, manages overlay, runs periodic refresh (250ms), starts/stops servers. Delegates screenshots to `ScreenshotHelper`.
- **`ScreenshotHelper`** (`service/`) — Screenshot capture via AccessibilityService API with overlay hide/restore logic.
- **`ScreenCaptureService`** (`streaming/`) — Foreground service for MediaProjection-based screen capture, used by WebRTC.
- **`DroidrunNotificationListener`** (`events/`) — `NotificationListenerService` that emits notifications through `EventHub`.

### Auto-Accept

- **`AutoAcceptGate`** (`autoaccept/`) — Arms/disarms auto-accept for install and media projection dialogs.
- **`MediaProjectionAutoAccept`** (`autoaccept/`) — Auto-accepts media projection permission dialogs.
- **`PackageInstallerAutoAccept`** (`autoaccept/`) — Auto-accepts package installer dialogs.

### Configuration & State

- **`ConfigManager`** (`config/`) — Thread-safe singleton wrapping `SharedPreferences`. Notifies `ConfigChangeListener`s on changes.
- **`EventHub`** (`events/`) — Single-subscriber event bus. `DroidrunNotificationListener` emits `PortalEvent`s; WebSocket server broadcasts them.

### Overlay & UI

- **`OverlayManager`** (`ui/overlay/`) — Draws accessibility overlay with colored borders for interactive elements.
- **`MainActivity`** (`ui/`) — Main UI with service status, auth token display, deep link handling.
- **`SettingsActivity`** (`ui/settings/`) — Configuration UI for all settings.

### Streaming

- **`WebRtcManager`** (`streaming/`) — Singleton managing WebRTC peer connections. Uses `SdpManipulator` for H264 preference and `WebRtcStatsLogger` for stats.
- **`SdpManipulator`** (`streaming/`) — Pure utility for SDP manipulation (prefer/force H264).
- **`WebRtcStatsLogger`** (`streaming/`) — Periodic WebRTC stats collection and logging.
- **`ScrcpyControlChannel`** (`streaming/`) — Processes scrcpy-compatible binary control messages.

### Input

- **`DroidrunKeyboardIME`** (`input/`) — Custom InputMethodService for programmatic text input.
- **`GestureController`** (`input/`) — Dispatches tap/swipe gestures via AccessibilityService.

### Utilities

- **`NotificationHelper`** (`util/`) — Shared notification channel creation.
- **`PermissionUtils`** (`util/`) — Shared permission checks (notification listener, install permissions).
- **`JsonBuilders`** (`util/`) — JSON construction utilities for API responses.

### Data Models

- **`ElementNode`** (`model/`) — Represents a UI element from the accessibility tree.
- **`PhoneState`** (`model/`) — Current device state (foreground app, focused element, keyboard visibility).
- **`AccessibilityTreeBuilder`** (`accessibility/`) — Builds JSON representations of the full accessibility tree.

## Key Patterns

- **Singletons with `getInstance()`**: `ConfigManager`, `WebRtcManager`, `DroidrunAccessibilityService`, `ReverseConnectionService` all use volatile double-checked locking or companion object instance patterns.
- **Observer pattern**: `ConfigManager.ConfigChangeListener` interface for reactive config updates. `EventHub` uses a single-subscriber callback.
- **Auth token**: Auto-generated UUID stored in SharedPreferences. Required as Bearer token for HTTP/WebSocket APIs. ContentProvider (ADB) is unauthenticated.
- **JSON throughout**: All API responses use `org.json.JSONObject`/`JSONArray` (not Gson/Moshi). The `ApiResponse` sealed class wraps success/error results.

## Testing

Unit tests live in `app/src/test/` and use JUnit 4 + MockK. Key test files:
- `EventHubTest` — Event filtering and emission
- `PortalEventTest` — Event serialization
- `ActionDispatcherTest` — Command routing
- `DroidrunAccessibilityServiceTest` — Input text calculation logic

No Espresso/instrumentation tests are actively used despite being configured.

## API Transports

| Transport | Default Port | Auth | Protocol |
|-----------|-------------|------|----------|
| HTTP REST (SocketServer) | 8080 | Bearer token | GET/POST endpoints |
| WebSocket (PortalWebSocketServer) | 8081 | Bearer token in first message | JSON-RPC |
| ContentProvider (ADB) | N/A | None | `adb shell content query/insert` |
| Reverse WebSocket | Outbound | Token + service key headers | JSON-RPC (same as local WS) |

All servers are disabled by default and must be enabled via Settings or ADB commands.
