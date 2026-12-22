// AFFiNE is a multi-service OCI module: pgvector PostgreSQL, Alpine Valkey and the AFFiNE server.
// These checks keep its private loopback services and start order from regressing.
"use strict";
const {test} = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");

const catalog = JSON.parse(fs.readFileSync("app/src/main/assets/apps.json", "utf8"));
const affine = catalog.find(a => a.id === "affine");
const svc = name => affine.services.find(s => s.name === name);

test("AFFiNE is a pinned multi-service OCI module on its own port", () => {
  assert.ok(affine, "affine catalog entry missing");
  assert.equal(affine.port, 3010);
  assert.equal(affine.update.kind, "oci");
  assert.deepEqual(affine.arches, ["arm64", "amd64"]);
  assert.equal(affine.setupNotice, true, "the first visit creates the administrator");
  assert.deepEqual(affine.images, {
    server: "ghcr.io/toeverything/affine:0.27.4",
    postgres: "pgvector/pgvector:0.8.7-pg16",
  });
  assert.equal(affine.install, "apk add --no-cache valkey valkey-lua");
  assert.deepEqual(affine.services.map(s => s.name), ["postgres", "valkey", "server"]);
  assert.deepEqual(affine.storage, {path: "/root/.affine/storage", label: "Workspace files"});
});

test("AFFiNE PostgreSQL keeps loopback password-protected through the image entrypoint", () => {
  const pg = svc("postgres");
  assert.equal(pg.image, "postgres");
  assert.equal(pg.sysvipc, true);
  assert.equal(pg.env.POSTGRES_USER, "affine");
  assert.equal(pg.env.POSTGRES_DB, "affine");
  assert.equal(pg.env.POSTGRES_PASSWORD, "{{secret}}");
  // The entrypoint's temporary init server names its socket after PGPORT; 5432/5433 belong to other modules.
  assert.equal(pg.env.PGPORT, "5434");
  assert.match(pg.env.POSTGRES_INITDB_ARGS, /--auth-host=scram-sha-256/);
  assert.match(pg.env.POSTGRES_INITDB_ARGS, /--auth-local=scram-sha-256/, "the unix socket is shared across modules");
  assert.deepEqual(pg.binds, [["@data/postgres", "/var/lib/postgresql/data"]]);
  // $0=sh, $1=postgres: the entrypoint only initialises when its first argument is postgres.
  assert.deepEqual(pg.run.slice(-2), ["sh", "postgres"]);
  const sh = pg.run.join("\n");
  assert.match(sh, /sed -E/);
  assert.match(sh, /exec \/usr\/local\/bin\/docker-entrypoint\.sh "\$@"/, "the image's own entrypoint");
  for (const arg of ["listen_addresses=127.0.0.1", "port=5434", "dynamic_shared_memory_type=mmap", "shared_buffers=64MB", "max_connections=30"]) {
    assert.ok(pg.args.includes(arg), `postgres args: ${arg}`);
  }
});

test("AFFiNE Valkey is private and on its own loopback port", () => {
  const valkey = svc("valkey");
  assert.equal(valkey.env.VALKEY_PASSWORD, "{{secret}}");
  const sh = valkey.run.join("\n");
  assert.match(sh, /requirepass %s/);
  assert.match(sh, /umask 077/);
  assert.match(sh, /--bind 127\.0\.0\.1/);
  assert.match(sh, /--port 6381/);
  assert.doesNotMatch(sh, /--requirepass/, "the password must not be on the command line");
});

test("AFFiNE server waits for its database and cache before migrating and starting", () => {
  const server = svc("server");
  assert.equal(server.image, "server");
  assert.equal(server.env.DATABASE_URL, "postgresql://affine:{{secret}}@127.0.0.1:5434/affine");
  assert.equal(server.env.REDIS_SERVER_HOST, "127.0.0.1");
  assert.equal(server.env.REDIS_SERVER_PORT, "6381");
  assert.equal(server.env.REDIS_SERVER_PASSWORD, "{{secret}}");
  assert.equal(server.env.AFFINE_INDEXER_ENABLED, "false");
  assert.equal(server.env.AFFINE_SERVER_PORT, "3010");
  assert.equal(server.env.LISTEN_ADDR, "0.0.0.0");
  assert.equal(server.env.NODE_OPTIONS, "--max-old-space-size=512");
  assert.deepEqual(server.binds, [
    ["@data/config", "/root/.affine/config"],
    ["@storage", "/root/.affine/storage"],
  ]);
  const sh = server.run.join("\n");
  assert.match(sh, /net\.connect/, "the image has no curl, wget or nc");
  const db = sh.indexOf("port_wait 5434");
  const cache = sh.indexOf("port_wait 6381");
  const migrate = sh.indexOf("node ./scripts/self-host-predeploy.js");
  const start = sh.indexOf("exec node ./dist/main.js");
  assert.ok(db >= 0 && cache > db, "waits for PostgreSQL first");
  assert.ok(migrate > cache, "migrations run only after the cache is reachable");
  assert.ok(start > migrate, "the server starts after migrations");
});
