'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {spawnSync} = require('node:child_process');
const {test} = require('node:test');

const app = require('../app/src/main/assets/apps.json').find(app => app.id === 'hermes-agent');
const [service] = app.services;

function fixture(t) {
  const base = fs.mkdtempSync(path.join(os.tmpdir(), 'homedroid-hermes-'));
  t.after(() => fs.rmSync(base, {recursive: true, force: true}));
  const home = path.join(base, 'state');
  const root = path.join(base, 'image');
  fs.mkdirSync(home);
  const writeImage = (relative, content, mode) => {
    const file = path.join(root, relative);
    fs.mkdirSync(path.dirname(file), {recursive: true});
    fs.writeFileSync(file, content, {mode});
  };
  // Execute the shipped launcher with real Python. Stand in for image imports
  // and the gateway process; JSON fixtures are a subset of YAML.
  fs.mkdirSync(path.join(root, '.venv/bin'), {recursive: true});
  const python = spawnSync('python3', ['-c', 'import sys; print(sys.executable)'], {encoding: 'utf8'});
  assert.equal(python.status, 0, python.error?.message || python.stderr);
  fs.symlinkSync(python.stdout.trim(), path.join(root, '.venv/bin/python'));
  writeImage('hermes_yaml.py', `
from json import JSONDecodeError as YAMLError, loads, dump
from types import SimpleNamespace
def roundtrip_yaml():
    return SimpleNamespace(load=lambda text: loads(text) if text else None, dump=dump)
`);
  writeImage('dotenv/parser.py', `
from types import SimpleNamespace as Entry
def parse_stream(stream):
    for line in stream:
        key, sep, value = line.strip().removeprefix("export ").partition("=")
        yield Entry(key=key.strip() if sep else None,
                    value=value.strip().strip("'\\\"") if sep else None,
                    original=Entry(string=line))
`);
  writeImage('gateway/webapp_listener.py', String.raw`
from urllib.parse import urlsplit
def _public_url(value):
    if value is None or value == "":
        return ""
    if not isinstance(value, str) or any(c in value for c in "\"'<> \t\r\n?#@\\"):
        return None
    url = value.rstrip("/")
    try:
        parts = urlsplit(url)
        port = parts.port
    except ValueError:
        return None
    return url if parts.scheme in {"http", "https"} and parts.hostname and port != 0 else None
`);
  writeImage('hermes_cli/env_loader.py', `
import os
def selected_config_backend_name(home):
    return os.environ.get("HERMES_TEST_BACKEND", "file")
`);
  writeImage('hermes_cli/runtime_state.py', 'def collect_generations(root): pass\n');
  writeImage('pm/environments.py', 'def install_state_dir(root): return root\n');
  writeImage('pm/runtime.py', 'def collect_runtime_generations(root): pass\n');
  writeImage('pm/recovery.py', 'def refresh_dependencies(root): print("refresh", flush=True)\n');
  writeImage('scripts/docker_config_migrate.py', `
import os
print("migrate")
raise SystemExit(int(os.environ.get("HERMES_TEST_MIGRATE_FAILURE", "0")))
`);
  writeImage('.env.example', 'OTHER=keep\nAPI_SERVER_KEY=\n');
  writeImage('cli-config.yaml.example', JSON.stringify({
    _config_version: 59,
    updates: {check: true, backup_keep: 5},
    model: {default: 'example/model'},
  }));
  writeImage('docker/SOUL.md', '# Seeded soul\n');
  writeImage('.venv/bin/hermes', `#!/bin/sh
set -eu
test "$*" = "gateway run"
test "$HERMES_DASHBOARD_BASIC_AUTH_USERNAME" = hermes
test "$HERMES_DASHBOARD_BASIC_AUTH_PASSWORD" = "$(cat "$HERMES_HOME/.homedroid-password")"
test "$HERMES_DASHBOARD_BASIC_AUTH_SECRET" = "$(cat "$HERMES_HOME/.homedroid-signing-secret")"
test "$HERMES_DASHBOARD_BASIC_AUTH_PASSWORD" != "$HERMES_DASHBOARD_BASIC_AUTH_SECRET"
printf 'gateway\\n'
`, 0o700);
  const config = path.join(home, 'config.yaml');
  const envFile = path.join(home, '.env');
  const [sh, flags, script] = service.run;
  return {
    home, config, envFile,
    writeConfig: config => fs.writeFileSync(path.join(home, 'config.yaml'), JSON.stringify(config)),
    readConfig: () => JSON.parse(fs.readFileSync(config, 'utf8')),
    launch: (extraEnv = {}) => spawnSync(sh, [flags, script.replace('cd /opt/hermes', `cd "${root}"`)
      .replace('/opt/hermes/.venv/bin/python', `"${root}/.venv/bin/python"`)], {
      env: {PATH: process.env.PATH, ...service.env, HOME: home, HERMES_HOME: home,
        XDG_RUNTIME_DIR: path.join(home, 'run'), ...extraEnv},
      encoding: 'utf8',
      timeout: 5000,
    }),
  };
}

test('Hermes is digest-pinned and keeps secrets outside the service spec', () => {
  assert.match(app.images.server, /^docker\.io\/nousresearch\/hermes-agent@sha256:[0-9a-f]{64}$/);
  assert.equal(app.update.kind, 'oci');
  assert.deepEqual(app.arches, ['arm64', 'amd64']);
  assert.equal(app.port, 9120);
  assert.equal(app.openable, false);
  assert.deepEqual(app.connection, {username: 'hermes', passwordFile: '@data/state/.homedroid-password'});
  assert.equal(service.env.UV_LINK_MODE, 'copy');
  assert.ok(!Object.keys(service.env).some(key => /PASSWORD|SECRET|KEY|TOKEN/i.test(key)));
  assert.match(app.description, /run commands and access files/);
});

test('Hermes seeds the image defaults, runs migration and refresh, and keeps credentials across restarts', t => {
  const f = fixture(t);
  const first = f.launch();
  assert.equal(first.status, 0, first.stderr);
  assert.equal(first.stdout, 'migrate\nrefresh\ngateway\n');
  for (const dir of ['logs/gateways', 'platforms/pairing', 'skills', 'run']) {
    assert.ok(fs.statSync(path.join(f.home, dir)).isDirectory(), dir);
  }
  const soul = path.join(f.home, 'SOUL.md');
  assert.equal(fs.readFileSync(soul, 'utf8'), '# Seeded soul\n');
  fs.writeFileSync(soul, '# Operator soul\n');
  const cfg = f.readConfig();
  assert.deepEqual(cfg.webapp, {enabled: true, host: '127.0.0.1', port: app.port, public_url: 'https://hermes.invalid'});
  assert.deepEqual(cfg.updates, {check: false, backup_keep: 5});
  assert.deepEqual(cfg.plugins, {auto_update_check_hours: 0, auto_apply: false});
  assert.deepEqual(cfg.telemetry.shared_metrics, {enabled: false, send: false});
  assert.equal(cfg._config_version, 59);
  const env = fs.readFileSync(f.envFile, 'utf8');
  assert.match(env, /^OTHER=keep\nAPI_SERVER_KEY=[a-f0-9]{64}\n$/);
  const passwords = ['.homedroid-password', '.homedroid-signing-secret'].map(name => path.join(f.home, name));
  const values = passwords.map(file => fs.readFileSync(file, 'utf8'));
  values.forEach(value => {
    assert.match(value, /^[a-f0-9]{64}\n$/);
    assert.ok(!(first.stdout + first.stderr).includes(value.trim()));
  });
  for (const file of [f.config, f.envFile, ...passwords]) assert.equal(fs.statSync(file).mode & 0o777, 0o600);
  const inode = fs.statSync(f.config).ino;
  const second = f.launch();
  assert.equal(second.status, 0, second.stderr);
  assert.equal(fs.statSync(f.config).ino, inode, 'unchanged config is not replaced');
  assert.equal(fs.readFileSync(f.envFile, 'utf8'), env);
  assert.equal(fs.readFileSync(soul, 'utf8'), '# Operator soul\n');
  assert.deepEqual(passwords.map(file => fs.readFileSync(file, 'utf8')), values);
});

test('Hermes corrects the legacy bind while preserving operator settings and quoted API keys', t => {
  const f = fixture(t);
  const config = {
    webapp: {enabled: false, host: '0.0.0.0', port: 9999, public_url: 'https://private.example:8443/'},
    model: {default: 'operator/model'},
    plugins: {auto_apply: true, auto_update_check_hours: 60},
    updates: {check: true},
    telemetry: {shared_metrics: null},
  };
  f.writeConfig(config);
  const env = 'export API_SERVER_KEY = "operator-key-0123456"\n';
  fs.writeFileSync(f.envFile, env);
  const run = f.launch({HERMES_TEST_MIGRATE_FAILURE: '1'});
  assert.equal(run.status, 0, run.stderr);
  assert.match(run.stderr, /webapp\.host to 127\.0\.0\.1/);
  assert.match(run.stderr, /migration failed; continuing/);
  assert.deepEqual(f.readConfig(), {...config,
    webapp: {enabled: true, host: '127.0.0.1', port: app.port, public_url: 'https://private.example:8443'},
    telemetry: {shared_metrics: {enabled: false, send: false}},
  });
  assert.equal(fs.readFileSync(f.envFile, 'utf8'), env);
  fs.writeFileSync(f.envFile, 'KEEP=1\nAPI_SERVER_KEY=\n');
  assert.equal(f.launch({API_SERVER_KEY: 'operator-key-0123456'}).status, 0);
  assert.equal(fs.readFileSync(f.envFile, 'utf8'), 'KEEP=1\n');
});

test('Hermes refuses invalid config or a non-file backend without starting the gateway', t => {
  const f = fixture(t);
  for (const [raw, diagnostic] of [
    ['{broken', /invalid YAML/],
    ['[]', /top level/],
    ['{"webapp": []}', /webapp.*must be a YAML mapping/],
    ['{"updates": false}', /updates.*must be a YAML mapping/],
    ['{"telemetry":{"shared_metrics":[]}}', /telemetry\.shared_metrics.*must be a YAML mapping/],
  ]) {
    fs.writeFileSync(f.config, raw);
    const run = f.launch();
    assert.equal(run.status, 1);
    assert.match(run.stderr, diagnostic);
    assert.doesNotMatch(run.stderr, /Traceback/);
    assert.equal(run.stdout, '');
    assert.equal(fs.readFileSync(f.config, 'utf8'), raw);
  }
  f.writeConfig({webapp: null, plugins: null, telemetry: null});
  assert.equal(f.launch({HERMES_TEST_BACKEND: 'remote'}).status, 1);
  assert.equal(f.readConfig().webapp, null);
  assert.equal(f.launch().status, 0);
  assert.equal(f.readConfig().webapp.host, '127.0.0.1');
});

test('Hermes rejects invalid and loopback public URLs and accepts private HTTPS', t => {
  const f = fixture(t);
  for (const url of [
    false, [], 'http://private.example', 'https://private.example:0', 'https://private.example:99999',
    'https://private.example:abc', 'https://private.example?query', 'https://private.example#frag',
    'https://user@private.example', 'https://private.example\\path', 'https://[bad',
    'https://localhost.', 'https://127.0.0.2', 'https://[::ffff:127.0.0.1]', 'https://[::]',
  ]) {
    f.writeConfig({webapp: {public_url: url}});
    const run = f.launch();
    assert.equal(run.status, 1, JSON.stringify(url));
    assert.match(run.stderr, /Set webapp\.public_url to a private HTTPS URL/);
    assert.equal(run.stdout, '');
    assert.deepEqual(f.readConfig(), {webapp: {public_url: url}});
  }
  f.writeConfig({webapp: {public_url: 'https://[fd7a:115c:a1e0::1]:8443/'}});
  assert.equal(f.launch().status, 0);
  assert.equal(f.readConfig().webapp.public_url, 'https://[fd7a:115c:a1e0::1]:8443');
});
