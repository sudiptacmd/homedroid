# Kiri API Reference

## Base URL
```
http://<phone-ip>:8800/api/kiri/
```

All endpoints require Dashboard authentication (cookie or Bearer token).

---

## Kiri Runtime

### Get Status
```http
GET /api/kiri/status
```

**Response:**
```json
{
  "available": true,
  "running": true,
  "version": "0.1.0",
  "uptimeMillis": 3600000,
  "memoryUsageMb": 15.5,
  "containerCount": 3,
  "runningCount": 2,
  "error": null
}
```

### Get Capabilities
```http
GET /api/kiri/capabilities
```

**Response:**
```json
{
  "clone3": true,
  "userNamespaces": true,
  "pidNamespaces": true,
  "mountNamespaces": true,
  "networkNamespaces": true,
  "cgroupV2": true,
  "overlayFs": true,
  "seccomp": true,
  "kernelVersion": "5.10.0",
  "restrictions": []
}
```

### Start Daemon
```http
POST /api/kiri/start
```

**Response:** `200 OK` or `500` with error

### Stop Daemon
```http
POST /api/kiri/stop
```

**Response:** `200 OK` or `500` with error

### Restart Daemon
```http
POST /api/kiri/restart
```

**Response:** `200 OK` or `500` with error

---

## Containers

### List Containers
```http
GET /api/kiri/containers
```

**Response:**
```json
{
  "containers": [
    {
      "id": "abc123",
      "name": "web-server",
      "image": "nginx:latest",
      "status": "RUNNING",
      "ports": [
        {"privatePort": 80, "publicPort": 8080, "protocol": "tcp"}
      ],
      "created": 1699900000000,
      "labels": {"com.example.version": "1.0"},
      "state": {"Status": "running", "State": "running"}
    }
  ]
}
```

### Create Container
```http
POST /api/kiri/container/create
Content-Type: application/json

{
  "name": "my-container",
  "image": "nginx:latest",
  "command": ["nginx"],
  "args": ["-g", "daemon off;"],
  "env": {"NGINX_PORT": "80"},
  "ports": {"80": 8080},
  "volumes": {"/host/data": "/var/www"},
  "labels": {"app": "web"},
  "cpuLimit": 50000,
  "memoryLimit": 536870912,
  "restartPolicy": "no"
}
```

**Response:**
```json
{
  "id": "abc123def",
  "name": "my-container",
  "image": "nginx:latest",
  "status": "CREATED",
  "ports": [],
  "created": 1699900000000,
  "labels": {"app": "web"},
  "state": {"Status": "Created"}
}
```

### Start Container
```http
POST /api/kiri/container/start
Content-Type: application/json

{"id": "abc123"}
```

**Response:** `200 OK` or `500` with error

### Stop Container
```http
POST /api/kiri/container/stop
Content-Type: application/json

{"id": "abc123"}
```

**Response:** `200 OK` or `500` with error

### Remove Container
```http
POST /api/kiri/container/remove
Content-Type: application/json

{"id": "abc123", "force": true}
```

**Response:** `200 OK` or `500` with error

### Execute Command
```http
POST /api/kiri/container/exec
Content-Type: application/json

{"id": "abc123", "cmd": ["ls", "-la", "/app"]}
```

**Response:**
```json
{
  "exitCode": 0,
  "output": "total 12\ndrwxr-xr-x 3 root root 4096 Jan 1 00:00 .\n...",
  "error": null
}
```

### Get Container Logs
```http
GET /api/kiri/container/{id}/logs?tail=50
```

**Response:**
```json
{
  "logs": [
    "2024-01-15T10:00:00Z nginx started",
    "2024-01-15T10:00:01Z listening on port 80"
  ]
}
```

### Inspect Container
```http
GET /api/kiri/container/{id}/inspect
```

**Response:** Full container JSON (same as list item but with full details)

---

## Images

### List Images
```http
GET /api/kiri/images
```

**Response:**
```json
{
  "images": [
    {
      "name": "nginx:latest",
      "id": "sha256:abc123",
      "repo": "nginx",
      "tag": "latest",
      "architecture": "arm64",
      "size": 50000000,
      "created": 1699900000000,
      "status": "PULLED"
    }
  ]
}
```

### Pull Image
```http
POST /api/kiri/image/pull
Content-Type: application/json

{"ref": "nginx:latest"}
```

**Response:** `200 OK` (pull is asynchronous, check status via list)

### Remove Image
```http
POST /api/kiri/image/remove
Content-Type: application/json

{"name": "nginx:latest"}
```

**Response:** `200 OK` or `500` with error

---

## Compose

### Import Compose
```http
POST /api/kiri/compose/import
Content-Type: application/json

{"yaml": "version: '3'\nservices:\n  web:\n    image: nginx:latest\n    ports:\n      - \"80:8080\""}
```

**Response:** `200 OK` or `501 Not Implemented` (not yet fully implemented)

---

## Kiri Installer

### Get Status
```http
GET /api/kiri/install/status
```

**Response:**
```json
{
  "state": "RUNNING",
  "version": "0.1.0",
  "binaryPath": "/data/data/dev.homedroid/files/kiri",
  "binaryExists": true,
  "configDirExists": true,
  "socketExists": true
}
```

### Check Compatibility
```http
POST /api/kiri/install/check
```

**Response:**
```json
{
  "supported": true,
  "cpuArchitecture": "aarch64",
  "kernelVersion": "5.10.0",
  "hasClone3": true,
  "hasUserNamespaces": true,
  "hasCgroupV2": true,
  "hasOverlayFS": true,
  "freeSpaceMB": 2048,
  "totalRamMB": 4096,
  "isRooted": false,
  "selinuxStatus": "Enforcing",
  "warnings": ["SELinux Enforcing may restrict container operations"],
  "errors": []
}
```

### Run Installation
```http
POST /api/kiri/install/run
```

**Response:** `200 OK` (async, check status via GET /status)

### Uninstall
```http
POST /api/kiri/install/uninstall
```

**Response:** `200 OK` or `500` with error

---

## Service Registry

### Get All Services
```http
GET /api/services/registry
```

### By Runtime
```http
GET /api/services/registry/by-runtime
```

### By Owner
```http
GET /api/services/registry/by-owner
```

### Get States
```http
GET /api/services/registry/states
```

### Get Service
```http
GET /api/services/registry/service/{id}
```

### Get Service State
```http
GET /api/services/registry/service/{id}/state
```

### Register Service
```http
POST /api/services/registry/register
Content-Type: application/json

{
  "id": "my-service",
  "name": "My Service",
  "description": "Custom service",
  "runtime": "KIRI_CONTAINER",
  "runtimeOwner": "user",
  "ports": [{"internalPort": 80, "externalPort": 8080}],
  "volumes": [],
  "dependencies": [],
  "resourceLimits": {"cpuMillis": 50000, "memoryBytes": 536870912}
}
```

### Update Service
```http
POST /api/services/registry/service/{id}/update
Content-Type: application/json

{...service definition...}
```

### Unregister Service
```http
POST /api/services/registry/service/{id}/unregister
```

### Update Service State
```http
POST /api/services/registry/service/{id}/state
Content-Type: application/json

{
  "serviceId": "my-service",
  "health": "HEALTHY",
  "pid": 1234,
  "startedAt": 1699900000000,
  "restartCount": 0,
  "resourceUsage": {"cpuPercent": 10.5, "memoryBytes": 104857600}
}
```

### Port Management
```http
GET /api/services/registry/port/allocate
POST /api/services/registry/port/release {"port": 18080}
GET /api/services/registry/port/conflicts/{serviceId}
```

### Check Dependencies
```http
GET /api/services/registry/dependencies/check/{serviceId}
```

---

## Error Responses

All endpoints may return error responses:

```json
{
  "error": "Error message"
}
```

**HTTP Status Codes:**
- `200` - Success
- `400` - Bad Request (invalid input)
- `401` - Unauthorized (authentication required)
- `403` - Forbidden (insufficient permissions)
- `404` - Not Found
- `409` - Conflict (resource exists, port in use)
- `500` - Internal Server Error
- `501` - Not Implemented
- `503` - Service Unavailable

---

## Authentication

All endpoints require authentication:

**Cookie (Browser):**
```
Cookie: homedroid_session=<token>
```

**Bearer Token (API):**
```
Authorization: Bearer <dashboard-password>
```

---

## Rate Limiting

- Default: 60 requests/minute per IP
- Excessive requests return `429 Too Many Requests`
- `Retry-After` header indicates wait time

---

## WebSocket (Future)

Real-time updates via WebSocket (planned):
```
ws://<phone-ip>:8800/api/kiri/ws
```

Events: container status changes, image pull progress, resource violations.