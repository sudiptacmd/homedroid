// Gitea is a single-service OCI module. The official image supervises Gitea and
// OpenSSH with s6 and drops to the git user, which cannot work under proot's one
// fake-root user, so the module runs Gitea directly and serves HTTP only.
"use strict";
const {test} = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");

const catalog = JSON.parse(fs.readFileSync("app/src/main/assets/apps.json", "utf8"));
const gitea = catalog.find(a => a.id === "gitea");
const svc = gitea?.services.find(s => s.name === "server");

test("Gitea is a pinned OCI module on a port no other module uses", () => {
  assert.ok(gitea, "gitea catalog entry missing");
  assert.equal(gitea.port, 8094);
  assert.equal(gitea.update.kind, "oci");
  assert.deepEqual(gitea.arches, ["arm64", "amd64"]);
  assert.equal(gitea.setupNotice, true, "the install page creates the administrator");
  assert.deepEqual(gitea.images, {server: "gitea/gitea:28.5.0"});
  assert.equal(catalog.filter(a => a.port === gitea.port).length, 1, "8094 is shared with another module");
  assert.deepEqual(gitea.storage, {path: "/data/git", label: "Git repositories"});
});

test("Gitea runs directly instead of the image's s6 tree and git user", () => {
  assert.deepEqual(gitea.services.map(s => s.name), ["server"]);
  assert.equal(svc.image, "server");
  assert.equal(svc.run[0], "/usr/bin/entrypoint", "the image entrypoint prepares the data folders");
  const run = svc.run.join("\n");
  assert.match(run, /environment-to-ini --config \/data\/gitea\/conf\/app\.ini/);
  assert.match(run, /exec \/app\/gitea\/gitea web/);
  assert.doesNotMatch(run, /s6-svscan/);
  assert.doesNotMatch(run, /su-exec/);
  assert.match(run, /\[cron\.update_checker\]/, "no version check to dl.gitea.com");
  assert.match(run, /ENABLED = false/);
});

test("Gitea serves HTTP on the catalog port with SQLite and keeps repos in storage", () => {
  assert.equal(svc.env.HTTP_PORT, String(gitea.port));
  assert.equal(svc.env.ROOT_URL, "http://localhost:8094/");
  assert.equal(svc.env.DISABLE_SSH, "true");
  assert.equal(svc.env.DB_TYPE, "sqlite3");
  assert.equal(svc.env.INSTALL_LOCK, "false");
  assert.equal(svc.env.DISABLE_REGISTRATION, "true");
  assert.equal(svc.env.SECRET_KEY, "{{secret}}");
  assert.equal(svc.env.GITEA__picture__DISABLE_GRAVATAR, "true");
  assert.deepEqual(svc.binds, [
    ["@data/gitea", "/data/gitea"],
    ["@storage", "/data/git"],
  ]);
});
