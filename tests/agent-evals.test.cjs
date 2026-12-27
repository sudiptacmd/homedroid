// node --test tests/agent-evals.test.cjs: the history eval in tools/eval-agent-history.mjs.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const {pathToFileURL} = require('node:url');

test('past agent and CI failures stay fixed', async () => {
  const {evaluate, report} = await import(pathToFileURL(path.resolve('tools/eval-agent-history.mjs')).href);
  const cases = evaluate();
  assert.ok(cases.every(c => !c.problems.length), `\n${report(cases)}`);
});
