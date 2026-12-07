# Kiri Integration Release Notes

## Version 1.0.0 - Initial Release

### Overview
This is the initial release of Kiri Container Runtime integration for Homedroid. Kiri is a lightweight, Docker-compatible container runtime written in Rust, enabling OCI container management on Android devices.

### What's New

#### Core Infrastructure
- **KiriRuntimeManager** - Daemon lifecycle management with auto-restart and exponential backoff
- **KiriEngineAdapter** - Full Docker Engine API v1.25+ compatible client
- **KiriCapabilityDetector** - Comprehensive device capability detection
- **KiriInstaller** - Guided installation wizard with 12-state progress tracking

#### Dashboard Integration
- **17 Kiri API endpoints** for container/image/compose management
- **17 Service Registry endpoints** for unified service management
- **4 Kiri Installer endpoints** for guided installation
- Complete Dashboard UI with real-time status, container management, image management

#### Service Registry
- Unified service model supporting 4 runtimes:
  - NATIVE_ANDROID (SSH, Caddy, Tailscale, etc.)
  - PROOT_ALPINE (Jellyfin, Home Assistant, etc.)
  - KIRI_CONTAINER (Docker-compatible containers)
  - LINUX_VM (future AVF support)
- Port allocation with conflict detection
- Dependency resolution across runtimes
- Persistent JSON storage with callbacks

#### Resource Management
- **ResourceMonitor** - Real-time CPU, memory, storage, temperature, battery monitoring
- **ResourcePolicy** - Configurable limits, thresholds, and enforcement actions
- 3 default policies: system, user, container
- Violation tracking with escalation (notify → throttle → stop → restart)

#### Security
- **SecurityManager** with AES-256-GCM encryption
- PBKDF2-HMAC-SHA256 password hashing (100k iterations)
- Encrypted secrets storage with key rotation
- Comprehensive audit logging (20+ action types)
- Role-based permissions (8 permission types)

#### Testing
- 50+ unit tests across all components
- 15 integration tests for cross-component workflows
- 16 stability tests for long-running scenarios
- 30+ Kiri-specific tests

#### CI/CD
- Self-hosted runner workflow for Android builds
- Per-ABI builds (arm64-v8a, armeabi-v7a, x86_64)
- Universal APK build
- Automated test execution

### Supported Platforms
- Android 9+ (API 28+)
- ARM64 (AArch64) architecture required
- Root optional (full features require root)
- Minimum 512 MB RAM, 50 MB storage

### Known Limitations
- Image building not supported on-device (pull only)
- Full container isolation requires root access
- GPU/NPU acceleration not supported
- Advanced networking (macvlan, VLAN) not supported
- Swarm mode not supported
- Non-root mode has limited namespace isolation

### Compatibility Notes
| Feature | Non-Root | Root |
|---------|----------|------|
| Container creation | Limited | Full |
| User namespaces | ❌ | ✅ |
| PID namespaces | ❌ | ✅ |
| Mount namespaces | ❌ | ✅ |
| Network namespaces | ❌ | ✅ |
| CGroup limits | ❌ | ✅ |
| OverlayFS | ❌ | ✅ |

### Migration from PRoot Services
Existing PRoot+Alpine services continue to work unchanged. New services can be registered in Service Registry with appropriate runtime type. No breaking changes to existing Homedroid services.

### Upgrade Path
This is the initial release. Future upgrades will maintain backward compatibility with:
- Service Registry data format
- API endpoint compatibility
- Configuration file formats
- Dashboard UI layouts

### Known Issues
1. Kiri binary download requires internet connectivity
2. Compatibility check may show false negatives on some kernels
3. Resource monitor process metrics require /proc access
4. Audit log rotation not yet implemented
5. Kiri binary version hardcoded to 0.1.0

### Future Roadmap
- [ ] Image building support (buildx)
- [ ] GPU/NPU acceleration
- [ ] Advanced networking (macvlan, VLAN)
- [ ] Volume plugins
- [ ] Swarm mode
- [ ] Plugin system
- [ ] Webhook notifications
- [ ] Metrics export (Prometheus)
- [ ] gRPC API
- [ ] WebSocket real-time updates

### Credits
- **Kiri Project** - https://github.com/kiri-ngrok-alternative/kiri
- **Homedroid** - https://github.com/sudiptacmd/homedroid
- **Contributors** - See GitHub contributors list

### License
GPL-3.0-only, same as Homedroid project.

---

## Installation
See [INSTALLATION.md](./INSTALLATION.md) for detailed installation instructions.

## User Guide
See [USER_GUIDE.md](./USER_GUIDE.md) for comprehensive usage guide.

## Developer Guide
See [DEVELOPER_GUIDE.md](./DEVELOPER_GUIDE.md) for extension and contribution guide.

## API Reference
See [API_REFERENCE.md](./API_REFERENCE.md) for complete API documentation.

## Security
See [SECURITY.md](./SECURITY.md) for security considerations.

## Troubleshooting
See [TROUBLESHOOTING.md](./TROUBLESHOOTING.md) for common issues.

## Performance
See [PERFORMANCE.md](./PERFORMANCE.md) for benchmarks and optimization tips.

## Migration
See [MIGRATION_GUIDE.md](./MIGRATION_GUIDE.md) for upgrading from previous versions.