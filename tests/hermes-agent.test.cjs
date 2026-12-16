'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {spawnSync} = require('node:child_process');
const {test} = require('node:test');

const apps = require('../app/src/main/assets/apps.json');
const app = apps.find(a => a.id === 'hermes-agent');
const [service] = app.services;

test('Hermes is digest-pinned, loopback-only, private-HTTPS and discloses its capabilities', () => {
  assert.match(app.images.server, /^docker\.io\/nousresearch\/hermes-agent@sha256:[0-9a-f]{64}$/);
  assert.equal(app.update.kind, 'oci');
  assert.deepEqual(app.arches, ['arm64', 'amd64']);
  assert.equal(app.port, 9120);
  assert.equal(app.size, '≈ 4.2 GB');
  assert.equal(app.openable, false);
  assert.match(service.run[2], /webapp\.update\(enabled=True, host="127\.0\.0\.1", port=9120,/);
  assert.match(service.run[2], /"https:\/\/hermes\.invalid"/);
  assert.match(service.run[2], /url\.scheme != "https"/);
  assert.match(service.run[2], /config\.setdefault\("updates", \{\}\)\["check"\] = False/);
  assert.match(service.run[2], /auto_update_check_hours=0, auto_apply=False/);
  assert.match(service.run[2], /enabled=False, send=False/);
  assert.ok(!Object.keys(service.env).some(key => /PASSWORD|SECRET|TOKEN/i.test(key)), 'secrets stay out of Spec.env');
  assert.match(app.description, /run commands and access files/);
  assert.match(app.description, /model provider you configure/);
});

test('Hermes keeps credentials stable across restarts and launches the foreground gateway', t => {
  const home = fs.mkdtempSync(path.join(os.tmpdir(), 'homedroid-hermes-'));
  t.after(() => fs.rmSync(home, {recursive: true, force: true}));
  const gateway = path.join(home, 'gateway');
  const python = path.join(home, 'python');
  fs.writeFileSync(python, '#!/bin/sh\ncat > "$HERMES_HOME/config-script.py"\n', {mode: 0o700});
  fs.writeFileSync(gateway, `#!/bin/sh
set -e
test "$*" = "gateway run"
test "$HERMES_DASHBOARD_BASIC_AUTH_USERNAME" = hermes
test "$HERMES_DASHBOARD_BASIC_AUTH_PASSWORD" = "$(cat "$HERMES_HOME/.homedroid-password")"
test "$HERMES_DASHBOARD_BASIC_AUTH_SECRET" = "$(cat "$HERMES_HOME/.homedroid-signing-secret")"
test "$HERMES_DASHBOARD_BASIC_AUTH_SECRET" != "$HERMES_DASHBOARD_BASIC_AUTH_PASSWORD"
`, {mode: 0o700});
  const launch = () => {
    const result = spawnSync(service.run[0], [service.run[1],
      service.run[2].replace('cd /opt/hermes', 'cd "$HERMES_HOME"')
        .replace('/opt/hermes/.venv/bin/python', python)
        .replace('/opt/hermes/.venv/bin/hermes', gateway)],
    {env: {...process.env, ...service.env, HERMES_HOME: home, XDG_RUNTIME_DIR: path.join(home, 'run')}, encoding: 'utf8'});
    assert.equal(result.status, 0, result.stderr);
    assert.equal(result.stdout + result.stderr, '');
  };
  launch();
  const configScript = fs.readFileSync(path.join(home, 'config-script.py'), 'utf8');
  assert.match(configScript, /host="127\.0\.0\.1"/);
  assert.match(configScript, /webapp\.get\("public_url"\) or "https:\/\/hermes\.invalid"/);
  assert.match(configScript, /url\.scheme != "https"/);
  assert.match(configScript, /telemetry/);
  const passwordPath = path.join(home, path.basename(app.connection.passwordFile));
  const password = fs.readFileSync(passwordPath, 'utf8');
  assert.match(password, /^[a-f0-9]{64}\n$/);
  assert.equal(fs.statSync(passwordPath).mode & 0o777, 0o600);
  launch();
  assert.equal(fs.readFileSync(passwordPath, 'utf8'), password);
});
