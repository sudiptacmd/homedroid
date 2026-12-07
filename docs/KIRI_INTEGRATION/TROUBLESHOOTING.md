# Kiri Troubleshooting Guide

## Quick Diagnosis

Run these checks in order:

1. **Check Kiri Status** → Dashboard → Kiri → Status
2. **Check Compatibility** → Kiri Installer → Check Compatibility
3. **Check Logs** → Kiri → Containers → Logs
4. **Check Resource Monitor** → Settings → Resource Monitor

---

## Installation Issues

### "Kiri binary not found"
**Cause**: Binary not downloaded or deleted
**Solution**:
1. Go to Kiri Installer
2. Click "Check Compatibility"
4. If compatible, click "Install Kiri"
5. Wait for download and verification

### "Download failed" / "Checksum mismatch"
**Cause**: Network issue or corrupted download
**Solution**:
1. Check internet connection
2. Delete `~/kiri` and `~/kiri-config`
5. Retry installation
6. If persistent, try different network

### "Daemon failed to start"
**Cause**: Various - check compatibility first
**Solution**:
1. Run compatibility check
4. Check errors in Kiri Installer status
5. Common causes:
   - Missing clone3 syscall → Kernel too old
   - No user namespaces → Need root
   - Port 9000 in use → Change port in config
   - SELinux blocking → Set permissive or root

### "API validation failed"
**Cause**: Daemon started but API not responding
**Solution**:
1. Wait 10 seconds, click Refresh
2. Check if port 9000 is listening: `netstat -tlnp | grep 9000`
3. Check daemon logs in Kiri Installer log
4. Try restart: Stop → Start

### "Unsupported device"
**Cause**: Device missing required kernel features
**Solution**:
1. Check compatibility details
2. Required: ARM64, clone3, user namespaces, cgroup v2
3. If rooted, try enabling features via kernel modules
4. Consider AVF (Android Virtualization Framework) alternative

---

## Container Issues

### Container won't start
**Checklist**:
1. ✅ Image pulled successfully
2. ✅ Image architecture matches (ARM64)
3. ✅ Sufficient resources (CPU/Memory)
3. ✅ Port not in use
4. ✅ Volumes accessible
4. ✅ Dependencies running (if any)

**Common fixes**:
- **Wrong arch**: Use ARM64 images only
- **OOM**: Increase memory limit or reduce container memory
- **Port conflict**: Change host port mapping
- **Volume permission**: Check host path permissions

### Container stops immediately
**Cause**: Entry command fails
**Solution**:
1. Check logs: `docker logs <container>` or Dashboard → Logs
3. Common causes:
   - Wrong command/args
   - Missing config files
   - Permission denied on volumes
   - Database initialization failed

### Container keeps restarting
**Cause**: Health check failing or crash loop
**Solution**:
1. Check restart policy (should be "no" or "on-failure")
2. Check health check command
3. Increase start period
4. Fix underlying issue from logs

### "No such container" / "Container not found"
**Cause**: Container ID wrong or already removed
**Solution**:
1. List containers: `docker ps -a`
2. Use correct ID or name
3. Check if auto-removed (--rm flag)

---

## Image Issues

### "Image pull failed"
**Cause**: Network, registry, or tag issues
**Solution**:
1. Check internet connectivity
2. Verify image reference: `registry/repo:tag`
4. Try explicit registry: `docker.io/library/nginx:latest`
5. Check if tag exists on registry
5. Try different registry mirror

### "Manifest unknown" / "Manifest not found"
**Cause**: Tag doesn't exist for architecture
**Solution**:
1. Check if ARM64 image exists: `docker manifest inspect nginx:latest`
2. Try specific tag: `nginx:1.25-alpine`
3. Use multi-arch images only

### "No space left on device"
**Cause**: Storage full
**Solution**:
1. Remove unused images: `docker image prune`
2. Remove stopped containers: `docker container prune`
3. Clean build cache: `docker builder prune`
4. Increase storage limit in resource policy

---

## Network Issues

### "Port already in use"
**Cause**: Port conflict
**Solution**:
1. Check what's using port: `netstat -tlnp | grep <port>`
2. Change host port mapping
3. Stop conflicting service
4. Use auto-assign (leave external port empty)

### "Connection refused" / "Connection timeout"
**Cause**: Service not listening or firewall
**Solution**:
1. Verify container is running
2. Check port mapping (container:host)
3. Verify firewall allows port
4. Try localhost vs phone IP

### "Cannot reach container from host"
**Cause**: Network mode or binding
**Solution**:
1. Check port binding: `0.0.0.0:host_port`
2. Verify container port exposed in Dockerfile
3. Try `127.0.0.1` instead of phone IP

### Containers can't talk to each other
**Cause**: Different networks or DNS
**Solution**:
1. Use same Docker network (Compose)
3. Use service names as hostnames
4. Check container network: `docker network inspect`

---

## Resource Issues

### "Out of memory" / OOM killed
**Cause**: Container exceeded memory limit
**Solution**:
1. Increase memory limit in resource policy
2. Optimize application memory usage
3. Add swap (if supported)
4. Reduce concurrent containers

### "CPU throttled" / High CPU
**Cause**: CPU limit exceeded
**Solution**:
1. Increase CPU limit (millicores)
2. Optimize application
4. Reduce concurrent workloads

### "Disk full" / "No space left"
**Cause**: Storage exhausted
**Solution**:
1. `docker system prune -a`
2. Remove unused images/containers
4. Increase storage limit
5. Move data to external storage

### High temperature / Thermal throttling
**Cause**: Device overheating
**Solution**:
1. Reduce workload
2. Improve ventilation
3. Reduce CPU limits
4. Enable thermal monitoring alerts

---

## Kiri Installer Issues

### "Compatibility check stuck"
**Cause**: Check taking long or frozen
**Solution**:
1. Wait 30 seconds
2. Refresh page
4. Re-run check
4. Check ADB logs: `adb logcat -s KiriInstaller`

### "Binary verification failed"
**Cause**: Checksum mismatch
**Solution**:
1. Delete binary: `rm ~/kiri`
4. Re-run installer
4. Check internet connection

### "Install button disabled"
**Cause**: Compatibility check failed or not run
**Solution**:
1. Run compatibility check first
4. Check errors in compatibility results
4. Address all errors before installing

---

## Dashboard Issues

### "Kiri section not showing"
**Cause**: Kiri not registered or page not loaded
**Solution**:
1. Refresh Dashboard
2. Check if Kiri Installer shows "Running"
4. Check navigation entry in sidebar
4. Verify `registerPage('kiri', ...)` in dashboard.html

### "Containers/Images not loading"
**Cause**: API error or auth issue
**Solution**:
1. Check browser console for errors
2. Verify authentication (re-login)
3. Check API response in Network tab
4. Verify Kiri daemon running

### "Actions not working" (Start/Stop/Remove)
**Cause**: API call failing
**Solution**:
1. Check browser console
2. Verify authentication
3. Check API response
4. Try API directly: `curl -X POST ...`

---

## Performance Issues

### Slow Dashboard
**Cause**: Too many services/containers
**Solution**:
1. Reduce polling interval
2. Limit displayed items
3. Clear browser cache
4. Check device resources

### High Battery Drain
**Cause**: Frequent polling or daemon activity
**Solution**:
1. Increase polling intervals
2. Stop unused services
3. Reduce monitoring frequency
4. Disable auto-start for unused services

### Daemon Using Too Much CPU/Memory
**Cause**: Bug or resource leak
**Solution**:
1. Restart Kiri daemon
2. Check for runaway containers
3. Update to latest version
4. Report bug with logs

---

## Logs and Debugging

### Enable Debug Logging
1. Settings → Developer Options → Enable Debug
2. Or set `DEBUG=1` in environment

### Key Log Locations
| Component | Location |
|-----------|----------|
| Kiri Installer | Dashboard → Kiri Installer → Log |
| Kiri Daemon | `~/kiri-config/kiri.log` |
| Dashboard | Browser Console (F12) |
| Resource Monitor | Settings → Resource Monitor |
| Security Audit | Settings → Security → Audit Log |
| Service Registry | Dashboard → Service Registry |

### ADB Logs
```bash
# Kiri components
adb logcat -s KiriInstaller KiriRuntime KiriEngine

# Homedroid
adb logcat -s Homedroid

# All
adb logcat *:V | grep -i kiri
```

### Dashboard Network Tab
1. Open DevTools (F12)
2. Network tab
3. Filter by "kiri" or "services/registry"
4. Check request/response

---

## Getting Help

### Before Reporting
1. Check this guide
2. Search GitHub Issues
3. Run compatibility check
4. Collect logs

### Report Template
```markdown
**Device**: [Model, Android version, Root?]
**Homedroid Version**: [e.g., 1.0.0]
**Kiri Version**: [from status]
**Issue**: [Description]
**Steps to Reproduce**: [1, 2, 3]
**Expected**: [What should happen]
**Actual**: [What happens]
**Logs**: [Paste relevant logs]
**Compatibility**: [Paste compatibility result]
```

### Links
- GitHub Issues: https://github.com/ilyeseia/homedroid-plus/issues
- Kiri Repo: https://github.com/kiri-ngrok-alternative/kiri
- Homedroid: https://github.com/sudiptacmd/homedroid