# AGENTS.md — NetFlow

Guidelines for agentic coding agents working in this repository.

---

## Project Overview

**NetFlow** is a privacy-first Android network monitor. A local VPN (TUN interface) feeds every
app's traffic — including Android system services — into a user-space network engine that relays
it through protected sockets and inspects metadata on-device: DNS queries and answers, TLS/QUIC
server names, cleartext HTTP requests and personal data sent in them. Logs go to an encrypted
Room/SQLCipher database; a rule-based detector raises privacy alerts and a periodic job scores
each app's risk. See `docs/HOW_IT_WORKS.md` for the capture model and its limits.

- Package: `com.netflow.predict`
- Min SDK 26 · Target/Compile SDK 36 · Java 17 · Kotlin 2.0.21
- Build system: Gradle 8.13 / AGP 8.13 with Kotlin DSL (`*.gradle.kts`) and Version Catalog (`gradle/libs.versions.toml`)
- DI: Hilt with **KSP** (never KAPT)
- Single `:app` module, single-activity architecture

---

## Build / Lint / Test Commands

Run all commands from the repo root.

```bash
# Debug build
./gradlew :app:assembleDebug

# Release build (R8 minification enabled)
./gradlew :app:assembleRelease

# All unit tests
./gradlew :app:testDebugUnitTest

# Single test class
./gradlew :app:testDebugUnitTest --tests "com.netflow.predict.engine.tcp.TcpRelayTest"

# Single test method
./gradlew :app:testDebugUnitTest --tests "com.netflow.predict.data.capture.PrivacyDetectorTest"

# Instrumented tests (requires running emulator/device)
./gradlew :app:connectedDebugAndroidTest

# Android Lint (report: app/build/reports/lint-results-debug.html)
./gradlew :app:lintDebug

# Clean
./gradlew clean
```

---

## Architecture

```
app/src/main/java/com/netflow/predict/
├── NetFlowApp.kt / MainActivity.kt  Application (WorkManager) & single FragmentActivity (app lock)
├── engine/                          Capture engine — pure Kotlin, no Android types in the core
│   ├── EngineContracts.kt           Engine ↔ app contract (TunDevice, TrafficSink, TrafficPolicy, events)
│   ├── NetEngine.kt                 Entry point: TUN reader + NIO event loop + owner-lookup threads
│   ├── loop/ core/ net/             Event loop, timers, packet parse/build, buffers, flow keys
│   ├── tcp/ udp/ dns/               TCP termination, UDP relay, virtual DNS resolver + name cache
│   ├── inspect/ report/ owner/      Stream inspection, snapshot reporting, UID attribution
│   ├── dpi/                         TLS ClientHello, QUIC Initial, HTTP parser, personal-data scanner
│   └── intel/                       DomainIntel: compiled-in domain categories and owners
├── data/
│   ├── capture/                     TrafficRecorder (TrafficSink), PrivacyDetector, flags, AppCatalog
│   ├── local/                       Room on SQLCipher: entities, DAOs, Keystore-wrapped DB key
│   ├── policy/ device/              TrafficPolicy snapshot; DeviceContext, DNS upstreams, visibility
│   ├── repository/ export/          DataStore settings, queries, paging; CSV/JSON export
│   └── model/                       Data-layer models
├── service/                         NetFlowVpnService, MonitoringController, alerts, boot, QS tile
├── worker/                          PredictionWorker (RiskAnalyzer/RiskScorer), DataRetentionWorker
├── di/AppModule.kt                  Hilt module — database, DAOs, WorkManager
└── ui/
    ├── state/UiModels.kt            Immutable UI state contract rendered by screens
    ├── viewmodel/                   ViewModels.kt, Labels.kt, UiMappers.kt
    └── theme/ components/ navigation/ screens/
```

Pattern: **MVVM**. Screens render `ui/state` models and call ViewModel functions; ViewModels map
repository data into those models. Screens never import `data/**` or `engine/**` (except the
`DomainCategory` enum). Contract files (`EngineContracts.kt`, `dpi/DpiModels.kt`,
`intel/IntelModels.kt`, `ui/state/UiModels.kt`) change additively only.

The engine runs on its own threads and must never block: `TrafficSink` and `TrafficPolicy`
implementations only enqueue / read immutable snapshots. The recorder batches database writes
every ~2 s. Monitoring state lives in the injectable `MonitoringController` (no static fields).

---

## Code Style

### Kotlin / General

- **Kotlin idioms**: prefer `when`, `let`, `also`, `apply`, `copy()`, scope functions.
- Prefer `val` over `var`; only use `var` when mutation is genuinely required.
- Named arguments for calls with ≥ 3 parameters.
- `when` expressions must be exhaustive; use `else` only when truly necessary.
- No `!!` — use `?: return`, `?.let {}`, or safe unwrapping.
- `try/catch` only at service/repository boundaries; use `catch (_: Exception)` for safe enum parsing.
- Section banners in large files: `// ── Section Name ──────────────`

### Naming

| Element | Convention | Example |
|---|---|---|
| Classes / Objects | `PascalCase` | `TrafficRepository` |
| Functions / vars | `camelCase` | `formatBytes()` |
| Constants (top-level `val`) | `PascalCase` | `Primary`, `ErrorColor` |
| Enums | `PascalCase` class / `SCREAMING_SNAKE` entries | `RiskLevel.HIGH` |
| Composables | `PascalCase`, noun or noun-phrase | `RiskBadge`, `SectionCard` |
| ViewModel backing fields | `_camelCase` + public `val` | `_isLoading` / `isLoading` |
| Screen routes | `lowercase_snake` | `"app_detail/{packageName}"` |

### Imports

- **Wildcard** for tightly-coupled packages: `androidx.compose.foundation.layout.*`,
  `androidx.compose.material3.*`, `androidx.compose.runtime.*`, `kotlinx.coroutines.*`,
  `kotlinx.coroutines.flow.*`, `com.netflow.predict.data.model.*`,
  `com.netflow.predict.data.local.dao.*`, `com.netflow.predict.data.local.entity.*`,
  `com.netflow.predict.ui.theme.*`, `com.netflow.predict.ui.components.*`.
- **Explicit** for individual utilities: `androidx.compose.ui.Alignment`, `androidx.compose.ui.unit.dp`.
- **Never** use platform wildcard imports (`java.io.*`).
- Order: Android/Kotlin stdlib → AndroidX → third-party → project-local.

### Jetpack Compose

- Screens are stateless: they take a `ui/state` model plus callbacks (`onBack`, `onNavigateTo*`, actions), never a `NavController` or ViewModel; a thin route composable in `ui/navigation` wires the ViewModel.
- State hoisting: hoist to nearest composable that needs it; don't pass ViewModels down.
- `hiltViewModel()` at screen call-site only, never in child composables.
- `@OptIn` annotations at function level, not file level.
- `Modifier` chains: receiver-first, one modifier per line for long chains.
- `remember { mutableStateOf(...) }` for ephemeral UI state.

### Color & Theme

- Semantic colours come from `NetFlowTheme.colors` (safe/info/warning/danger tones, upload/download, `categoryTone(DomainCategory)`); raw values live only in `ui/theme/Color.kt`.
- `MaterialTheme.colorScheme.*` for standard Material roles.
- Never hard-code hex values inline.
- `riskTone()`, `severityTone()` and `flagTone()` in `RiskBadge.kt` for risk, severity and flag colours.
- Numbers use the tabular-figure styles in `NetFlowTheme.type`; hosts, IPs and ports use monospace.

### Data Layer

- Repositories use `@Singleton` + `@Inject constructor()` with direct constructor injection.
- Repositories return `Flow<T>` for queries; `suspend` functions for mutations.
- `AppModule` provides Database, DAOs, and WorkManager — not repositories.
- DataStore is defined as `internal val Context.dataStore` in `Repositories.kt` and shared by `BootReceiver.kt`.
- The database is SQLCipher-encrypted; its key is wrapped by an Android Keystore key (`data/local/security`). Logs are excluded from backups.
- Dashboards read the incremental `traffic_hourly` / `domain_daily` aggregates, never full scans of `connections`.

### ViewModels

- `@HiltViewModel` with `@Inject constructor`.
- Expose `StateFlow` / `SharedFlow` only (no `LiveData`).
- `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initialValue)` for derived flows; paging flows use `cachedIn(viewModelScope)`.
- Side-effects in `viewModelScope.launch {}`.
- All ViewModels live in `ui/viewmodel/ViewModels.kt`; user-facing labels in `Labels.kt`, entity → UI mapping in `UiMappers.kt`.

### Service Layer

- `NetFlowVpnService` (`@AndroidEntryPoint`) starts as a `specialUse` foreground service (not
  `dataSync`, which Android 15+ caps at 6 h/day), establishes the TUN, and runs one `NetEngine`
  per interface. Stop order: `engine.stop()` then `tun.close()`.
- NetFlow excludes itself from its VPN; the real network is tracked as the best **non-VPN**
  network (the VPN app's default-network callback can report the VPN itself).
- Monitoring status is read from `MonitoringController`; never add static mutable state.
- `BootReceiver` resumes monitoring after boot / app update when "start on boot" is enabled.
- Use `PendingIntent.FLAG_IMMUTABLE` for all `PendingIntent` instances.

### Privacy rules

- Never log payloads, hostnames, URLs or personal data at INFO level or above.
- Store personal data only as redacted samples; HTTP paths are stored with query values masked.
- NetFlow itself makes no network requests and never uploads anything.

### Testing

- Unit tests: `app/src/test/`, JUnit 4, `kotlinx-coroutines-test`, `UnconfinedTestDispatcher`.
- Instrumented tests: `app/src/androidTest/`, Compose UI testing with `createComposeRule()`.
- Backtick method names: `` `descriptive name of behavior`() ``.
- Setup/teardown: `Dispatchers.setMain(testDispatcher)` in `@Before`, `resetMain()` in `@After`.
- Test class mirrors source class name with `Test` suffix: `PrivacyDetectorTest`. Engine tests run the real engine against an in-memory `TunDevice` and loopback sockets (`engine/testing/EngineHarness.kt`).

---

## Adding Dependencies

1. Add version to `[versions]` in `gradle/libs.versions.toml`.
2. Add library alias to `[libraries]`.
3. Reference as `libs.<alias>` in `app/build.gradle.kts`.
4. Annotation processors use `ksp(libs.xxx.compiler)` — **never KAPT**.

---

## What Does Not Exist Yet

- A trained ML model (risk scoring and alerts are transparent heuristics)
- Decryption of HTTPS/QUIC content (deliberately out of scope; see `docs/HOW_IT_WORKS.md`)
- ICMP relay, PCAP export, and updatable domain lists (the catalogue is compiled in)
- Room migrations (the schema uses `fallbackToDestructiveMigration()`)
