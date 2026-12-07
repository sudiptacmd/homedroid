# Kiri Security Guide

## Security Model

Kiri integration in Homedroid follows a defense-in-depth approach with multiple security layers.

## Architecture

```
┌─────────────────────────────────────────────────────────────┐
│                    Network Boundary                          │
│  127.0.0.1:9000 (Kiri API)  ◄── Localhost Only              │
│  127.0.0.1:8800 (Dashboard) ◄── Auth Required               │
└─────────────────────────────────────────────────────────────┘
                              │
                              ▼
┌─────────────────────────────────────────────────────────────┐
│                    Application Layer                         │
│  Dashboard Auth (Cookie/Bearer) → AuthSecurity              │
│  Service Registry → Authorization checks                    │
│  Kiri Engine Adapter → Input validation                     │
└─────────────────────────────────────────────────────────────┘
                              │
                              ▼
┌─────────────────────────────────────────────────────────────┐
│                    Data Layer                                │
│  Secrets (AES-256-GCM) → Encrypted storage                  │
│  Audit Logs (JSONL) → Tamper-evident                        │
│  Policies (JSON) → Signed/validated                         │
└─────────────────────────────────────────────────────────────┘
                              │
                              ▼
┌─────────────────────────────────────────────────────────────┐
│                    Container Runtime                         │
│  Kiri Daemon → Linux namespaces/cgroups                     │
│  Containers → Isolated processes                            │
│  Root vs Non-root → Isolation level                         │
└─────────────────────────────────────────────────────────────┘
```

## Authentication

### Dashboard Authentication
- **Method**: Password-based with session cookies
- **Session**: HttpOnly, SameSite=Strict, Secure (HTTPS)
- **Rate Limiting**: 5 attempts, then 30s lockout
- **Expiration**: 30 days (configurable)

### API Authentication
```http
# Cookie (browser)
Cookie: homedroid_session=<token>

# Bearer token (scripts)
Authorization: Bearer <dashboard-password>
```

### Kiri Daemon Authentication
- Kiri API bound to `127.0.0.1:9000` only
- No external network exposure
- Dashboard acts as authenticated proxy

## Authorization

### Permission Model
8 permission types:
| Permission | Description |
|------------|-------------|
| READ | View resources |
| WRITE | Modify resources |
| EXECUTE | Execute commands |
| ADMIN | Full administrative access |
| MANAGE_SECRETS | Read/write secrets |
| MANAGE_SERVICES | Register/update services |
| VIEW_LOGS | Access logs |
| MANAGE_CONFIG | Modify configuration |

### Default Roles
| Role | Permissions |
|------|-------------|
| system | All (implicit) |
| admin | All explicit |
| user | READ, WRITE, EXECUTE, VIEW_LOGS |
| monitor | READ, VIEW_LOGS |

## Encryption

### Algorithm: AES-256-GCM
- **Key Size**: 256 bits
- **Mode**: GCM (authenticated encryption)
- **IV**: 12 bytes (random per encryption)
- **Tag**: 128 bits (authentication tag)

### Key Management
- **Master Key**: Generated on first run, stored in app files
- **Key Rotation**: Supported via `rotateMasterKey()`
- **Key Derivation**: PBKDF2-HMAC-SHA256 (100,000 iterations)

### Secrets Encryption
```kotlin
// Store
securityManager.setSecret("api-key", "secret-value")

// Retrieve
val value = securityManager.getSecret("api-key")

// All secrets encrypted at rest with AES-256-GCM
```

## Secrets Management

### Storage
- **Format**: Encrypted JSON (`secrets.enc`)
- **Encryption**: AES-256-GCM with master key
- **Access**: Only via SecurityManager API

### Operations
```kotlin
// Store
setSecret("db-password", "super-secret")

// Retrieve
getSecret("db-password") // Returns decrypted value

// Delete
deleteSecret("db-password")

// List keys (no values)
listSecretKeys()
```

### Key Rotation
```kotlin
// Rotate master key and re-encrypt all secrets
rotateMasterKey()
```

## Audit Logging

### Audit Actions (20+ types)
| Category | Actions |
|----------|---------|
| Service | SERVICE_START, STOP, RESTART, CREATE, UPDATE, DELETE |
| Secret | SECRET_SET, GET, DELETE, KEY_ROTATE |
| Auth | LOGIN_SUCCESS, FAILURE, LOGOUT, PASSWORD_CHANGE |
| Config | CONFIG_CHANGE, PERMISSION_GRANT, REVOKE |
| Security | SECURITY_ALERT, POLICY_VIOLATION |

### Audit Entry
```json
{
  "action": "SERVICE_CREATE",
  "details": "Service 'web' created",
  "serviceId": "web",
  "userId": "admin",
  "timestamp": 1699900000000,
  "ip": "127.0.0.1"
}
```

### Storage
- **Format**: JSONL (one JSON per line)
- **File**: `audit.log`
- **Rotation**: Manual (keep last 10,000 entries per service)
- **Query**: By service, user, time range, action

### Retention
- Default: 10,000 entries per service
- Global: Configurable
- Export: JSONL export available

## Container Security

### Isolation Levels

| Feature | Non-Root | Root |
|---------|----------|------|
| User namespaces | ❌ | ✅ |
| PID namespaces | ❌ | ✅ |
| Mount namespaces | ❌ | ✅ |
| Network namespaces | ❌ | ✅ |
| CGroup limits | ❌ | ✅ |
| OverlayFS | ❌ | ✅ |
| Seccomp | Limited | Full |

### Image Security
- **Trusted Registries Only**: Configure allowlist
- **Pin Tags**: Use specific tags, not `:latest`
- **Digest Verification**: SHA-256 verification on pull
- **No Build on Device**: Pull only, build externally

### Network Security
- **API Binding**: `127.0.0.1:9000` only
- **Dashboard**: `0.0.0.0:8800` with auth
- **Container Network**: Isolated bridge (future)
- **External Access**: Tailscale/Cloudflare Tunnel only

### Volume Security
- **Bind Mounts Only**: Explicit host paths
- **No Wildcard Mounts**: Explicit paths only
- **Read-Only Option**: Supported
- **Path Validation**: Prevent traversal

## Resource Security

### Limits Enforcement
- **CPU**: Millicores via cgroups (root only)
- **Memory**: Bytes via cgroups (root only)
- **Storage**: Disk quotas (future)
- **Network**: Bandwidth limits (future)

### Violation Handling
| Severity | Action |
|----------|--------|
| Warning | Notify (log, toast) |
| Critical | Throttle / Stop / Restart |

### Monitoring
- **Interval**: 30s default (configurable)
- **Metrics**: CPU, memory, storage, temp, battery
- **Violations**: Tracked with count, auto-action after threshold

## Network Security

### API Security
- **HTTPS**: Required for remote (Tailscale/Cloudflare)
- **CSP**: Strict Content Security Policy
- **CORS**: Restricted to same origin
- **Headers**: HSTS, X-Frame-Options, Referrer-Policy

### Firewall
- **Dashboard**: Built-in firewall rules
- **Kiri API**: Localhost only
- **Services**: Per-service port allocation

### Remote Access
- **Tailscale**: Encrypted mesh network
- **Cloudflare Tunnel**: Encrypted, authenticated
- **SSH**: Key-based only, port 8022
- **No plain HTTP** on untrusted networks

## Compliance

### Data Protection
- **Encryption at Rest**: AES-256-GCM for secrets
- **Encryption in Transit**: TLS for remote access
- **Data Minimization**: Only necessary data stored
- **Right to Delete**: Secret/delete endpoints

### Audit Requirements
- **Immutable Logs**: Append-only JSONL
- **Tamper Evidence**: Line-based, detectable modification
- **Retention**: Configurable (default 10k entries)
- **Export**: JSONL export for external SIEM

### Incident Response
1. **Detection**: Audit alerts, resource violations
2. **Containment**: Stop service, revoke tokens
3. **Investigation**: Audit log analysis
4. **Recovery**: Restore from backup, rotate keys
5. **Post-mortem**: Document, improve controls

## Hardening Checklist

### Deployment
- [ ] Use Tailscale/Cloudflare for remote access
- [ ] Set strong dashboard password (12+ chars)
- [ ] Enable auto-start for critical services
- [ ] Configure resource limits for all services
- [ ] Review and restrict firewall rules

### Operations
- [ ] Rotate dashboard password quarterly
- [ ] Rotate master encryption key annually
- [ ] Review audit logs weekly
- [ ] Monitor resource violations daily
- [ ] Test backup/restore monthly

### Development
- [ ] No secrets in code
- [ ] Use SecurityManager for all crypto
- [ ] Validate all user inputs
- [ ] Audit all new endpoints
- [ ] Test with security scanner

## Incident Response

### Security Incident Types
1. **Unauthorized Access** - Failed login attempts, unknown sessions
2. **Policy Violation** - Resource limits exceeded
3. **Secret Leak** - Secret exposed in logs/code
4. **Container Escape** - Process outside container
5. **Data Exfiltration** - Unexpected network traffic

### Response Procedures
1. **Detect**: Alert from audit/monitor
2. **Contain**: Stop service, revoke tokens, isolate network
3. **Investigate**: Review audit logs, check containers
4. **Remediate**: Fix vulnerability, rotate keys
5. **Recover**: Restore from backup, verify integrity
6. **Document**: Record incident, update controls

### Contacts
- **Security Team**: security@homedroid.local
- **Emergency**: Rotate all keys, revoke all sessions

## Security Testing

### Automated
- Unit tests for all security functions
- Integration tests for auth flows
- Fuzzing for input validation

### Manual
- Penetration testing (annual)
- Dependency scanning (Dependabot)
- Container image scanning
- Configuration review

### Tools
- `securityManager.validatePassword()`
- `securityManager.hashPassword()`
- `securityManager.verifyPassword()`
- `securityManager.audit()`
- Resource violation alerts

## References

- [OWASP Container Security](https://owasp.org/www-project-container-security/)
- [NIST SP 800-190](https://csrc.nist.gov/publications/detail/sp/800-190/final)
- [Docker Security Best Practices](https://docs.docker.com/engine/security/)
- [Android Security Model](https://source.android.com/security)

---

*Last updated: 2024-12-07*
*Version: 1.0.0*