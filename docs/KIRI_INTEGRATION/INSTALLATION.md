# Kiri Installation Guide

## Overview

This guide walks you through installing and configuring the Kiri container runtime on your Homedroid device. Kiri is a Docker-compatible container runtime that enables running OCI containers on Android.

## Prerequisites

### Hardware Requirements
- **ARM64 (AArch64) device** - Kiri only supports 64-bit ARM architecture
- **Android 9+** - Minimum Android API level 28
- **50 MB free storage** - For Kiri binary and configuration
- **512 MB RAM minimum** - 1 GB+ recommended for running containers

### Kernel Requirements
Your device kernel must support:
- **clone3 syscall** - Required for container process creation
- **User namespaces** - For UID/GID isolation
- **PID namespaces** - For process isolation
- **Mount namespaces** - For filesystem isolation
- **Network namespaces** - For network isolation
- **CGroup v2** - For resource limiting (CPU, memory)
- **OverlayFS** - For layered container filesystem (optional but recommended)

### Optional but Recommended
- **Root access** - Enables full Kiri functionality (namespace creation, cgroup management)
- **AVF support** - For VM-based execution alternative

## Installation Steps

### 1. Open Kiri Installer
1. Open the Homedroid Dashboard
2. Navigate to **Kiri Installer** in the sidebar (under Apps & Services)
3. The installer will show the current status

### 2. Check Compatibility
1. Click **"Check Compatibility"**
2. The installer will run comprehensive checks:
   - CPU Architecture (must be ARM64)
   - Kernel version
   - clone3 syscall availability
   - User/PID/Mount/Network namespaces
   - CGroup v2 support
   - OverlayFS support
   - Free storage space
   - Total RAM
   - Root access status
   - SELinux status

2. **Results interpretation:**
   - ✅ **Compatible** - All required features available
   - ⚠️ **Compatible with warnings** - Works but with limitations
   - ❌ **Not Compatible** - Missing required features

### 3. Install Kiri
1. If compatible, click **"Install Kiri"**
2. The installer will:
   - Download Kiri binary from GitHub releases
   - Verify binary checksum
   - Create configuration directory
   - Generate daemon configuration
   - Start Kiri daemon
   - Validate API connectivity

3. Wait for completion (typically 30-60 seconds)

### 4. Verify Installation
1. Status should show **"Running"**
2. Version should be displayed
2. Click **"Refresh"** to update status

## Post-Installation

### Using Kiri
1. Navigate to **Kiri** section in sidebar
2. You can now:
   - Pull container images
   - Create and manage containers
   - Import Docker Compose files
   - View container logs and stats

### Managing Kiri
- **Start/Stop/Restart** - Control Kiri daemon
- **Refresh** - Update status and container list
- **Uninstall** - Remove Kiri completely

## Troubleshooting

### Installation Fails
| Issue | Solution |
|-------|----------|
| "Binary download failed" | Check internet connection, try again |
| "Checksum mismatch" | Delete binary and retry |
| "Daemon failed to start" | Check compatibility, ensure root if needed |
| "API validation failed" | Check firewall, ensure port 9000 not blocked |

### Daemon Won't Start
1. Check compatibility results
2. Ensure device is rooted (for full features)
3. Check SELinux status (try permissive mode)
4. Verify port 9000 is available

### Containers Won't Run
1. Verify Kiri daemon is running
2. Check image architecture matches device (ARM64)
3. Check resource limits (CPU/memory)
4. Review container logs for errors

## Uninstalling Kiri

1. Go to **Kiri Installer** section
2. Click **"Uninstall"**
3. Confirm removal
3. This will:
   - Stop Kiri daemon
   - Remove Kiri binary
   - Remove configuration directory
   - Remove socket file

## Advanced Configuration

### Custom Configuration
Edit `~/kiri-config/config.json`:
```json
{
  "host": "127.0.0.1",
  "port": 9000,
  "logLevel": "info",
  "dataDir": "/data/kiri"
}
```

### Resource Limits
Configure per-container limits in Service Registry or when creating containers:
- CPU millicores (1000 = 1 core)
- Memory bytes
- Storage bytes

### Root vs Non-Root Mode

| Feature | Non-Root | Root |
|---------|----------|------|
| Container creation | Limited | Full |
| User namespaces | ❌ | ✅ |
| PID namespaces | ❌ | ✅ |
| Mount namespaces | ❌ | ✅ |
| Network namespaces | ❌ | ✅ |
| CGroup limits | ❌ | ✅ |
| OverlayFS | ❌ | ✅ |

**Note:** On standard Android without root, Kiri runs in degraded mode with limited isolation. Full container isolation requires root access.

## Security Considerations

- Kiri API only accessible on localhost (127.0.0.1:9000)
- Dashboard authentication required for all API calls
- No external network exposure by default
- Use Tailscale/Cloudflare Tunnel for remote access
- Regular audit log review recommended

## Support

- Check **Kiri Installer** > **Compatibility** for device-specific issues
- Review **Kiri** > **Container Logs** for container-specific errors
- Check **Settings** > **App Updates** for Homedroid updates
- Visit GitHub Issues for known problems

## Version Information

- Kiri Version: 0.1.0+
- Homedroid Integration: 1.0.0+
- Minimum Homedroid: 1.0.0