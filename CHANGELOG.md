# Changelog

All notable changes to this project will be documented in this file.

## [0.242] - 2026-11-29 (Beta / Early Release channel)

> DAB v2 uses each zone's selected thermostat for its operating state and setpoint.
> Thanks to [mluckolson](https://github.com/mluckolson) for [PR #9](https://github.com/ljbotero/hubitat-flair-vents/pull/9).

### Fixed

- Zone thermostat changes prompt balancing independently. Legacy schedules
  stay separate, and outdated commands are dropped after a zone or target changes.
- A missing setpoint no longer produces an artificial temperature. DAB v2
  uses the last active direction during idle and preserves opening protection
  when it has no valid setpoint.
- Zoned balancing uses each zone's conventional vent count and ignores
  ambiguous legacy counts. Editing a zone preserves existing device transfers.
- Automated closing accounts for pending moves and waits for Flair vent
  readings before crediting new openings. Manual vent controls remain
  unrestricted and can reduce airflow below the automated floor. The
  calculation estimates open capacity from vent positions and does not measure
  physical duct airflow or pressure.

### Maintenance

- Pull request checks validate the beta candidate. The release workflow
  prepares and verifies the matching HPM bundle and GitHub prerelease.

## [0.241] - 2026-08-27 (Beta / Early Release channel)

> Hardens the PATCH response path against empty-body Flair cloud responses
> (forum #396) and documents the outdoor temp source honestly (forum #397).
> Distributed as `bundles/flair-vents.v0.241.zip` on the HPM **Beta / Early
> Release** channel; the stable channel remains **0.235**.

### Fixed

- **Empty-body PATCH responses no longer crash `handleVentPatch`.** Flair's cloud
  occasionally answers a vent/room PATCH with a 2xx response carrying no JSON body;
  Hubitat's `AsyncResponse.getJson()` then throws
  `IllegalArgumentException: No json exists for response`, aborting the handler before
  the local percent-open/level update for the commanded target ran, so device state
  silently drifted until the next poll. Both PATCH handlers (`handleVentPatch`,
  `handleRoomPatch`) now parse defensively via `safeGetJson`: an empty body skips the
  trait extraction, the commanded target still applies locally, and the next poll
  reconciles from the API.

### Documentation

- **Outdoor temp source labeled as reserved.** The input feeds the regime-banding
  plumbing (cold/mild/hot classification for per-regime efficiency learning), but the
  balancing loop does not consume the regime rates yet, so the sensor currently has no
  control effect. The README settings reference now says so instead of implying it
  shapes learning today.

### Added

- Regression suite `tests/patch-empty-body-response-tests.groovy` pinning the
  empty-body tolerance (no exception, local target still applied) and the unchanged
  with-body behavior for both PATCH handlers.

## [0.240] - 2026-08-21 (Beta / Early Release channel)

> Makes the opt-in DAB v2 diagnostic devices real (forum #392). The "Create diagnostic
> devices" toggle shipped in 0.236 with a fully implemented and unit-tested publish
> surface that was never reachable in production. Distributed as
> `bundles/flair-vents.v0.240.zip` on the HPM **Beta / Early Release** channel; the
> stable channel remains **0.235**.

### Fixed

- **"Create diagnostic devices" now actually creates devices.** Two independent gaps:
  `publishDabV2Diagnostics` was never called from any evaluate path (dead code), and
  the two driver types the app instantiates existed only as name constants — no driver
  source shipped in `src/` or the bundle, so every `addChildDevice` would have failed
  (silently, at debug level) even once wired. Both evaluate paths (the flat
  single-zone `runDabV2BalanceEvaluate` and the zoned `evaluateDabV2ZoneById`) now
  publish the diagnostics after dispatch, and the bundle ships the new
  `Flair Vents Room Diagnostics` and `Flair Vents Zone Summary` drivers. Devices are
  created on the first `balance` evaluation after enabling and refresh on every
  evaluation; in multi-zone installs the per-room devices coexist and the single
  summary device reflects the most recently evaluated zone.
- **The setup page now states the diagnostics scope.** The toggle only applies to the
  DAB v2 `balance` control strategy (legacy DAB publishes nothing); the in-app note
  and the README settings reference now say so, including the refresh cadence.

- **Multi-zone installs recur through the zoned evaluate.** The recurring cadence tick
  previously always took the flat evaluator (global thermostat1 + flat model) while the
  per-zone `runIn` jobs were one-shot lifecycle kicks, so zoned installs were re-evaluated
  (and would have published diagnostics) against thermostat 1's data. The tick now routes
  through the zoned/chunked path whenever explicit zones exist; a default-only install
  keeps the flat path and its model storage unchanged.
- **Per-zone publishes coexist.** Device pruning now reconciles against the authoritative
  whole-topology room set (`ventsByRoomId`) instead of each publish's room set, so
  evaluating zone B no longer deletes zone A's devices, and a room with a transiently
  unreadable temperature is no longer treated as a topology removal. The app-page mirror
  merges rooms across zone publishes the same way.
- **Turning the surface off cleans up.** Disabling the toggle, disabling DAB, or moving
  off the `balance` strategy now removes the diagnostic children and mirrored state on
  the next settings save instead of leaving them stale until uninstall.
- **Honest attribute semantics.** The per-room open percentage is published as
  `proposedOpenPct` (the evaluation's plan; dispatch may still suppress the physical
  move through anti-chatter/batching gates), rooms surface their `active` flag, the
  summary's `maxErrorC` excludes inactive rooms, and the strategy-comparison fields are
  wired to the learning store's metrics (absent until the store populates them).

### Added

- Regression suite `tests/dabv2-diagnostics-wiring-tests.groovy` pinning the wiring in
  both evaluate paths, the zoned-vs-flat tick routing, the disable/strategy-change
  cleanup, the existence and exact definition names of both driver sources, full
  attribute coverage (every key the app can emit is declared by its driver), and the
  bundle packaging of both drivers. The observability suite additionally pins
  multi-zone/transient-room prune behavior and the inactive-room summary filter.

## [0.239] - 2026-08-16 (Beta / Early Release channel)

> Adds real Flair Puck 2 support, closing the remaining half of forum #380/#387: after
> 0.238 repaired the transport, HomeAlone's debug log showed rooms carrying a populated
> `puck2s` relationship next to an EMPTY v1 `pucks` list. The official Flair API docs
> confirm it (Pucks endpoint note): Puck 2 is a separate JSON:API resource type served
> by its own `/api/puck2s` endpoints and never included in `/api/pucks` responses — so
> no amount of transport fixing could ever have discovered one. Distributed as
> `bundles/flair-vents.v0.239.zip` on the HPM **Beta / Early Release** channel; the
> stable channel remains **0.235**.

### Added

- **Puck 2 discovery via its own resource family.** `discover()` now also queries
  `GET /api/structures/{sid}/puck2s` and `GET /api/puck2s`, `handleDeviceList` and
  `handleAllPucks` accept `puck2s` items, and `handleRoomsWithPucks` walks BOTH room
  relationship lists (`pucks` v1 and `puck2s`) as well as `puck2s` entries in the
  included block. Both revisions onboard onto the existing `Flair pucks` driver.
- **Per-device endpoint-family routing.** `makeRealDevice` records the API resource
  type on the child (`apiType` data value, idempotent and self-healing); polling then
  routes to `/api/puck2s/{id}`, `/api/puck2s/{id}/current-reading`, and
  `/api/puck2s/{id}/room` for Puck 2 children. Children created before this change
  carry no `apiType` and keep the exact v1 `/api/pucks/...` paths — v1 behavior is
  unchanged.
- **Puck 2 attribute mapping onto the same canonical driver attributes**
  (per the official `puck2-sensor-readings` docs): `sub-ghz-rssi` / `wifi-rssi` map to
  `rssi` (v1's `current-rssi` still wins when present), and Puck 2's numeric
  `firmware-version` surfaces as `firmware-version-s`. Temperature/humidity keys are
  shared with v1 and already mapped.
- Regression suite `tests/puck2-resource-type-support-tests.groovy` pinning the dual
  fan-out, apiType recording across every discovery source (including the exact #387
  room payload shape), per-family polling routes, the docs-example reading mapping, and
  the v1 regressions.

### Fixed

- **USB-powered Puck 2s no longer report a misleading 0% battery.** The Puck 2
  resource reports `voltage: 0.0` with `power-source: "USB"`; the battery derivation is
  now skipped for USB-powered devices (battery-powered pucks of either revision keep
  the existing derivation).

## [0.238] - 2026-08-16 (Beta / Early Release channel)

> Bug-fix release for the 0.237 beta addressing the Puck 2 discovery/reading failures
> reported on the forum (posts #380/#382) and the fan-only circulation gap surfaced by
> the "force vents open while idle" conflict (post #371). Distributed as a single
> Hubitat **Bundle** (`bundles/flair-vents.v0.238.zip`) on the HPM **Beta / Early
> Release** channel. The stable channel remains **0.235**.

### Fixed

- **Throttle-deferred API retries no longer crash sensor processing with
  `MissingMethodException: sendEvent() ... (groovy.json.internal.LazyMap, LinkedHashMap)`
  (bundle line 5102, `handlePuckReadingGetWithCache`).** Hubitat serializes scheduler
  `data:` maps to JSON, so the live device wrapper the deferral path stashed for every
  non-`/room` URI came back as a `LazyMap` and the puck reading handler dispatched
  `sendEvent` against it. Every deferral/retry seam (`getDataAsync`, the 429 data-path
  retry, `patchDataAsync`) now strips the device to its network id before scheduling
  (`sanitizeRetryData`) and looks it back up when the job fires (`rehydrateRetryData`),
  per the "store IDs, never device objects" rule. A retry whose child was deleted in
  the meantime is dropped with a logged error instead of crashing downstream.
- **Deferred retries no longer overwrite each other — the likely reason a newly added
  Puck 2 was never discovered while existing devices kept working.** All deferred
  requests shared one `retryGetDataAsyncWrapper` job with the scheduler's default
  `overwrite: true`, so N deferrals in one poll burst collapsed to a single surviving
  retry and the rest were silently dropped — discovery's own four GETs could clobber
  each other at a saturated throttle. Retry scheduling now uses `overwrite: false` on
  every deferral seam so each request keeps its own bounded retry.
- **The rooms→relationships→pucks discovery path works again.** `handleRoomsWithPucks`
  referenced a `respJson` local that was scoped to the first try block, so the room
  relationships pass threw `MissingPropertyException` on every call and one of the four
  puck discovery sources has been dead code since 0.236 (the catch logged it at debug
  level only).
- **Fan-only circulation now engages when the fan is forced on while the system is
  idle (R6.2).** The evaluate entry points only read `thermostatOperatingState`, so the
  library's fan-on+idle circulation detection was unreachable and "Open vents during
  fan-only circulation" only worked for thermostats reporting a literal `fan only`
  operating state. Both evaluate paths now resolve the action through
  `thermostatEvaluateAction` (operating state + fan mode), and the app subscribes to
  `thermostatFanMode` so a fan flip is noticed promptly — gated on DAB + circulation
  being enabled and debounced via the existing `shouldApplyCirculationChange` window so
  short fan bursts never thrash vents.

### Added

- **Settings Reference in the README** covering every Dynamic Airflow Balancing
  setting (core, DAB v2 balancing behavior, fan-only circulation, optional inputs,
  zones, diagnostics) with defaults and clamp ranges.
- Regression suites `tests/scheduler-safe-retry-data-tests.groovy` (sanitize/rehydrate
  round-trip, per-seam `overwrite: false`, deleted-child drop, repaired room-relationships
  discovery) and `tests/circulation-fan-on-idle-fallback-tests.groovy` (action
  resolution, device-level fallback, end-to-end circulation engagement, fan-mode
  handler gates + debounce, subscription wiring pin).

## [0.237] - 2026-08-15 (Beta / Early Release channel)

> Bug-fix release for the 0.236 beta addressing
> [GitHub issue #7](https://github.com/ljbotero/hubitat-flair-vents/issues/7)
> ("New Beta Failing on Discovery"). Distributed as a single Hubitat **Bundle**
> (`bundles/flair-vents.v0.237.zip`) on the HPM **Beta / Early Release** channel.

### Fixed

- **Vent discovery no longer aborts with `java.lang.NullPointerException: null on line
  5150 (method handleDeviceList)`.** The 0.236 vent battery derivation called `.round()`
  on a BigDecimal, which does not dispatch on the hub's Groovy runtime (it resolved to
  the JDK's `BigDecimal.round(MathContext)` with an implicit null argument) — the first
  vent in every discovery payload threw, aborting onboarding of all remaining vents and
  pinning discovery at a single vent. Battery is now derived with hub-safe double math
  (`deriveBatteryPercent`, same (v-2.0)/1.6*100 map, clamped 0..100), and
  `handleDeviceList` isolates failures per device so one bad payload can never abort the
  rest of the response. The same hub-safe derivation now also applies to both puck
  battery paths, whose identical `.round()` failure was previously being silently
  swallowed by their try/catch on-hub.
- **The API throttle no longer wedges at 8/8 (`CRITICAL: Active request counter is
  stuck at 8/8`).** The registered polling callbacks (`handleRoomGetWithCache`,
  `handleDeviceGetWithCache`, `handlePuckGetWithCache`, `handlePuckReadingGetWithCache`)
  and the fire-and-forget PATCH callback (`noOpHandler`) never released their
  concurrency slots, so routine device polling leaked slots until the counter hit the
  8-slot cap and every new request — including discovery's — burned its 5 retries
  unsent (`getDataAsync failed after 5 retries for URI: .../api/pucks`) until the
  5-minute watchdog reset the counter, and then wedged again. Slot accounting is now
  exactly-once: every registered async callback releases its slot first-thing on every
  outcome; the legacy handlers (`handleRoomGet`, `handleDeviceGet`, `handlePuckGet`,
  `handlePuckReadingGet`), which are only ever invoked synthetically on cache hits and
  WithCache delegation, no longer touch the counter (this also removes the spurious
  cache-hit decrements that could mask real leaks); and the blocking structure fetch
  can no longer double-release a slot when the request fails after its response closure
  already ran.
- **The Setup page now actually refreshes during authentication.** The OAuth section
  promised "the page will refresh automatically" but `mainPage` had no
  `refreshInterval`, so users stared at a stale "Authenticating…" paragraph after auth
  had already succeeded. The page now auto-refreshes every 3 s while an auth outcome is
  pending (credentials present, no token, no surfaced error) and stops once
  authentication succeeds or fails.
- **HPM "View Apps and Drivers" no longer shows `vnull`.** The bundle entry in
  `packageManifest.json` now carries per-item `version`/`betaVersion` fields — HPM
  renders the per-item value (falling back to the package value only when the item
  resolves to null, which for a beta-flagged bundle produced the literal string
  "null beta").

### Added

- Regression suite `tests/issue7-discovery-slot-release-tests.groovy` pinning per-item
  discovery isolation, the hub-safe battery derivation (rounding + clamping), and the
  exactly-once throttle-slot release invariants for every registered callback and every
  synthetic invocation path.

## [0.236] - 2026-06-13 (Beta / Early Release channel)

> Distributed as a single Hubitat **Bundle** (`bundles/flair-vents.v0.236.zip`) on the
> HPM **Beta / Early Release** channel (`betaVersion` + `betaLocation` in
> `packageManifest.json`). Both the stable and beta artifacts are hosted on `main`; no
> separate release branch is used. Existing installs keep the legacy DAB strategy by
> default.

### Added
- **DAB v2 `balance` control strategy** — the validated Dynamic Airflow Balancing v2
  algorithm (synchronized-convergence allocator, learned per-room/per-vent efficiency,
  airflow-limited cross-coupling) ported to Groovy, selectable alongside the retained
  legacy `dab` strategy. New-install default is parity-gated against the Python reference.
- **Inviolable airflow safety floor** applied as the single choke point for every vent
  dispatch under both strategies (combined open % never driven below the configured
  floor; default 40%).
- **Per-room door and occupancy inputs** — each room can have its own contact (door)
  sensor, and occupancy is read from Flair's per-room attribute. Global sensors remain
  as fallbacks. An open door or unoccupied room now affects only its own room's
  allocation instead of all rooms.
- **Opt-in diagnostics** — per-room diagnostic child devices plus a zone-summary device.
- **`FlairVentsDabv2` library** — the pure DAB v2 math modules, shipped inside the bundle
  and pulled on-device via `#include` (no manual library install step).

### Changed
- DAB v2 algorithm modules refactored to a sandbox-safe, classes-free form (top-level
  methods + Map value objects) so the identical source runs under the off-device Spock
  harness and inside the Hubitat sandbox.

## [0.235] - 2026-06-13 (Stable channel)

> Now distributed as a single Hubitat **Bundle** (`bundles/flair-vents.v0.235.zip`) via
> Hubitat Package Manager, bundling the app together with both the **Flair vents** and
> **Flair pucks** drivers. Retains the established (legacy) Dynamic Airflow Balancing
> strategy.

### Changed
- Packaging moved to a single HPM Bundle (app + vents driver + pucks driver); manual
  per-file driver/app installation is no longer required.
- Hubitat Package Manager manifest updated to serve both a stable (`0.235`) and a beta
  (`0.236`) channel from `main`.

## [0.234] - 2025-07-06

### Fixed
- **Critical Temperature Conversion Bug**: Fixed integer division bug in `convertFahrenheitToCentigrade()` method that prevented fractional setpoints from working correctly
  - Root cause: `(5 / 9)` performed integer division resulting in `0` instead of `0.5555...`
  - Solution: Changed to `* 5 / 9` for proper decimal division
  - Impact: Fractional thermostat setpoints (75.5°F, 68.25°F) now convert correctly to Celsius
  - Affected users: Anyone using fractional temperature setpoints with Fahrenheit thermostats

- **Critical Logging Error Floods**: Fixed `logWarn()` method signature issue causing "MissingMethodException" errors in large installations
  - Root cause: Method expected `String` parameter but was called with `Exception` objects
  - Solution: Changed from `logWarn(String msg)` to `logWarn(def msg)` with intelligent Exception handling
  - Impact: Eliminates error log flooding and "App generates excessive hub load" warnings
  - Affected users: Large installations (21+ vents) experiencing hourly error messages

### Enhanced
- **API Request Management**: Improved API throttling and retry mechanisms
  - Increased API call delay from 2s to 3s to reduce server load
  - Reduced max concurrent requests from 10 to 8 for better stability
  - Added comprehensive retry system with 5 maximum attempts
  - Enhanced request tracking reliability with atomicState usage

### Technical Details
- **Temperature Conversion Fix**: The bug affected any fractional Fahrenheit temperature conversion, causing 75.5°F to convert to 0°C instead of 24.17°C
- **Exception Handling**: `logWarn()` now safely handles both String messages and Exception objects with `.message` extraction
- **Production Impact**: Both fixes address critical production issues reported by community users with large installations and fractional setpoints

### User Benefits
- **Fractional Setpoints Work**: 75.5°F, 68.25°F and other fractional temperatures now work correctly
- **Clean Error Logs**: No more MissingMethodException flooding in large installations  
- **Stable Operation**: Improved API reliability and request handling
- **Hub Load Reduction**: Eliminated excessive hub load warnings from error loops

## [0.233] - 2025-06-30

### Fixed
- **Critical Null Safety**: Added comprehensive null safety with safe navigation operators (`?.`) throughout the codebase to prevent null pointer exceptions
- **Thermostat Access**: Fixed null pointer exceptions when accessing thermostat properties in getRoomTemp and getThermostatSetpoint methods
- **HTTP Response Handling**: Protected all JSON parsing operations with safe navigation operators
- **Device Attribute Access**: Added null checks for all device attribute access operations
- **Deep Object Navigation**: Protected nested JSON object traversal with safe navigation operators

### Enhanced
- **Production Reliability**: Applied enterprise-grade defensive programming patterns throughout
- **Error Handling**: Graceful handling of missing data and malformed responses
- **System Stability**: Comprehensive protection against runtime exceptions from null references

## [0.232] - 2025-06-29

### Fixed
- **Authentication JSON Parsing Error**: Fixed critical authentication issue causing hourly error logs with "No such property: access_token for class: java.lang.String"
  - Root cause: `handleAuthResponse` method was using `resp.getData()` which returns raw String data
  - Solution: Changed to `resp.getJson()` which returns properly parsed JSON object with accessible properties
  - Impact: Eliminated recurring authentication processing errors and restored proper OAuth token handling
  - Affected method: `handleAuthResponse()` line 1094 in main app

### Changed
- **Version Synchronization**: Updated version numbers across all components to maintain consistency
  - App: `hubitat-flair-vents-app.groovy` → 0.232
  - Vents Driver: `hubitat-flair-vents-driver.groovy` → 0.232  
  - Pucks Driver: `hubitat-flair-vents-pucks-driver.groovy` → 0.232

### Technical Details
- Fixed JSON response parsing in OAuth authentication flow
- Ensures proper access to `access_token` property from Flair API response
- Maintains backward compatibility with existing authentication system
- No user-facing changes required - fix is transparent to end users

### User Benefits
- **Eliminated Authentication Errors**: No more hourly "access_token" property errors in logs
- **Restored Token Processing**: OAuth token refresh now works properly again
- **Cleaner Error Logs**: Reduced authentication-related log noise for better debugging
- **Stable API Access**: Consistent authentication state for reliable Flair API communication

## [0.231] - 2025-06-29

### Fixed
- **Authentication Callback Signature Error**: Fixed critical issue causing hourly error logs with "No signature of method: java.lang.String.call()" 
  - Root cause: `handleAuthResponse` callback was being called with incorrect signature parameters
  - Solution: Updated callback signature to properly handle `hubitat.scheduling.AsyncResponse` and `data` parameters
  - Impact: Eliminated recurring authentication errors and stabilized OAuth token refresh process
  - Affected methods: `handleAuthResponse()`, `authenticate()`, `asynchttpPost()` calls

### Changed
- **Version Synchronization**: Updated version numbers across all components to maintain consistency
  - App: `hubitat-flair-vents-app.groovy` → 0.231
  - Vents Driver: `hubitat-flair-vents-driver.groovy` → 0.231  
  - Pucks Driver: `hubitat-flair-vents-pucks-driver.groovy` → 0.231

### Technical Details
- Fixed async HTTP callback signature to match Hubitat's expected pattern: `(AsyncResponse resp, Map data)`
- Ensures proper error handling and response processing in authentication flow
- Maintains backward compatibility with existing OAuth authentication system
- No user-facing changes required - fix is transparent to end users

### User Benefits
- **Eliminated Error Spam**: No more hourly authentication error messages in logs
- **Improved Reliability**: More stable OAuth token refresh mechanism
- **Cleaner Logs**: Reduced log noise for better debugging experience

## [0.23] - 2025-06-26

### Major Backup & Restore System with Comprehensive Edge Case Handling

#### Added
- **Complete Efficiency Data Backup/Restore System**: Full-featured backup and restore functionality for learned room efficiency data
  - Automatic JSON export generation with metadata (version, timestamp, structure ID)
  - User-friendly import/export interface with step-by-step guidance
  - Download links for backup files with automatic date naming
  - Real-time status feedback for all operations
  - Comprehensive validation of import data format and ranges

- **Robust Edge Case Handling**: Enterprise-level error handling for all backup/restore scenarios
  - **Missing Rooms**: Gracefully handles rooms that no longer exist in the system
  - **Dual Matching Strategy**: Matches rooms by ID first, falls back to name matching if IDs changed
  - **Partial Import Success**: Continues processing even when some rooms can't be found
  - **Data Validation**: Validates JSON structure, required fields, and value ranges before import
  - **Malformed Data Protection**: Handles invalid JSON, missing sections, out-of-range values
  - **Zero Efficiency Support**: Properly handles and preserves zero efficiency values as valid data
  - **Empty Data Sets**: Handles empty room arrays and missing efficiency data gracefully
  - **System State Compatibility**: Works even when no devices exist in current system

- **Enhanced Data Integrity**: Advanced decimal precision handling for backup/restore operations
  - New `cleanDecimalForJson()` function eliminates BigDecimal precision artifacts
  - Aggressive rounding to 10 decimal places prevents JSON serialization issues
  - Automatic cleanup of existing precision problems in stored data
  - Clean Double type conversion ensures proper JSON export/import

- **User Experience Improvements**: Intuitive interface with comprehensive help and guidance
  - Auto-generated backup data on page load for immediate download
  - Clear status indicators showing current system learning progress
  - Step-by-step instructions for backup and restore procedures
  - Comprehensive troubleshooting guide and tips section
  - Automatic input field clearing after successful imports
  - Detailed success/error messages with specific counts and actions taken

#### Technical Details
- **New Methods**: 
  - `exportEfficiencyData()` - Collects and formats efficiency data for export
  - `generateEfficiencyJSON()` - Creates structured JSON with metadata
  - `importEfficiencyData()` - Processes and validates imported data
  - `validateImportData()` - Comprehensive validation of import format and ranges
  - `applyImportedEfficiencies()` - Safely applies imported data to devices
  - `matchDeviceByRoomId()` and `matchDeviceByRoomName()` - Dual matching strategy
  - `cleanDecimalForJson()` - Enhanced decimal precision handling for JSON export
  - `cleanupExistingDecimalPrecision()` - Cleanup of legacy precision issues

- **Comprehensive Test Coverage**: 22 passing tests covering all edge cases
  - Successful imports with all rooms found
  - Partial imports with missing rooms
  - Room ID/name change scenarios
  - Invalid JSON structure handling
  - Out-of-range value validation
  - Empty data set processing
  - Export-import roundtrip integrity
  - System state compatibility testing

- **Data Format**: Structured JSON export with metadata including version, timestamp, and structure ID
- **Version Tracking**: Export format version 0.23 for compatibility tracking
- **Safety Features**: All operations validate data integrity before making changes

#### User Benefits
- **Zero Data Loss**: Never lose learned room efficiency data during app updates or system resets
- **Reliable Migrations**: Seamlessly transfer data between systems or after hardware replacement
- **Robust Recovery**: System continues working even with partial data corruption or missing rooms
- **Future-Proof**: Version-tracked export format ensures compatibility with future updates
- **User-Friendly**: Simple backup and restore process with clear guidance and feedback

## [0.21] - 2025-06-24

### Major Performance and Stability Improvements

#### Fixed
- **Critical Pending Request Issue**: Fixed stuck pending request flags that caused "Cleared X stuck pending request flags" messages every 5 minutes
  - Added proper error handling in `handleRoomGetWithCache` and `handleDeviceGetWithCache`
  - Ensured pending flags are always cleared in finally blocks, even when requests fail
  - Eliminated race conditions that prevented proper cleanup

#### Added
- **Temperature Sensor Noise Filtering**: Implemented intelligent temperature change detection to reduce sensor noise impact
  - Added constants: `TEMP_SENSOR_ACCURACY = 0.5°C`, `MIN_DETECTABLE_TEMP_CHANGE = 0.1°C`, `MIN_RUNTIME_FOR_RATE_CALC = 5 minutes`
  - Temperature changes below 0.1°C are now filtered as sensor noise
  - Minimum efficiency assigned for vents ≥30% open with no meaningful temperature change
  - Requires minimum 5 minutes HVAC runtime before calculating efficiency rates

- **Thermostat Hysteresis Control**: Added hysteresis to prevent frequent vent cycling
  - Added `THERMOSTAT_HYSTERESIS = 0.6°C (~1°F)` constant
  - Modified `thermostat1ChangeTemp` to only trigger vent adjustments for temperature changes ≥0.6°C
  - Prevents unnecessary vent adjustments when thermostat oscillates between adjacent temperatures (e.g., 79-80°F)

- **Intelligent Polling System**: Implemented dynamic device polling based on HVAC state
  - **Active HVAC** (cooling/heating): 3 minutes polling for optimal responsiveness
  - **Idle HVAC** (idle/fan only/off): 10 minutes polling for 70% API load reduction
  - Parent-child communication system for polling control
  - Automatic switching based on thermostat operating state changes
  - Added `updateDevicePollingInterval()` method in parent app
  - Added `updateParentPollingInterval()` method in both device drivers

- **Instance-Based Caching Infrastructure**: Replaced problematic static field caching with instance-based approach
  - Prevents cross-instance cache contamination in multi-instance environments
  - Reduced cache duration from 60s to 30s for better responsiveness
  - Implemented LRU (Least Recently Used) cache with max size limits (50 entries per instance)
  - Added comprehensive cache initialization and cleanup methods
  - Enhanced cache expiration and eviction logic

#### Changed
- **Enhanced Error Recovery**: Improved error handling and recovery mechanisms throughout the system
  - Better handling of failed API requests with proper cleanup
  - Enhanced logging for debugging while reducing verbose output
  - Improved pending request management to prevent stuck states

- **Optimized Performance**: Multiple performance improvements for better system efficiency
  - Intelligent API call reduction during HVAC idle periods
  - Better cache management with automatic cleanup
  - Reduced unnecessary temperature change calculations
  - Optimized polling schedules based on actual system activity

#### Technical Details
- **New Constants**: `THERMOSTAT_HYSTERESIS`, `TEMP_SENSOR_ACCURACY`, `MIN_DETECTABLE_TEMP_CHANGE`, `MIN_RUNTIME_FOR_RATE_CALC`, `POLLING_INTERVAL_ACTIVE`, `POLLING_INTERVAL_IDLE`
- **New Methods**: `updateDevicePollingInterval()`, `initializeInstanceCaches()`, `clearInstanceCache()`, `getCurrentTime()`, `getInstanceId()`
- **Enhanced Methods**: `calculateRoomChangeRate()` with noise filtering, `thermostat1ChangeTemp()` with hysteresis, `thermostat1ChangeStateHandler()` with dynamic polling
- **Driver Updates**: Both vent and puck drivers now support parent-controlled polling via `updateParentPollingInterval()`
- **Cache Infrastructure**: Complete instance-based caching system with LRU eviction, automatic cleanup, and thread-safe operations

#### Performance Benefits
- **70% reduction** in API calls during HVAC idle periods
- **Eliminated** stuck pending request flag issues
- **Improved accuracy** through temperature sensor noise filtering
- **Reduced cycling** through thermostat hysteresis control
- **Better responsiveness** with optimized cache durations
- **Enhanced stability** through comprehensive error handling

## [0.2] - 2025-06-22

### Fixed
- **Multiple Vents per Room**: Fixed issue where only one vent per room was getting its cooling/heating efficiency rate updated. Now all vents in the same room receive identical efficiency rates, ensuring consistent behavior across rooms with multiple vents.
- **ConcurrentModificationException**: Fixed runtime error in `cleanupPendingRequests()` method that occurred when modifying collections during iteration. Now collects keys first before modifying the maps.
- **Room HVAC Ineffective Flag**: Removed the problematic `room-hvac-ineffective` flag that was causing issues with room efficiency calculations.

### Added
- **Automatic Authentication**: OAuth authentication now runs automatically in multiple scenarios:
  - When credentials are first entered
  - On app initialization if token is missing
  - Automatically re-authenticates when API returns 401/403 errors
  - Maintains hourly token refresh schedule
- **Version Number**: Added version number (0.2) to the main app file header for better version tracking
- **Enhanced Temperature Fallback**: Improved temperature reading logic with better fallback handling and warning messages when temperature sensors are not reporting

### Changed
- **Security Enhancement**: Client Secret OAuth field now displays as a password field (dots/asterisks) instead of plain text
- **Authentication UI**: Removed manual "Authenticate" button in favor of automatic authentication with status indicators:
  - Shows "✓ Authenticated successfully" when authenticated
  - Shows "Authenticating..." during authentication
  - Shows retry button only on authentication failures
- **Improved Logging**: Reduced verbose logging by commenting out repetitive cache status and pending request messages while maintaining important debug information

### Technical Details
- Modified `finalizeRoomStates()` to use a Map to track and apply consistent rates across all vents in the same room
- Added `autoAuthenticate()` and `autoReauthenticate()` methods for automatic token management
- Enhanced `initialize()` method to check and perform auto-authentication on startup
- Updated `isValidResponse()` to detect authentication failures and trigger re-authentication
- Changed collection iteration pattern in `cleanupPendingRequests()` to avoid concurrent modification

## [0.19] - 2025-06-18

### Added
- **API Request Throttling**: Implemented concurrent request limiting (max 3 requests) to prevent overwhelming the Flair API
  - Added request counting and queueing system with automatic retry mechanism
  - Requests exceeding the limit are delayed by 300ms and retried
- **Response Caching**: Added intelligent caching to reduce redundant API calls
  - Room data cached for 60 seconds
  - Device readings (vents and pucks) cached for 30 seconds
  - Duplicate request prevention while API calls are in progress
- **Periodic Cache Cleanup**: Scheduled tasks to clear expired cache entries
  - Room cache cleared every 10 minutes
  - Device cache cleared every 5 minutes
  - Pending request flags cleaned up every 5 minutes

### Changed
- Modified `getDeviceData()` to use new caching functions: `getRoomDataWithCache()`, `getDeviceDataWithCache()`, and `getDeviceReadingWithCache()`
- Updated `getDataAsync()` and `patchDataAsync()` to respect concurrent request limits
- Enhanced retry logic to handle cached data and prevent duplicate room requests

### Fixed
- Eliminated redundant API calls for room data and device readings through intelligent caching
- Improved API stability by preventing request flooding during device refreshes
- Better handling of device objects in retry scenarios to avoid serialization issues

### Technical Details
- Added constants: `API_CALL_DELAY_MS`, `MAX_CONCURRENT_REQUESTS`, `ROOM_CACHE_DURATION_MS`, `DEVICE_CACHE_DURATION_MS`
- New methods: `canMakeRequest()`, `incrementActiveRequests()`, `decrementActiveRequests()`, `clearRoomCache()`, `clearDeviceCache()`, `cleanupPendingRequests()`
- Cache storage: `roomDataCache`, `deviceReadingCache` with corresponding timestamp maps
- Comprehensive test coverage in new test files: `request-throttling-comprehensive-tests.groovy` and `manual-cache-test.groovy`

## [0.18] - 2025-06-15

### Added
- **Full Flair Pucks Support**: Complete implementation of Flair Pucks as temperature/humidity sensors
  - Created new device driver `hubitat-flair-vents-pucks-driver.groovy` with capabilities:
    - Temperature measurement (with °C to °F conversion)
    - Humidity measurement
    - Motion detection
    - Battery monitoring (calculated from voltage)
    - Comprehensive room attributes (temperature, humidity, occupancy, setpoints, etc.)
    - RSSI signal strength and firmware version tracking
  - OAuth scope expanded to include `pucks.view+pucks.edit` permissions
  - Multiple discovery methods: structure endpoint, all pucks endpoint, rooms with pucks
  - Pucks can be selected as temperature sources for individual vents in the DAB algorithm
  - Room control commands (setRoomActive) available for pucks
  - Pucks are excluded from efficiency calculations and the device efficiency table

### Changed
- Modified `handleDeviceList()` to discover and count both vents and pucks
- Updated `makeRealDevice()` to create appropriate device type based on discovery
- Updated `getDeviceData()` to handle pucks with dedicated handlers:
  - `handlePuckGet()` for puck attributes
  - `handlePuckReadingGet()` for sensor readings
- Modified `listDiscoveredDevices()` to exclude pucks from the efficiency table
- Enhanced discovery with `handleAllPucks()` and `handleRoomsWithPucks()` methods
- Improved error handling for puck API calls and battery calculations

### Fixed
- Fixed Groovy syntax errors for Hubitat compatibility (removed unsupported `?.[]` syntax)
- Added proper null checks and error handling for battery voltage calculations
- Resolved 403 errors by implementing proper OAuth scope and puck-specific handlers
- Fixed device creation issues with better validation and error handling

### Documentation
- Added comprehensive `architecture.md` file documenting:
  - Project overview and file structure
  - High-level system architecture
  - Low-level design details
  - Dynamic Airflow Balancing algorithm explanation
  - API integration details
  - Testing framework and coverage information

## [0.17] - 2025-06-15

Based on community feedback from the Hubitat forum, this release addresses critical bugs and implements requested features.

### Fixed
- **DAB Disable Mode**: Fixed issue where vents remained stuck at their last position when Dynamic Airflow Balancing (DAB) was disabled. Vents now properly respond to manual control and rules regardless of DAB state.
- **Logging Configuration**: Fixed bug where setting debug level to NONE still flooded logs with debug entries. The logging system now properly respects the debug level setting.
- **Device Driver Command**: Changed `setRoomActive` command parameter from boolean to string to comply with Hubitat's supported parameter types. Added validation to only accept "true" or "false" values.
- **Remote Sensor 404 Errors** (Issue #4): Fixed constant HTTP 404 errors when trying to fetch data from non-existent Flair Pucks. Added validation to check if remote sensors exist before making API calls and implemented graceful error handling.

### Added
- **Room Control Capability**: Added `setRoomActive` command to the device driver, allowing users to control Flair "rooms" active/away settings. This enables leveraging Flair's built-in logic while maintaining Hubitat automation control.
- **Improved OAuth Error Handling**: Added better error messages and guidance when OAuth authentication fails, including specific instructions for OAuth 1.0 vs 2.0 credentials.
- **Enhanced Device Discovery**: Improved device discovery with better error messages when no vents are found, typically indicating incorrect OAuth credentials.

### Changed
- **Structure Mode Management**: When DAB is disabled, the integration now keeps the structure in manual mode to allow Hubitat control without interfering with Flair's own logic.
- **Error Messages**: Enhanced authentication error messages to provide clearer guidance on credential requirements.

### Technical Details
- Fixed the logic for `log()` and `logDetails()` methods to properly check debug levels (using `>=` instead of `<=`)
- Modified `patchRoom()` to accept string values for the active parameter
- Enhanced `handleDeviceList()` to provide better feedback when device discovery fails

## [0.16] - 2024-07-14

### Added
- Initial release with Dynamic Airflow Balancing (DAB) algorithm
- OAuth 2.0 authentication support
- Device discovery and management
- Thermostat integration and HVAC cycle monitoring
- Temperature change rate learning
- Minimum airflow protection
- Pre-adjustment logic for HVAC efficiency

### Features
- Automatic vent position optimization based on real-time temperature data
- Support for both smart and conventional vents
- Room efficiency pattern learning over multiple HVAC cycles
- Configurable vent adjustment granularity
- Optional closing of vents in inactive rooms
