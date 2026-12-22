// Termix is a single-service OCI module: nginx and the Node backend from the
// pinned image, with every state file under /app/data. These checks keep its
// port, proot launcher choice and data bind from regressing.
"use strict";
const {test} = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");

const catalog = JSON.parse(fs.readFileSync("app/src/main/assets/apps.json", "utf8"));
const termix = catalog.find(a => a.id === "termix");
const svc = termix?.services.find(s => s.name === "server");

test("Termix is a pinned OCI module on a port no other module uses", () => {
  assert.ok(termix, "termix catalog entry missing");
  assert.equal(termix.port, 8092);
  assert.equal(termix.update.kind, "oci");
  assert.deepEqual(termix.arches, ["arm64", "amd64"]);
  assert.equal(termix.setupNotice, true, "the first visit creates the administrator");
  assert.deepEqual(termix.images, {server: "ghcr.io/termix-ssh/termix:26.12.2"});
  assert.equal(catalog.filter(a => a.port === termix.port).length, 1, "8092 is shared with another module");
  assert.equal(termix.storage, undefined, "Termix has no separate movable library");
});

test("Termix listens on its catalog port and keeps everything in its data folder", () => {
  assert.deepEqual(termix.services.map(s => s.name), ["server"]);
  assert.equal(svc.image, "server");
  assert.equal(svc.env.PORT, String(termix.port), "nginx must listen where the dashboard links");
  assert.equal(svc.env.DATA_DIR, "/app/data");
  assert.deepEqual(svc.binds, [["@data/termix", "/app/data"]]);
  assert.equal(termix.install, "true");
  assert.equal(termix.uninstall, "true");
});

test("Termix skips the Docker root launcher, whose uid changes proot cannot make", () => {
  // The image entrypoint's root branch chowns the data folder and starts the
  // plugin sandbox as separate Linux users. Under proot everything is one
  // fake-root user, so Termix runs in its supported plain-Node mode instead.
  assert.equal(svc.env.TERMIX_PLUGIN_LAUNCHER, "1");
  assert.equal(svc.run, undefined, "the image's own entrypoint configures nginx and starts the backend");
  assert.equal(svc.env.PUID, undefined);
  assert.equal(svc.env.PGID, undefined);
  assert.equal(svc.sysvipc, undefined, "the Node backend needs no System V IPC");
});
