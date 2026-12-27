#!/usr/bin/env node
// Regression eval built from recurring failures in this repository's agent histories and CI.
// It checks the repository (guidance and gates), not a model: no agent is run, nothing is fetched.
//
//   node tools/eval-agent-history.mjs             this checkout
//   node tools/eval-agent-history.mjs <dir>       another checkout, e.g. an older commit
//
// tests/agent-evals.test.cjs runs it, so CI's `node --test tests/*.test.cjs` does too.

import {spawnSync} from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';

const HERE = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');

export function evaluate(root = HERE) {
  const read = file => {
    try { return fs.readFileSync(path.join(root, file), 'utf8'); } catch { return ''; }
  };
  const agents = read('AGENTS.md');
  /** Text of the `## title` section, so a rule only counts where an agent would look for it. */
  const section = title => agents.split(/^## /m).find(s => s.startsWith(title)) ?? '';
  const checklist = section('Sync & Verification Checklist');
  const history = section('Working in a fork and with memory');
  const need = (ok, message) => ok ? [] : [message];

  const cases = [];
  const add = (name, problems) => cases.push({name, problems});

  // Website CI failed run after run on copy that no local check or PR check looked at.
  const site = spawnSync(process.execPath, ['tools/marketing/check-site.mjs'], {cwd: root, encoding: 'utf8'});
  const gated = fs.existsSync(path.join(root, 'tests'))
    && fs.readdirSync(path.join(root, 'tests')).some(f => f.endsWith('.test.cjs') && read(`tests/${f}`).includes('eval-agent-history'));
  add('website check passes and is gated', [
    ...need(site.status === 0, `check-site.mjs exits ${site.status}:\n${(site.stderr || site.stdout || '').trim()}`),
    ...need(checklist.includes('node tools/marketing/check-site.mjs'), 'AGENTS.md checklist does not run tools/marketing/check-site.mjs'),
    ...need(gated, 'no tests/*.test.cjs runs this eval, so pull requests never see a broken website'),
  ]);

  // Every update driver in the catalog needs its own numbered rule.
  const kinds = [...new Set(JSON.parse(read('app/src/main/assets/apps.json') || '[]').map(a => a.update.kind))].sort();
  add('every update driver is documented', [
    ...need(kinds.length > 0, 'no update drivers found in apps.json'),
    ...kinds.filter(k => !new RegExp(`^\\d+\\. \\*\\*\`${k}\``, 'm').test(agents))
      .map(k => `AGENTS.md has no numbered "${k}" driver section (apps.json uses it)`),
  ]);

  // gh in a fork, and Engram project names guessed from a scratch directory.
  add('fork gh and Engram project guidance', [
    ...need(/\bgh\b[^\n]*`?-R <owner>\/<repo>/.test(history), 'AGENTS.md does not say to pass gh `-R <owner>/<repo>` in a fork'),
    ...need(/Engram/.test(history) && /omit `project`/.test(history), 'AGENTS.md does not say to omit the Engram `project` when unsure'),
  ]);

  // Constraints of building and running on a phone.
  const workers = /^org\.gradle\.workers\.max=(\d+)/m.exec(read('gradle.properties'))?.[1];
  add('phone and proot constraints', [
    ...need(agents.includes('UV_LINK_MODE=copy'), 'AGENTS.md omits UV_LINK_MODE=copy'),
    ...need(/Never perform network I\/O or run `proot` synchronously/.test(agents), 'AGENTS.md omits the non-blocking status endpoint rule'),
    ...need(workers && agents.includes(`org.gradle.workers.max=${workers}`), `AGENTS.md omits the Gradle worker bound (org.gradle.workers.max=${workers})`),
  ]);

  return cases;
}

export function report(cases) {
  const lines = cases.flatMap(c => [
    `${c.problems.length ? 'FAIL' : 'PASS'}  ${c.name}`,
    ...c.problems.map(p => `      - ${p.replaceAll('\n', '\n        ')}`),
  ]);
  lines.push(`${cases.filter(c => !c.problems.length).length}/${cases.length} cases pass`);
  return lines.join('\n');
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const cases = evaluate(path.resolve(process.argv[2] ?? HERE));
  console.log(report(cases));
  process.exitCode = cases.some(c => c.problems.length) ? 1 : 0;
}
