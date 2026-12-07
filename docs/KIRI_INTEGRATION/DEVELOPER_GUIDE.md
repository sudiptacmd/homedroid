# Kiri Developer Guide

## Overview

This guide is for developers who want to extend, customize, or contribute to the Kiri integration in Homedroid.

## Architecture Overview

```
┌─────────────────────────────────────────────────────────────┐
│                      Homedroid App                          │
├─────────────────────────────────────────────────────────────┤
│  Dashboard (HTTP Server)                                    │
│  ├── /api/kiri/*          → Kiri Engine Adapter             │
│  ├── /api/kiri/install/*  → Kiri Installer                  │
│  ├── /api/services/registry/* → Service Registry            │
│  └── /api/kiri/*          → Kiri Engine Adapter             │
├─────────────────────────────────────────────────────────────┤
│  Service Layer                                              │
│  ├── KiriRuntimeManager    → Daemon lifecycle               │
│  ├── KiriEngineAdapter     → Docker API client              │
│  ├── KiriCapabilityDetector → Device capabilities           │
│  ├── KiriInstaller         → Installation wizard            │
│  ├── ServiceRegistry       → Unified service registry       │
│  ├── ResourceMonitor       → Resource monitoring            │
│  ├── ResourcePolicy        → Resource policies              │
│  └── SecurityManager       → Auth, secrets, audit           │
├─────────────────────────────────────────────────────────────┤
│  Android Platform                                           │
│  ├── ServerService (Foreground Service)                     │
│  ├── PRoot + Alpine Linux                                   │
│  └── Android APIs (Battery, Connectivity, etc.)             │
└─────────────────────────────────────────────────────────────┘
```

## Core Components

### 1. KiriRuntimeManager
Manages Kiri daemon lifecycle.

**Key Methods:**
```kotlin
fun start(): Boolean           // Start daemon
fun stop(): Boolean            // Stop daemon
fun restart(): Boolean         // Restart with backoff
fun getStatus(): KiriStatus    // Current status
fun refreshStatusFromDaemon(): Boolean  // Poll daemon API
```

**Key Properties:**
- `daemonRunning: Boolean` - Is daemon running?
- `restartAttempts: Int` - Consecutive restart count
- `cachedStatus: KiriStatus?` - Cached status from daemon

### 2. KiriEngineAdapter
Docker Engine API client.

**Key Methods:**
```kotlin
fun listContainers(): List<KiriContainer>
fun createContainer(spec: KiriContainerSpec): Result<KiriContainer, String>
fun startContainer(id: String): Boolean
fun stopContainer(id: String): Boolean
fun removeContainer(id: String, force: Boolean): Boolean
fun execContainer(id: String, command: List<String>): Result<ExecResult, String>
fun getLogs(id: String, tail: Int): List<String>
fun inspectContainer(id: String): Result<KiriContainer, String>
fun listImages(): List<KiriImage>
fun pullImage(imageRef: String, progress: (String) -> Unit): Boolean
```

### 3. KiriCapabilityDetector
Detects device capabilities for Kiri.

```kotlin
data class Result(
    val clone3: Boolean,
    val userNamespaces: Boolean,
    val pidNamespaces: Boolean,
    val mountNamespaces: Boolean,
    val networkNamespaces: Boolean,
    val cgroupV2: Boolean,
    val overlayFs: Boolean,
    val seccomp: Boolean,
    val kernelVersion: String,
    val restrictions: List<String>
)
```

### 4. KiriInstaller
Installation wizard with 12 states.

**States:**
```
NOT_INSTALLED → CHECKING_COMPATIBILITY → DOWNLOADING_BINARY 
→ VERIFYING_BINARY → INITIALIZING_DAEMON → STARTING_DAEMON 
→ VALIDATING_API → RUNNING | DEGRADED | FAILED | STOPPED
```

## API Reference

### Kiri Endpoints
```
GET  /api/kiri/status           - Runtime status
GET  /api/kiri/capabilities     - Device capabilities
POST /api/kiri/start            - Start daemon
POST /api/kiri/stop             - Stop daemon
POST /api/kiri/restart          - Restart daemon
GET  /api/kiri/containers       - List containers
POST /api/kiri/container/create - Create container
POST /api/kiri/container/start  - Start container
POST /api/kiri/container/stop   - Stop container
POST /api/kiri/container/remove - Remove container
POST /api/kiri/container/exec   - Exec in container
GET  /api/kiri/container/{id}/logs   - Container logs
GET  /api/kiri/container/{id}/inspect - Container inspect
GET  /api/kiri/images           - List images
POST /api/kiri/image/pull       - Pull image
POST /api/kiri/image/remove     - Remove image
POST /api/kiri/compose/import   - Import compose
```

### Kiri Installer Endpoints
```
GET  /api/kiri/install/status   - Installer status
POST /api/kiri/install/check    - Compatibility check
POST /api/kiri/install/run      - Run installation
POST /api/kiri/install/uninstall - Uninstall
```

### Service Registry Endpoints
```
GET  /api/services/registry              - All services
GET  /api/services/registry/by-runtime   - By runtime
GET  /api/services/registry/by-owner     - By owner
GET  /api/services/registry/states       - All states
GET  /api/services/registry/service/{id} - Service + state
GET  /api/services/registry/service/{id}/state - Service state
POST /api/services/registry/register     - Register service
POST /api/services/registry/service/{id}/unregister - Unregister
POST /api/services/registry/service/{id}/update - Update service
POST /api/services/registry/service/{id}/state - Update state
GET  /api/services/registry/port/allocate - Allocate port
POST /api/services/registry/port/release - Release port
GET  /api/services/registry/port/conflicts/{id} - Check conflicts
GET  /api/services/registry/dependencies/check/{id} - Check deps
```

## Data Models

### KiriContainerSpec
```kotlin
data class KiriContainerSpec(
    val name: String,
    val image: String,
    val command: List<String> = emptyList(),
    val args: List<String> = emptyList(),
    val env: Map<String, String> = emptyMap(),
    val ports: Map<Int, Int> = emptyMap(),      // internal -> external
    val volumes: Map<String, String> = emptyMap(), // host -> container
    val labels: Map<String, String> = emptyMap(),
    val cpuLimit: Long = DEFAULT_CPU_LIMIT_MILLICORES,
    val memoryLimit: Long = DEFAULT_MEMORY_LIMIT_MB * 1024 * 1024,
    val restartPolicy: String = "no"
)
```

### KiriContainer
```kotlin
data class KiriContainer(
    val id: String,
    val name: String,
    val image: String,
    val status: Status,
    val ports: List<KiriPort>,
    val created: Long,
    val labels: Map<String, String>,
    val state: Map<String, String>
) {
    enum class Status { CREATED, RUNNING, PAUSED, STOPPED, REMOVING, ERROR }
}
```

### KiriImage
```kotlin
data class KiriImage(
    val name: String,
    val id: String,
    val repo: String,
    val tag: String,
    val architecture: String,
    val size: Long?,
    val created: Long?,
    val status: Status
) {
    enum class Status { PULLED, EXISTS, FAILED, UNKNOWN }
}
```

## Extending Kiri Integration

### Adding New Runtime Support

1. Add runtime to `ServiceRuntime` enum
2. Update `ServiceRuntime.displayName()`, `requiresRoot()`, `isAvailableOnStandardAndroid()`
3. Update `KiriCapabilityDetector` for new runtime checks
4. Update `ServiceRegistry.registerCoreServices()` if needed
5. Add UI support in `dashboard.html`

### Adding New API Endpoints

1. Add route in `Dashboard.kt` route() function
2. Implement handler function
3. Add UI in `dashboard.html` if needed
4. Register page with `registerPage()` if new view

### Adding New Resource Policy

1. Extend `ResourcePolicy` with new fields
2. Update `ServiceResourceSnapshot.checkWarnings()` and `checkLimits()`
3. Add default policy in `ResourcePolicy` companion object
4. Update `ResourceMonitor` to handle new violation types

### Adding New Security Feature

1. Add `AuditAction` or `Permission` enum value
2. Implement in `SecurityManager`
3. Add audit call in relevant code paths
4. Add UI in Dashboard if needed

## Testing

### Running Tests
```bash
# Unit tests
./gradlew testDebugUnitTest

# Node tests
node --test tests/*.test.cjs

# Desktop tests
cd desktop && cargo test
```

### Writing Tests

#### Kotlin Unit Tests (JUnit 4)
```kotlin
class MyComponentTest {
    @Test
    fun `feature works correctly`() {
        // Arrange
        val component = MyComponent(mockContext)
        
        // Act
        val result = component.doSomething()
        
        // Assert
        assertTrue(result.isSuccess)
    }
}
```

#### Dashboard JS Tests
```javascript
// In tests/*.test.cjs
test('feature works', async () => {
  const result = await api('endpoint');
  assert.strictEqual(result.status, 'ok');
});
```

## Building

### Debug Build
```bash
source tools/dev.sh
./gradlew assembleDebug
```

### Release Build
```bash
source tools/dev.sh
./gradlew assembleRelease
```

### Native Builds
```bash
source tools/dev.sh
native/build-all.sh
```

## Debugging

### Enable Debug Logging
```kotlin
// In code
Log.d(TAG, "Debug message: $variable")
```

### ADB Logcat
```bash
adb logcat -s KiriRuntime KiriEngine KiriInstaller
```

### Dashboard Console
Open browser devtools on dashboard page for JS errors.

### Kiri Daemon Logs
```bash
adb shell
cat /data/data/dev.homedroid/files/kiri-config/kiri.log
```

## Contributing

### Code Style
- Follow existing Kotlin style in codebase
- Use meaningful variable names
- Add KDoc for public APIs
- Keep functions small and focused

### Pull Request Process
1. Fork repository
2. Create feature branch
3. Make changes with tests
4. Run all tests
5. Submit PR with description

### Commit Messages
```
feat: add new feature
fix: fix bug description
test: add tests for feature
docs: update documentation
refactor: improve code structure
```

## Performance Considerations

### Memory Management
- Use `lazy` for expensive initializations
- Clean up listeners/callbacks in `stop()`
- Limit snapshot/violation history sizes

### Battery Optimization
- Use appropriate polling intervals
- Batch API calls where possible
- Stop monitoring when not needed

### Network Efficiency
- Batch API calls in UI
- Use appropriate polling intervals
- Cache frequently accessed data

## Troubleshooting Development Issues

### Common Issues

| Issue | Solution |
|-------|----------|
| Build fails | Check Android SDK/NDK versions, run `./gradlew clean` |
| Tests fail | Check mock setup, verify test isolation |
| Dashboard not loading | Check `adb logcat`, verify HTTP server started |
| Kiri not starting | Check compatibility, verify binary exists |
| Tests timeout | Increase timeout, check for deadlocks |

### Debug Commands
```bash
# View logs
adb logcat -s KiriRuntime KiriEngine KiriInstaller

# Check binary
adb shell ls -la /data/data/dev.homedroid/files/kiri

# Check config
adb shell cat /data/data/dev.homedroid/files/kiri-config/config.json

# Check socket
adb shell ls -la /data/data/dev.homedroid/files/kiri-config/kiri.sock

# Test API
curl http://localhost:8800/api/kiri/status
```

## Future Enhancements

### Planned Features
- [ ] Image building support (buildx)
- [ ] GPU/NPU support
- [ ] Advanced networking (macvlan, VLAN)
- [ ] Volume plugins
- [ ] Swarm mode
- [ ] Plugin system
- [ ] Webhook notifications
- [ ] Metrics export (Prometheus)

### Architecture Improvements
- [ ] gRPC API for better performance
- [ ] SQLite for service registry persistence
- [ ] WebSocket for real-time updates
- [ ] Multi-device cluster management

## Resources

- [Kiri GitHub](https://github.com/kiri-ngrok-alternative/kiri)
- [Docker Engine API](https://docs.docker.com/engine/api/)
- [OCI Specs](https://github.com/opencontainers/runtime-spec)
- [Homedroid GitHub](https://github.com/sudiptacmd/homedroid)