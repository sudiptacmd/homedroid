# Kiri Performance Guide

## Overview

This document covers performance characteristics, benchmarks, and optimization strategies for the Kiri integration in Homedroid.

## Performance Targets

| Metric | Target | Notes |
|--------|--------|-------|
| Daemon idle memory | < 20 MB | After 60s idle |
| Daemon wake time | < 200 ms | From idle to responding |
| Container start | < 500 ms | Simple container |
| Image pull | Network bound | Depends on registry |
| API latency | < 50 ms | Local requests |
| Dashboard refresh | < 2 s | Full page load |
| Resource monitor | < 100 ms | Per collection cycle |

## Benchmarks

### Daemon Startup
| Scenario | Time | Memory |
|----------|------|--------|
| Cold start | ~2-3s | ~15 MB |
| Warm start | ~500ms | ~15 MB |
| After 60s idle | ~150ms | ~15 MB |

### Container Operations
| Operation | Typical Time |
|-----------|-------------|
| Create (simple) | 200-500ms |
| Start (alpine) | 100-300ms |
| Stop | 50-200ms |
| Remove | 50-150ms |
| Exec (simple) | 50-200ms |
| Logs (100 lines) | 50-100ms |

### Image Operations
| Operation | Typical Time |
|-----------|--------------|
| Pull (alpine:latest) | 5-15s |
| Pull (nginx:latest) | 15-60s |
| List images | < 100ms |
| Remove image | 100-500ms |

### API Latency (Localhost)
| Endpoint | Typical Latency |
|----------|-----------------|
| /status | 5-15ms |
| /containers | 10-30ms |
| /images | 10-30ms |
| /container/{id}/logs | 20-50ms |
| /container/{id}/exec | 50-200ms |

## Resource Usage

### Daemon Idle
| Resource | Usage |
|----------|-------|
| Memory | ~15 MB |
| CPU | ~0.1% |
| Threads | ~10 |
| File descriptors | ~20 |

### Per Container (Running)
| Resource | Typical |
|----------|---------|
| Memory | Image dependent (10-500 MB) |
| CPU | Workload dependent |
| Storage | Image + writable layer |
| Network | Workload dependent |

### Dashboard
| Resource | Usage |
|----------|-------|
| Memory | ~5-10 MB |
| CPU (idle) | ~0% |
| CPU (polling) | ~1-2% |
| Network | ~10 KB/s (polling) |

## Optimization Strategies

### Daemon Optimization

#### 1. Reduce Idle Memory
```kotlin
// In KiriRuntimeManager
// Daemon automatically reduces memory after 60s idle
// Configure in Kiri config:
{
  "idleTimeoutSec": 60,
  "memoryLimitMB": 20
}
```

#### 2. Faster Wake Time
- Daemon keeps minimal threads alive
- Connection pooling for API calls
- Pre-warmed JSON parsers

#### 3. Binary Optimization
- Strip symbols from release binary
- Use LTO (Link Time Optimization)
- Strip debug info: `strip kiri`

### Container Optimization

#### 1. Image Selection
```dockerfile
# Use minimal base images
FROM alpine:3.18          # ~5 MB
# vs
FROM ubuntu:22.04         # ~70 MB

# Multi-stage builds
FROM golang:1.21 AS builder
FROM alpine:3.18
COPY --from=builder /app /app
```

#### 2. Resource Limits
```kotlin
// Set appropriate limits
val spec = KiriContainerSpec(
    cpuLimit = 25000,        // 25% of one core
    memoryLimit = 256 * 1024 * 1024,  // 256 MB
    restartPolicy = "no"
)
```

#### 3. Layer Optimization
```dockerfile
# Combine RUN commands
RUN apk add --no-cache pkg1 pkg2 pkg3 \
    && rm -rf /var/cache/apk/*

# Use .dockerignore
# .dockerignore
.git
node_modules
*.log
```

#### 4. Startup Optimization
```dockerfile
# Use appropriate entrypoint
ENTRYPOINT ["nginx", "-g", "daemon off;"]
# vs shell wrapper which adds overhead
```

### Resource Monitor Optimization

#### 1. Polling Intervals
```kotlin
// Adjust based on service criticality
val policy = ResourcePolicy(
    monitoringIntervalSec = 60,  // Less frequent for stable services
    // vs
    monitoringIntervalSec = 10,  // Critical services
)
```

#### 2. Snapshot Retention
```kotlin
// Limit history to prevent memory growth
private const val MAX_SNAPSHOTS_PER_SERVICE = 100
private const val MAX_VIOLATIONS_HISTORY = 1000
```

#### 3. Batch Operations
```kotlin
// Collect all metrics in single pass
private fun collectAndCheck() {
    // Single iteration over all services
    // Batch API calls where possible
}
```

### Dashboard Optimization

#### 1. Polling Strategy
```javascript
// Adaptive polling based on activity
const POLL = {
  overview: 5000,      // 5s - frequent
  modules: 5000,       // 5s
  kiri: 5000,          // 5s
  files: 0,            // Manual only
  ssh: 10000,          // 10s - less frequent
  settings: 0,         // Manual
};
```

#### 2. Conditional Rendering
```javascript
// Only render visible tabs
$$('[data-view]').forEach(s => 
    s.classList.toggle('hidden', s.dataset.view !== tab)
);
```

#### 3. Virtual Scrolling
```javascript
// For large lists (containers, images)
function renderList(items) {
    // Only render visible items
    // Use IntersectionObserver for lazy loading
}
```

#### 4. Caching
```javascript
// Cache API responses
const cache = new Map();
async function api(path) {
    const cached = cache.get(path);
    if (cached && Date.now() - cached.time < 5000) {
        return cached.data;
    }
    const data = await fetch(path);
    cache.set(path, {data, time: Date.now()});
    return data;
}
```

### Database/API Optimization

#### 1. Batch API Calls
```javascript
// Instead of N requests, use Promise.all
const [status, caps, containers, images] = await Promise.all([
    api('kiri/status'),
    api('kiri/capabilities'),
    api('kiri/containers'),
    api('kiri/images')
]);
```

#### 2. Incremental Updates
```javascript
// Only fetch changed data
if (modCheckedNode !== targetNode) {
    modules = await api('modules?check=1');
    modCheckedNode = targetNode;
}
```

#### 3. Efficient Data Structures
```kotlin
// Use ConcurrentHashMap for thread-safe access
private val services = ConcurrentHashMap<String, UnifiedService>()
private val states = ConcurrentHashMap<String, ServiceState>()
```

### Database/Storage Optimization

#### 1. JSON File Size
```kotlin
// Compact JSON for storage
stateFile.writeText(json.toString())  // No pretty print

// vs pretty print for debugging
stateFile.writeText(json.toString(2))
```

#### 2. Incremental Persistence
```kotlin
// Save only on change
if (list.size % 100 == 0) saveAuditLog()

// vs every operation
```

#### 3. Binary Storage
```kotlin
// For large data, consider binary formats
// ProtoBuf, MessagePack, or CBOR
// vs JSON for large datasets
```

### Network Optimization

#### 1. Connection Pooling
```kotlin
// Reuse HTTP connections
private val httpClient = HttpClient.newBuilder()
    .connectTimeout(Duration.ofSeconds(10))
    .build()
```

#### 2. Compression
```kotlin
// Enable gzip for large responses
connection.setRequestProperty("Accept-Encoding", "gzip")
```

#### 3. Keep-Alive
```kotlin
connection.setRequestProperty("Connection", "keep-alive")
```

### Android-Specific Optimizations

#### 1. Battery Optimization
```kotlin
// Respect Doze mode
if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
    val pm = getSystemService(PowerManager::class.java)
    if (pm.isDeviceIdleMode) {
        // Reduce polling frequency
    }
}
```

#### 2. Memory Management
```kotlin
// Use weak references for callbacks
private val progressListener = WeakReference<(InstallProgress) -> Unit>()

// Clear large objects when not needed
fun clearCache() {
    snapshots.clear()
    violations.clear()
}
```

#### 3. Foreground Service
```kotlin
// Use appropriate foreground service type
if (Build.VERSION.SDK_INT >= 34) {
    startForeground(NOTIFICATION_ID, notification, 
        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
}
```

### Profiling Tools

#### 1. Android Profiler
- CPU, Memory, Network, Energy
- Method tracing
- Heap dump analysis

#### 2. ADB Profiling
```bash
# CPU profiling
adb shell perf record -g -p $(pidof kiri)

# Memory profiling
adb shell dumpsys meminfo com.example.app

# Network profiling
adb shell tcpdump -i any -w capture.pcap
```

#### 3. Custom Metrics
```kotlin
// Add custom metrics
data class PerformanceMetrics(
    val operation: String,
    val durationMs: Long,
    val memoryBefore: Long,
    val memoryAfter: Long,
    val cpuTimeMs: Long
)

fun measurePerformance(block: () -> Unit): PerformanceMetrics {
    val before = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
    val start = System.nanoTime()
    block()
    val end = System.nanoTime()
    val after = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
    return PerformanceMetrics("operation", (end - start) / 1_000_000, before, after, 0)
}
```

## Performance Testing

### Load Testing
```bash
# Container creation stress test
for i in {1..100}; do
    curl -X POST http://localhost:8800/api/kiri/container/create \
        -d '{"name":"test-'$i'","image":"alpine:latest"}' &
done
wait

# API load test
for i in {1..1000}; do
    curl http://localhost:8800/api/kiri/status &
done
wait
```

### Benchmark Script
```bash
#!/bin/bash
# benchmark.sh

echo "=== Kiri Performance Benchmark ==="

echo "1. Daemon startup time"
time curl -X POST http://localhost:8800/api/kiri/start

echo "2. Container create (10x)"
for i in {1..10}; do
    time curl -X POST http://localhost:8800/api/kiri/container/create \
        -H "Content-Type: application/json" \
        -d '{"name":"bench-'$i'","image":"alpine:latest"}'
done

echo "3. API latency (100 requests)"
for i in {1..100}; do
    curl -s -o /dev/null -w "%{time_total}\n" http://localhost:8800/api/kiri/status
done | sort -n | tail -5

echo "4. Memory usage"
curl -s http://localhost:8800/api/kiri/status | jq '.memoryUsageMb'

echo "=== Done ==="
```

## Monitoring in Production

### Key Metrics to Watch
| Metric | Alert Threshold |
|--------|-----------------|
| Daemon memory | > 50 MB |
| Daemon CPU | > 5% idle |
| API latency p99 | > 500ms |
| Container start time | > 5s |
| Image pull time | > 5min |
| Resource violations | > 0/hour |
| Daemon restarts | > 1/hour |

### Alerting Rules
```yaml
# Prometheus alerts (if exporting metrics)
- alert: KiriDaemonHighMemory
  expr: kiri_daemon_memory_bytes > 50000000
  for: 5m
  labels:
    severity: warning
  annotations:
    summary: "Kiri daemon memory high"

- alert: KiriAPIHighLatency
  expr: histogram_quantile(0.99, kiri_api_latency_seconds) > 0.5
  for: 2m
  labels:
    severity: warning
```

## Capacity Planning

### Device Sizing
| Containers | Min RAM | Recommended RAM | Storage |
|------------|---------|-----------------|---------|
| 1-3 | 1 GB | 2 GB | 4 GB |
| 4-10 | 2 GB | 4 GB | 8 GB |
| 10+ | 4 GB | 8 GB | 16 GB |

### Scaling Limits
| Resource | Soft Limit | Hard Limit |
|----------|------------|------------|
| Containers | 20 | 50 |
| Images | 50 | 100 |
| Concurrent pulls | 3 | 5 |
| Concurrent creates | 5 | 10 |

## Troubleshooting Performance

### Common Bottlenecks

| Symptom | Likely Cause | Solution |
|---------|-------------|----------|
| Slow container start | Large image | Use smaller base image |
| High API latency | Daemon overloaded | Reduce concurrent operations |
| High memory | Memory leak | Restart daemon, check snapshots |
| Slow image pull | Network/registry | Use local registry mirror |
| High CPU | Container workload | Add CPU limits |
| Daemon restart loop | Crash on start | Check logs, fix root cause |

### Profiling Checklist
- [ ] Daemon memory stable over 24h
- [ ] API p99 < 200ms
- [ ] Container start < 2s (simple)
- [ ] Image pull < 2min (typical)
- [ ] No resource violations in 24h
- [ ] Dashboard load < 2s
- [ ] Battery drain < 5%/hour

## Future Improvements

### Planned Optimizations
1. **gRPC API** - Replace HTTP/JSON for lower latency
2. **WebSocket** - Real-time updates, no polling
3. **Binary Protocol** - Protocol Buffers for serialization
4. **Container Checkpointing** - Fast restart from snapshot
5. **Lazy Image Pull** - Pull layers on demand
6. **Shared Layers** - Deduplicate image layers
7. **JIT Compilation** - For interpreted workloads
7. **eBPF Monitoring** - Kernel-level metrics