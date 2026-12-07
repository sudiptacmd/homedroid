# Kiri Migration Guide

## Overview

This guide helps you migrate existing Homedroid services to the new Kiri container runtime and Service Registry system.

## Migration Overview

### What's Changing
| Before | After |
|--------|-------|
| Services only in `apps.json` | Services in unified Service Registry |
| PRoot-only runtime | 4 runtimes (Native, PRoot, Kiri, VM) |
| Manual port management | Automatic port allocation |
| No resource limits | Configurable resource policies |
| No unified state | Unified service state with health |
| No audit trail | Comprehensive audit logging |

### What's Preserved
- ✅ All existing PRoot+Alpine services work unchanged
- ✅ `apps.json` catalog unchanged
- ✅ Existing service data and configurations
- ✅ Dashboard UI for existing services
- ✅ Cluster functionality
- ✅ Update mechanisms (apk, oci, stamp, pypi, manual)

## Migration Scenarios

### Scenario 1: Keep Existing Services as-is (Recommended)
**No action needed.** Existing services in `apps.json` continue working exactly as before through PRoot+Alpine runtime.

### Scenario 2: Register Existing Service in Service Registry
For better monitoring and management, register existing services:

```json
POST /api/services/registry/register
{
  "id": "jellyfin",
  "name": "Jellyfin (Legacy)",
  "description": "Migrated from apps.json",
  "runtime": "PROOT_ALPINE",
  "runtimeOwner": "system",
  "ports": [{"internalPort": 8096, "externalPort": 8096}],
  "startupPolicy": "AUTO"
}
```

### Scenario 3: Migrate Service to Kiri Container
For services that benefit from container isolation:

1. **Create Docker image** for the service
2. **Register in Service Registry** with `runtime: "KIRI_CONTAINER"`
3. **Define ports, volumes, resources**
4. **Test thoroughly** before switching traffic

### Scenario 4: New Services via Kiri
For new services, use Kiri from the start:
1. Use Kiri Installer to install Kiri
2. Pull/create Docker image
3. Create container via Dashboard or API
4. Register in Service Registry if needed

## Step-by-Step Migration

### Phase 1: Preparation
1. **Backup** existing Homedroid data
2. **Check compatibility** via Kiri Installer
3. **Review** existing services in `apps.json`
4. **Plan** which services to migrate

### Phase 2: Install Kiri
1. Open **Kiri Installer** in Dashboard
2. Click **"Check Compatibility"**
3. If compatible, click **"Install Kiri"**
4. Verify status shows **"Running"**

### Phase 3: Register Services
For each service to register:

```bash
# Via API
curl -X POST http://phone:8800/api/services/registry/register \
  -H "Authorization: Bearer <password>" \
  -H "Content-Type: application/json" \
  -d '{
    "id": "my-service",
    "name": "My Service",
    "description": "Migrated service",
    "runtime": "PROOT_ALPINE",
    "runtimeOwner": "system",
    "ports": [{"internalPort": 8080, "externalPort": 8080}],
    "startupPolicy": "AUTO"
  }'
```

### Phase 4: Configure Resource Policies
```bash
# For each registered service
curl -X POST http://phone:8800/api/services/registry/service/my-service/state \
  -H "Authorization: Bearer <password>" \
  -H "Content-Type: application/json" \
  -d '{
    "serviceId": "my-service",
    "health": "HEALTHY"
  }'
```

Then configure resource limits via ResourceMonitor API or Dashboard.

### Phase 5: Set Up Monitoring
1. Configure Resource Policies per service
2. Set up alerting for violations
3. Configure audit log retention
4. Test alert notifications

### Phase 6: Migration Validation
1. Verify all services accessible
2. Check resource usage in Dashboard
3. Verify audit logs capturing events
4. Test backup/restore

### Phase 7: Cutover (Optional)
For services migrated to Kiri:
1. Stop old PRoot service
2. Start new Kiri container
3. Update DNS/port mappings
4. Monitor for issues
5. Rollback plan ready

## Data Migration

### Service Definitions
Existing `apps.json` services don't need migration. To register in Service Registry:

```json
{
  "id": "jellyfin",
  "name": "Jellyfin",
  "runtime": "PROOT_ALPINE",
  "ports": [{"internalPort": 8096, "externalPort": 8096}],
  "dataDir": "/var/lib/jellyfin",
  "configDir": "/var/cache/jellyfin"
}
```

### Volume Data
Existing data directories preserved:
- `/var/lib/jellyfin` → unchanged
- `/var/lib/qbittorrent` → unchanged
- `/var/lib/homeassistant` → unchanged

### Configuration Files
Existing configs in `/var/lib/<service>` or `/var/cache/<service>` remain valid.

### Secrets
Migrate secrets to SecurityManager:
```kotlin
// Old: plaintext in config files
// New: encrypted in SecurityManager
securityManager.setSecret("jellyfin-api-key", "actual-key-value")
```

## Rollback Plan

### If Migration Fails
1. **Stop new Kiri services**: `POST /api/kiri/container/stop`
2. **Unregister from Service Registry**: `POST /api/services/registry/service/{id}/unregister`
3. **Restart old services**: Via Dashboard Modules
4. **Verify** all services accessible

### Emergency Rollback
```bash
# Stop Kiri completely
curl -X POST http://phone:8800/api/kiri/stop

# Uninstall Kiri (if needed)
curl -X POST http://phone:8800/api/kiri/install/uninstall

# Restart Homedroid server
# Dashboard → Settings → Restart Server
```

## Validation Checklist

### Pre-Migration
- [ ] Backup completed
- [ ] Compatibility check passed
- [ ] Kiri installed and running
- [ ] Service Registry accessible
- [ ] Resource Monitor running
- [ ] Security Manager initialized

### During Migration
- [ ] Services registered in registry
- [ ] Resource policies configured
- [ ] Ports allocated without conflicts
- [ ] Dependencies resolved
- [ ] Health checks passing

### Post-Migration
- [ ] All services accessible
- [ ] Resource usage normal
- [ ] Audit logs capturing events
- [ ] Alerts configured
- [ ] Backup tested

### Rollback Verification
- [ ] Original services accessible
- [ ] No data loss
- [ ] No port conflicts
- [ ] Dashboard functional

## Version-Specific Notes

### Homedroid 1.0.0 → Kiri 1.0.0
- No breaking changes to existing services
- New features opt-in only
- Existing update mechanisms unchanged

### Future Versions
- Service Registry format: backward compatible
- API versioning via URL path (`/api/v2/...`)
- Config format: additive only

## Troubleshooting Migration

### Service Not Appearing in Registry
```bash
# Check registration
curl http://phone:8800/api/services/registry

# Check service exists
curl http://phone:8800/api/services/registry/service/my-service
```

### Port Conflicts After Migration
```bash
# Check allocations
curl http://phone:8800/api/services/registry/port/conflicts/my-service

# Release and reallocate
curl -X POST http://phone:8800/api/services/registry/port/release \
  -d '{"port": 8080}'
```

### Health Checks Failing
```bash
# Check service state
curl http://phone:8800/api/services/registry/service/my-service/state

# Update state manually
curl -X POST http://phone:8800/api/services/registry/service/my-service/state \
  -d '{"serviceId":"my-service","health":"HEALTHY","pid":1234}'
```

### Resource Violations After Migration
```bash
# Check violations
curl http://phone:8800/api/services/registry/service/my-service/state

# Adjust policy
curl -X POST http://phone:8800/api/services/registry/service/my-service/update \
  -d '{"resourceLimits":{"memoryBytes":1073741824}}'
```

## Rollback Checklist

If full rollback needed:
- [ ] Stop all Kiri containers
- [ ] Uninstall Kiri (optional)
- [ ] Verify original services running
- [ ] Check port availability
- [ ] Verify dashboard access
- [ ] Confirm data integrity
- [ ] Notify users if applicable

## Support

- **Documentation**: This guide + INSTALLATION.md + USER_GUIDE.md
- **API Reference**: API_REFERENCE.md
- **Troubleshooting**: TROUBLESHOOTING.md
- **Issues**: GitHub Issues