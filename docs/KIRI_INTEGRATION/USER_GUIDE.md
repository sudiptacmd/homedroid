# Kiri User Guide

## Introduction

Welcome to the Kiri Container Runtime integration for Homedroid! This guide will help you understand and use Kiri to run Docker-compatible containers on your Android device.

## What is Kiri?

Kiri is a lightweight, Docker-compatible container runtime written in Rust. It implements the Docker Engine API, allowing you to use familiar Docker commands and tools to manage containers on your Android device.

### Key Features
- **Docker API Compatible** - Works with `docker`, `docker compose`, `docker buildx`
- **Lightweight** - ~15 MB memory when idle, ~0.15s wake time
- **No runc dependency** - Uses `clone3` directly for container creation
- **Docker Compose Support** - Run multi-container applications
- **Image Management** - Pull, build, tag, and manage images

## Getting Started

### Prerequisites
- Homedroid 1.0.0+
- ARM64 Android device
- Kiri installed via Kiri Installer

### First Steps
1. Install Kiri via **Kiri Installer** in the Dashboard
2. Open **Kiri** section in the sidebar
3. Pull your first image: `nginx:latest` or `alpine:latest`

## Dashboard Interface

### Kiri Section Overview
The Kiri section provides:
- **Runtime Status** - Running/Stopped, version, uptime, memory
- **Containers** - List, start, stop, remove, logs, exec
- **Images** - Pull, list, remove, inspect
- **Compose** - Import and manage Compose projects

### Navigation
- **Sidebar** → **Kiri** (container icon)
- **Tabs**: Status | Containers | Images | Compose

## Managing Containers

### Creating a Container
1. Click **"Create Container"**
2. Fill in:
   - **Name** - Unique container name
   - **Image** - Image reference (e.g., `nginx:latest`, `ghcr.io/user/app:v1.0`)
   - **Command** (optional) - Override image default command
   - **Ports** - Format: `80:8080` (container:host), comma-separated
   - **Start after creation** - Auto-start checkbox
3. Click **"Create"**

### Container Actions
| Action | Description |
|--------|-------------|
| **Start** | Start stopped container |
| **Stop** | Gracefully stop running container |
| **Restart** | Stop and start container |
| **Logs** | View container stdout/stderr |
| **Exec** | Run command inside container |
| **Inspect** | View full container metadata |
| **Remove** | Delete container (with confirmation) |

### Container Statuses
- **Created** - Container created but not started
- **Running** - Container running normally
- **Paused** - Container paused (if supported)
- **Stopped** - Container stopped
- **Error** - Container in error state

## Managing Images

### Pulling Images
1. Click **"Pull Image"**
2. Enter image reference:
   - `nginx:latest`
   - `alpine:3.18`
   - `ghcr.io/user/app:v1.0`
   - `docker.io/library/ubuntu:22.04`
3. Click **"Pull"** - Progress shown in real-time

### Image Management
- **List** - All local images with size, tags, architecture
- **Remove** - Delete unused images (with confirmation)
- **Inspect** - View image metadata, layers, config

### Supported Registries
- Docker Hub (`docker.io`)
- GitHub Container Registry (`ghcr.io`)
- Any OCI-compliant registry with anonymous pull

## Docker Compose

### Importing Compose Files
1. Click **"Import Compose"**
2. Paste your `docker-compose.yml` content
3. Click **"Import"** - Validates and creates project

### Compose Features Supported
- ✅ Services with image, build, ports, environment, volumes
- ✅ Depends_on for startup ordering
- ✅ Networks (basic bridge)
- ✅ Volumes (bind mounts)
- ⚠️ Deploy/replicas (limited)
- ❌ GPU, secrets, configs (not yet supported)

### Compose Actions
- **Start** - `docker compose up -d`
- **Stop** - `docker compose down`
- **Restart** - `docker compose restart`
- **Logs** - `docker compose logs -f`
- **Remove** - `docker compose down -v`

## Working with Volumes

### Creating Volumes
Volumes persist data independently of containers:
1. In Service Registry, register service with volume mounts
2. Or use Compose with volume definitions

### Volume Types
| Type | Description |
|------|-------------|
| **Bind Mount** | Host path ↔ Container path |
| **Named Volume** | Managed by Kiri (future) |
| **Tmpfs** | In-memory filesystem (future) |

### Example: Persistent Data
```yaml
# docker-compose.yml
services:
  postgres:
    image: postgres:15
    volumes:
      - postgres_data:/var/lib/postgresql/data
volumes:
  postgres_data:
```

## Networking

### Port Mapping
- Format: `container_port:host_port` (e.g., `80:8080`)
- Protocol: TCP (default), UDP
- Host binding: `0.0.0.0` (all interfaces) or specific IP

### Container-to-Container Communication
- Containers on same network can communicate by service name
- Use service name as hostname (e.g., `postgres:5432`)

### External Access
- **Local**: `http://localhost:host_port`
- **LAN**: `http://phone-ip:host_port`
- **Remote**: Use Tailscale or Cloudflare Tunnel

## Resource Management

### Setting Limits
When creating containers or registering services:
- **CPU**: Millicores (1000 = 1 core), e.g., 50000 = 50%
- **Memory**: Bytes, e.g., `536870912` = 512 MB
- **Storage**: Bytes, e.g., `2147483648` = 2 GB

### Monitoring
- **Dashboard** → **Kiri** → **Containers** shows CPU/Memory
- **Resource Monitor** tracks per-service usage
- Alerts for threshold violations

## Security Best Practices

### Image Security
- ✅ Use official/trusted images
- ✅ Pin specific tags (not `:latest`)
- ✅ Scan images for vulnerabilities
- ❌ Don't run untrusted images

### Network Security
- Kiri API only on localhost (127.0.0.1:9000)
- Dashboard auth required for all operations
- Use Tailscale/Cloudflare for remote access

### Container Isolation
- Non-root: Limited isolation (Android restrictions)
- Root: Full namespace/cgroup isolation
- Never run privileged containers unless necessary

## Troubleshooting

### Common Issues

| Problem | Solution |
|---------|----------|
| Container won't start | Check logs, verify image arch (ARM64), check resources |
| Image pull fails | Check internet, verify registry, check tag exists |
| Port conflict | Change host port, check `netstat -tlnp` |
| Out of memory | Reduce container memory limit, stop other services |
| Permission denied | Check volume permissions, SELinux |

### Viewing Logs
1. **Kiri** → **Containers** → **Logs** button
2. **Service Registry** → Service → **View** → **Logs**
3. **Terminal** → `docker logs container-name` (if docker CLI configured)

### Getting Help
- Check **Compatibility** in Kiri Installer
- View **Audit Logs** in Security section
- Check **Resource Monitor** for violations
- GitHub Issues for bugs

## Advanced Usage

### Using Docker CLI
Configure Docker CLI to use Kiri:
```bash
export DOCKER_HOST=http://phone-ip:9000
docker ps
docker run -d nginx:latest
```

### Using Docker Compose CLI
```bash
export DOCKER_HOST=http://phone-ip:9000
docker compose up -d
```

### Building Images
Currently not supported on-device. Build on desktop, push to registry, pull on phone.

### CI/CD Integration
Use Kiri API in pipelines:
```bash
curl -X POST http://phone-ip:9000/containers/create \
  -H "Content-Type: application/json" \
  -d '{"Image": "myapp:v1.0", "HostConfig": {"PortBindings": {"80/tcp": [{"HostPort": "8080"}]}}}'
```

## Limitations

### Current Limitations
- ❌ Image building on device
- ❌ GPU/NPU acceleration
- ❌ Advanced networking (macvlan, ipvlan)
- ❌ Swarm mode
- ❌ Plugin system
- ⚠️ Limited without root (see [Installation Guide](./INSTALLATION.md))

### Android-Specific
- Non-root: Limited namespace/cgroup isolation
- SELinux may restrict some operations
- Battery optimization may affect daemon
- Storage on internal storage only (no SD card for containers)

## FAQ

**Q: Can I run x86 images?**
A: No, only ARM64 images work on ARM64 devices.

**Q: Can I use Docker Hub private repos?**
A: Not yet supported. Use public images or GitHub Container Registry.

**Q: How much RAM do I need?**
A: Minimum 512 MB free, 1 GB+ recommended for containers.

**Q: Can I run databases?**
A: Yes, PostgreSQL, Redis, etc. work with proper limits.

**Q: Does it survive reboot?**
A: Yes, if startup policy is AUTO and Homedroid auto-starts.

## Support

- **GitHub Issues**: Bug reports and feature requests
- **Documentation**: This guide + INSTALLATION.md + API_REFERENCE.md
- **Community**: Homedroid Discussions

## Changelog

See [RELEASE_NOTES.md](./RELEASE_NOTES.md) for version history.