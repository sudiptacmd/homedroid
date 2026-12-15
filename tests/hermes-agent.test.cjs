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

test('Hermes keeps credentials stable across restarts and launches the foreground gateway', t => {
  const home = fs.mkdtempSync(path.join(os.tmpdir(), 'homedroid-hermes-'));
  t.after(() => fs.rmSync(home, {recursive: true, force: true}));
  const gateway = path.join(home, 'gateway');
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
        .replace('/opt/hermes/.venv/bin/hermes', gateway)],
    {env: {...process.env, ...service.env, HERMES_HOME: home, XDG_RUNTIME_DIR: path.join(home, 'run')}, encoding: 'utf8'});
    assert.equal(result.status, 0, result.stderr);
  };
  launch();
  const config = path.join(home, 'config.yaml');
  assert.match(fs.readFileSync(config, 'utf8'), new RegExp(`port: ${app.port}\\b`));
  const passwordPath = path.join(home, path.basename(app.connection.passwordFile));
  const password = fs.readFileSync(passwordPath, 'utf8');
  assert.match(password, /^[a-f0-9]{64}\n$/);
  assert.equal(fs.statSync(passwordPath).mode & 0o777, 0o600);
  fs.appendFileSync(config, '# existing user configuration\n');
  launch();
  assert.equal(fs.readFileSync(passwordPath, 'utf8'), password);
  assert.match(fs.readFileSync(config, 'utf8'), /existing user configuration/);
});
