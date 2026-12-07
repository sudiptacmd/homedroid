# 07_TESTING_PLAN.md

## Kiri Integration — Testing Plan

### Overview

This document defines the testing strategy for Kiri integration into Homedroid. Tests are categorized by type and clearly separate simulated/unit tests from hardware-dependent tests.

### Test Categorization

| Category | Description | Hardware Required | Example |
|----------|-------------|-------------------|---------|
| **Unit tests** | Mock/kernel-independent behavior | No | `KiriRuntimeManager.isAvailable()` returns false without binary |
| **Integration tests (simulated)** | Test API logic without actual daemon | No (mock daemon) | `KiriEngineAdapter.pullImage()` validates input |
| **Runtime tests** | Actual Kiri daemon interaction | Yes (Android device with Kiri) | Pull real container, create container |
| **Stability tests** | Long-duration, edge cases | Yes (physical phone) | 24-hour runtime, screen off |
| **Hardware tests** | Device-specific features | Yes (specific device) | clone3 availability, cgroup limits |

---

### 1. Runtime Tests

**Purpose**: Verify Kiri runtime detection, initialization, and lifecycle management.

| Test ID | Test Name | Description | Expected Outcome |
|---------|-----------|-------------|------------------|
| RT-001 | Runtime detection | `KiriRuntimeManager.isAvailable()` returns `false` when kiri binary not present | `assertFalse` |
| RT-002 | Runtime initialization | `KiriRuntimeManager.initialize()` attempts download/configuration | Graceful failure, no crash |
| RT-003 | Start runtime | `KiriRuntimeManager.start()` starts daemon process | Foreground service started, daemon responsive |
| RT-004 | Stop runtime | `KiriRuntimeManager.stop()` stops daemon gracefully | Daemon process terminated |
| RT-005 | Status reporting | `KiriRuntimeManager.getStatus()` returns correct fields | All fields populated, `available` matches actual state |
| RT-006 | Crash recovery | Simulate daemon crash, verify restart with backoff | Automatic restart attempt, respect max retries |
| RT-007 | Version querying | Daemon `GET /version` returns version string | Version string non-null when running |
| RT-008 | Memory reporting | Daemon reports memory usage | `memoryUsageMb` >= 0 when running |

**Test execution**:
- **Unit tests**: `./gradlew testDebugUnitTest` — no device required
- **Instrumentation tests**: Require Android device; run via test suite

---

### 2. Container Tests

**Purpose**: Verify container lifecycle operations through Kiri engine API.

| Test ID | Test Name | Description | Expected Outcome |
|---------|-----------|-------------|------------------|
| CT-001 | Pull image | `KiriEngineAdapter.pullImage("test:latest")` with mock daemon | Progress callbacks invoked, image stored |
| CT-002 | List containers | `KiriEngineAdapter.listContainers()` with no containers | Empty list returned |
| CT-003 | Create container | Container creation via `POST /containers/create` | Container ID returned, status CREATED |
| CT-004 | Start container | `KiriEngineAdapter.startContainer("id")` | Container status changes to RUNNING |
| CT-005 | Stop container | `KiriEngineAdapter.stopContainer("id")` | Container status changes to STOPPED |
| CT-006 | Remove container | `KiriEngineAdapter.removeContainer("id")` | Container status becomes REMOVING then gone |
| CT-007 | Inspect container | `KiriEngineAdapter.inspectContainer("id")` | Container details returned (name, image, ports) |
| CT-008 | Container logs | `KiriEngineAdapter.getLogs("id", 20)` | Last 20 log lines returned as list |
| CT-009 | Execute command | `KiriEngineAdapter.execContainer("id", ["echo", "hello"])` | Command output returned (stdout/stderr) |
| CT-010 | Image listing | `KiriEngineAdapter.listImages()` | List of local images with name, tag, size |

**Test execution**:
- **Unit tests with mocks**: `./gradlew testDebugUnitTest` — mock Kiri daemon
- **Integration tests**: Require actual Kiri daemon running; rare in CI

---

### 3. Storage Tests

**Purpose**: Verify volume and storage operations (if Kiri supports them).

| Test ID | Test Name | Description | Expected Outcome |
|---------|-----------|-------------|------------------|
| ST-001 | Volume creation | Kiri volume creation operation | Volume ID returned, status EXISTING |
| ST-002 | Volume removal | Kiri volume removal operation | Volume removed, no lingering data |
| ST-003 | Bind mount validation | Validate host path before mount | Invalid paths rejected, valid paths accepted |
| ST-004 | Container storage inspection | Inspect container's mounted storage | Storage paths reported correctly |

**Test execution**:
- Mostly unit tests with mock objects
- Integration tests require Kiri daemon with volume support (limited)

---

### 4. Networking Tests

**Purpose**: Verify basic container networking (if Kiri supports it).

| Test ID | Test Name | Description | Expected Outcome |
|---------|-----------|-------------|------------------|
| NT-001 | Container network listing | List networks associated with containers | Empty list when no custom networks |
| NT-002 | Port mapping validation | Validate container port mappings | Ports reported from container inspect |
| NT-003 | DNS resolution test | Test DNS resolution from container | DNS works or graceful error |
| NT-004 | Internet access test | Container can reach external host | Success or blocked-by-design error |

**Test execution**:
- Unit tests: mock network responses
- Integration tests: require network-accessible device

---

### 5. Integration Tests

**Purpose**: Verify Kiri does not break existing Homedroid functionality.

| Test ID | Test Name | Description | Expected Outcome |
|---------|-----------|-------------|------------------|
| IG-001 | Home Assistant preserved | Existing Home Assistant installation unchanged | Same services, same ports, same data |
| IG-002 | ESPHome preserved | Existing ESPHome installation unchanged | Same MQTT broker functioning |
| IG-003 | Jellyfin preserved | Existing Jellyfin media server unchanged | Same hardware encoding, same library |
| IG-004 | MQTT preserved | Mosquitto broker still operational | Same topic subscriptions, same messages |
| IG-005 | Tailscale preserved | Existing Tailscale configuration intact | Same tailnet access, same device IDs |
| IG-006 | No port conflicts | Kiri containers don't conflict with existing services | Same ports available, no collisions |
| IG-007 | Dashboard functionality | All dashboard endpoints still work | Same API responses, same UI behavior |
| IG-008 | Cluster operations | Paired phone operations unchanged | Same move/copy operations work |

**Test execution**:
- **Unit tests**: Mock-dependent, no device required
- **Integration tests**: Require physical Android phone with existing Homedroid installation
- Run: `./gradlew testDebugUnitTest` for unit tests; manual testing for integration

---

### 6. Stability Tests

**Purpose**: Verify Kiri runtime stability under real-world conditions.

| Test ID | Test Name | Duration | Conditions | Expected Outcome |
|---------|-----------|----------|------------|------------------|
| STB-001 | 24-hour runtime | 24 hours | Kiri running continuously | Daemon stays up, no memory leaks, stable status |
| STB-002 | Screen off | While phone screen off | Foreground service keeps daemon alive | Daemon not killed by Android |
| STB-003 | Background execution | Phone in background (no foreground) | Android may kill less-critical processes | Daemon survives or graceful shutdown |
| STB-004 | Low battery | Battery < 20% | Power saving modes active | Controlled shutdown or pause, no data loss |
| STB-005 | Device restart | Phone rebooted during test | Daemon process lost | Automatic restart on boot, state recovery |
| STB-006 | Runtime restart | Kiri daemon restarted manually | Daemon cycled | No state corruption, clean restart |
| STB-007 | Memory pressure | Simulated memory pressure | Low RAM conditions | OOM handling, no crash, resource limits enforced |
| STB-008 | Network interruption | Wi-Fi disabled/re-enabled | Network goes up/down | Daemon reconnects, no stale connections |

**Test execution**:
- **STB-001, STB-002, STB-005**: Require physical Android phone; run manually
- **STB-003, STB-004, STB-006, STB-007, STB-008**: Partial; can use emulator for some, device for others
- All stability tests documented in final deliverables with observed results

---

### 7. Unit Test Execution

**Run all unit tests**:
```sh
./gradlew testDebugUnitTest
```

**Expected**: All new Kiri-related unit tests pass alongside existing tests.

**Test categories in build**:
- `testDebugUnitTest` — All JVM unit tests (Kotlin + Java)
- No third-party frameworks (project uses JUnit 4 only)
- Mockito/Kotlin mocks where needed

**New test files added**:
- `app/src/test/java/dev/homedroid/KiriRuntimeManagerTest.kt`
- `app/src/test/java/dev/homedroid/KiriEngineAdapterTest.kt`
- `app/src/test/java/dev/homedroid/KiriCapabilityDetectorTest.kt`

**Verification**:
```sh
./gradlew testDebugUnitTest --tests "dev.homedroid.*"
```

---

### 8. Simulated vs Hardware Tests

| Test Type | Description | Can Run in CI | Requires Device |
|-----------|-------------|---------------|-----------------|
| **Unit tests** | Mock-based, no kernel interaction | ✅ Yes | ❌ No |
| **Simulated integration** | Test API logic with mock daemon | ✅ Yes (with mocks) | ❌ No |
| **Runtime tests** | Actual Kiri daemon interaction | ⚠️ Conditional | ✅ Yes |
| **Stability tests** | Long-duration, edge cases | ❌ No | ✅ Yes (physical phone) |
| **Hardware tests** | Device-specific features | ❌ No | ✅ Yes (specific device) |

**CI/CD guidance**:
- Include unit tests in every PR: `./gradlew testDebugUnitTest`
- Simulated integration tests can run in CI with mocks
- Stability and hardware tests documented for manual execution
- Never fake hardware test results in CI

---
*Testing plan based on Homedroid conventions. Current as of 7 December 2026.*