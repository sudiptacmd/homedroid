// Gramps Web is a single-service OCI module: the all-in-one grampsweb image
// serves the API and the frontend, with the family tree, user accounts and
// caches under /app/data and the media library in the movable storage folder.
"use strict";
const {test} = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");

const catalog = JSON.parse(fs.readFileSync("app/src/main/assets/apps.json", "utf8"));
const gramps = catalog.find(a => a.id === "gramps");
const svc = gramps?.services.find(s => s.name === "server");

test("Gramps Web is a pinned OCI module on a port no other module uses", () => {
  assert.ok(gramps, "gramps catalog entry missing");
  assert.equal(gramps.port, 8093);
  assert.equal(gramps.update.kind, "oci");
  assert.deepEqual(gramps.arches, ["arm64", "amd64"]);
  assert.equal(gramps.setupNotice, true, "the first visit creates the owner");
  assert.deepEqual(gramps.images, {server: "ghcr.io/gramps-project/grampsweb:26.12.1"});
  assert.equal(catalog.filter(a => a.port === gramps.port).length, 1, "8093 is shared with another module");
  assert.deepEqual(gramps.storage, {path: "/app/media", label: "Media files"});
});

test("Gramps Web serves the UI and API on the catalog port", () => {
  assert.deepEqual(gramps.services.map(s => s.name), ["server"]);
  assert.equal(svc.image, "server");
  assert.equal(svc.run[0], "/docker-entrypoint.sh", "the image entrypoint migrates the user database");
  const run = svc.run.join(" ");
  assert.match(run, /gunicorn/);
  assert.match(run, /-b 0\.0\.0\.0:8093/, "gunicorn must listen where the dashboard links");
  assert.ok(run.includes("--preload"), "workers share the loaded Gramps app");
  assert.equal(svc.env.GUNICORN_NUM_WORKERS, "2");
  assert.equal(svc.env.GUNICORN_TIMEOUT, "600");
});

test("Gramps Web keeps the tree, users and caches, and its media can move", () => {
  assert.equal(svc.env.GRAMPSWEB_SECRET_KEY, "{{secret}}");
  assert.equal(svc.env.GRAMPSWEB_TREE, "Gramps Web");
  assert.equal(svc.env.GRAMPSWEB_DISABLE_TELEMETRY, "true");
  assert.equal(svc.env.GRAMPSWEB_REGISTRATION_DISABLED, "true");
  assert.deepEqual(svc.binds, [
    ["@data/users", "/app/users"],
    ["@data/indexdir", "/app/indexdir"],
    ["@data/thumbnails", "/app/thumbnail_cache"],
    ["@data/cache", "/app/cache"],
    ["@data/db", "/root/.gramps/grampsdb"],
    ["@storage", "/app/media"],
  ]);
});
