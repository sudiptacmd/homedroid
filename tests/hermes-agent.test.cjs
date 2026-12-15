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

test('Hermes Agent is pinned by digest, engages its login gate under PRoot, and discloses its capabilities', () => {
  assert.match(app.images.server, /^docker\.io\/nousresearch\/hermes-agent@sha256:[0-9a-f]{64}$/);
  assert.equal(app.update.kind, 'oci');
  assert.notEqual(app.openable, false);
  assert.deepEqual(app.arches, ['arm64', 'amd64']);
  assert.equal(app.port, 9120);
  assert.equal(app.size, '≈ 1.2 GB');
  assert.deepEqual(app.connection, {username: 'hermes', passwordFile: '@data/state/.homedroid-password'});
  assert.equal(service.env.HERMES_ALLOW_ROOT_GATEWAY, '1', 'official image refuses root gateway under proot without this');
  assert.equal(service.env.HERMES_DOCKER_EXEC_AS_ROOT, '1');
  assert.ok(!Object.keys(service.env).some(k => /PASSWORD|SECRET|KEY|TOKEN/i.test(k)), 'secrets stay out of Spec.env');
  // Hermes disables its login gate and rejects Tailscale/domain Host headers on 127.0.0.1.
  assert.match(service.run[2], /host: 0\.0\.0\.0/);
  assert.match(app.description, /run commands/);
  assert.match(app.description, /AI provider you configure/);
  assert.match(app.description, /Tailscale Tailnet, never Funnel/);
});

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
    return result;
  };
  const first = launch();
  const config = path.join(home, 'config.yaml');
  const configText = fs.readFileSync(config, 'utf8');
  assert.match(configText, /host: 0\.0\.0\.0\b/);
  assert.match(configText, new RegExp(`port: ${app.port}\\b`));
  const passwordPath = path.join(home, path.basename(app.connection.passwordFile));
  const password = fs.readFileSync(passwordPath, 'utf8');
  const secret = fs.readFileSync(path.join(home, '.homedroid-signing-secret'), 'utf8');
  assert.match(password, /^[a-f0-9]{64}\n$/);
  assert.equal(fs.statSync(passwordPath).mode & 0o777, 0o600);
  assert.ok(!first.stdout.includes(password.trim()) && !first.stderr.includes(password.trim()), 'password is never printed');
  assert.ok(!first.stdout.includes(secret.trim()) && !first.stderr.includes(secret.trim()), 'signing secret is never printed');
  fs.appendFileSync(config, '# existing user configuration\n');
  const second = launch();
  assert.equal(fs.readFileSync(passwordPath, 'utf8'), password);
  assert.match(fs.readFileSync(config, 'utf8'), /existing user configuration/);
  assert.ok(!second.stdout.includes(password.trim()) && !second.stderr.includes(password.trim()), 'password is never printed on restart');
});
