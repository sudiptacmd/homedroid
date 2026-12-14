# Generic Battery guard HTTP requests

The Battery guard dashboard setup supports the existing GET/POST method and ON/OFF URLs, plus:

- An optional masked Bearer token. An empty field preserves the stored secret; use **Clear saved bearer token** to remove it explicitly. Normal settings responses return only `hasBearerToken`, never the token. The token and request bodies are stored using the existing secret store.
- Separate ON and OFF request bodies (raw UTF-8, up to 65536 characters each). Nonempty bodies require POST; no JSON parsing or provider-specific schema is imposed.
- An editable Content-Type, defaulting to `application/json`. It is explicitly attached when a nonempty POST body is sent. With all optional fields empty, legacy URL/method request behavior is retained.

Bearer authentication requires HTTPS for every nonempty configured URL, including an existing saved URL. Configure both HTTPS addresses when adding a token to an old HTTP configuration. Header control characters are rejected. Redirects are never followed. URL paths, query credentials, token values, response bodies and exception messages are not included in request outcome logs. Request bodies are editable and returned to the authenticated dashboard: do not place credentials in them; use the Bearer field instead. The existing dashboard connection/security model is unchanged; enter credentials only over a trusted connection.

The new setup controls and validation errors have matching English, Brazilian Portuguese and Arabic dashboard catalogues (the existing coverage for this page).

## Side-by-side build

```
bash tools/setup-dev.sh
source tools/dev.sh
./gradlew -PhttpGuard=true testDebugUnitTest assembleDebug lintDebug
node --test tests/*.test.cjs
```

`-PhttpGuard=true` selects `dev.homedroid.httpguard`, without changing the Kotlin namespace or activity class names. It does not replace the upstream `dev.homedroid` app. This is a debug-signed development build; the app label stays Homedroid. Running both server instances simultaneously may conflict on listening ports; stop the original server before starting this build's server. Installation and device control are not part of the build process.

For this build, the eight unmodified arm64 native executables are reused from the supplied upstream `homedroid-1.2.0-arm64-v8a.apk` in the ignored `app/src/main/jniLibs/arm64-v8a/` directory. They are not rebuilt. Other ABI splits are not deliverables and must not be distributed without their native executables.

JVM tests use local HTTP sockets and a temporary self-signed local HTTPS server, with test-only trust configured and restored in the test process. They exercise real request headers, distinct bodies, content type, redirect refusal and plaintext-Bearer refusal. Node tests exercise dashboard form serialization, masked secret input, locale parity and the simulated API's save/redact/retain/clear behavior. These do not establish phone UI behavior, secret-store persistence across a real process restart, Android TLS behavior, battery-triggered background execution or live smart-plug switching; those require separate authorized runtime verification.
