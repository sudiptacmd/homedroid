#!/usr/bin/env node
// Runs every test suite this machine can run, and says why it skipped the rest.
//
//   node tools/test.mjs                  all suites; installs a pinned jq if it is missing
//   node tools/test.mjs --suite node     only some suites: node, jvm, desktop (repeatable)
//   node tools/test.mjs --no-install     never download anything (also HOMEDROID_NO_INSTALL=1)
//   node tools/test.mjs --list           show what was detected and what would run, then stop
//
// Suites:
//   node     tests/*.test.cjs (dashboard, catalog, release tooling, media-stack helper)
//   jvm      Kotlin unit tests: gradlew testDebugUnitTest (needs a JDK and the Android SDK)
//   desktop  Rust desktop companion: cargo test in desktop/ (needs cargo)
//
// What it works out per platform:
//   - sh: on Windows, Git for Windows' sh is found and put on PATH if it isn't already.
//   - jq (the media-stack tests need it): if missing, the pinned release below is downloaded into
//     .tools/, its SHA-256 checked, and put first on PATH for the tests only. Nothing is installed
//     system-wide. On Windows a small `jq` wrapper runs jq.exe with -b, because native jq.exe
//     otherwise writes CRLF line endings, which the shell script would read as part of each value.
//   - gradlew.bat vs gradlew, and the Android SDK from ANDROID_HOME, ANDROID_SDK_ROOT or
//     local.properties.
// Zero dependencies, like the rest of the repository's tooling.

import {spawnSync, spawn} from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const WINDOWS = process.platform === 'win32';
const SUITES = ['node', 'jvm', 'desktop'];

/** The jq release the tests use when the machine has none, with its published SHA-256s. */
export const JQ = {
  version: '1.8.2',
  url: name => `https://github.com/jqlang/jq/releases/download/jq-1.8.2/${name}`,
  assets: {
    'linux-x64': ['jq-linux-amd64', 'b1c22172dd303f3be49e935aa56aa48a8b7a46e0bc838b4997d3bb451495870f'],
    'linux-arm64': ['jq-linux-arm64', '8b85c817833814ddca00a144c33705546355afccf0cf39b188f3cdb48b852309'],
    'darwin-x64': ['jq-macos-amd64', 'e94b266e3c26690550006abe63152b782280f4e14374accdf04cbde844f00bc0'],
    'darwin-arm64': ['jq-macos-arm64', '2d75340ba57a4b4b4c8708a21c2dc8e958a48aaa8bba13b27f77f6e4c0eca07e'],
    'win32-x64': ['jq-windows-amd64.exe', 'a6fc67fedaf9128a3309a1e2ebb8b986aeccf70122ee46d2cb4849e423f0c627'],
    'win32-arm64': ['jq-windows-arm64.exe', '083b5377392bc57cf27052b6d20a2d927770683bca844632901ff38b4b7b0ac7'],
  },
};

// --- arguments ------------------------------------------------------------------------------

export function parseArgs(argv) {
  const opts = {suites: [], install: process.env.HOMEDROID_NO_INSTALL !== '1', list: false};
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === '--suite') {
      const s = argv[++i];
      if (!SUITES.includes(s)) throw new Error(`unknown suite "${s}"; use ${SUITES.join(', ')}`);
      opts.suites.push(s);
    } else if (a === '--no-install') opts.install = false;
    else if (a === '--list') opts.list = true;
    else if (a === '-h' || a === '--help') opts.help = true;
    else throw new Error(`unknown option ${a}`);
  }
  if (!opts.suites.length) opts.suites = [...SUITES];
  return opts;
}

// --- detection ------------------------------------------------------------------------------

/** First directory on [envPath] holding [name] (with Windows' extensions), or null. */
export function which(name, envPath = process.env.PATH ?? '', platform = process.platform, exists = fs.existsSync) {
  const exts = platform === 'win32' ? ['.exe', '.cmd', '.bat', ''] : [''];
  for (const dir of envPath.split(platform === 'win32' ? ';' : ':').filter(Boolean)) {
    for (const ext of exts) {
      const p = path.join(dir, name + ext);
      if (exists(p)) return p;
    }
  }
  return null;
}

/** Commands the media-stack helper tests need from the shell (see tests/media-stack.test.cjs). */
export const POSIX_TOOLS = ['curl', 'jq', 'flock', 'sleep', 'sed'];

/**
 * Git for Windows' usr/bin directories (sh and coreutils), found through git itself or the usual
 * install places; complete ones (with flock and sleep) first, since portable copies bundled
 * with other apps are often trimmed.
 */
function gitUsrBins() {
  const candidates = [];
  const git = spawnSync('git', ['--exec-path'], {encoding: 'utf8'});
  // <git>/mingw64/libexec/git-core -> <git>/usr/bin
  if (git.status === 0) candidates.push(path.resolve(git.stdout.trim(), '..', '..', '..', 'usr', 'bin'));
  for (const base of [process.env.ProgramFiles, process.env['ProgramFiles(x86)'], process.env.LOCALAPPDATA && path.join(process.env.LOCALAPPDATA, 'Programs')]) {
    if (base) candidates.push(path.join(base, 'Git', 'usr', 'bin'));
  }
  const found = [...new Set(candidates)].filter(d => fs.existsSync(path.join(d, 'sh.exe')));
  return found.sort((a, b) => shellScore(b) - shellScore(a));
}

/** How many of the tools the tests lean on a Git usr/bin has (perl stands in for flock). */
function shellScore(dir) {
  return dir ? ['sleep', 'sed', 'od', 'perl', 'flock'].filter(t => fs.existsSync(path.join(dir, `${t}.exe`))).length : -1;
}

/**
 * A `flock FD` for shells without one (Git for Windows, macOS): Perl takes an exclusive lock on
 * the descriptor the calling shell opened, which keeps it after Perl exits, as util-linux flock
 * does. media-stack.sh only uses this form: ( flock 9 && … ) 9>file.
 */
function flockShim() {
  const bin = path.join(ROOT, '.tools', 'flock-shim', 'bin');
  fs.mkdirSync(bin, {recursive: true});
  fs.writeFileSync(path.join(bin, 'flock'), [
    '#!/bin/sh',
    '# flock FD: exclusive lock on an inherited descriptor (written by tools/test.mjs).',
    'case $# in 1) ;; *) echo "flock: only \'flock FD\' is supported" >&2; exit 64 ;; esac',
    `exec perl -MFcntl=:flock -e 'open(my $fh, ">&=", $ARGV[0]) or die "flock: $!\\n"; flock($fh, LOCK_EX) or die "flock: $!\\n"; exit 0' "$1"`,
    '',
  ].join('\n'), {mode: 0o755});
  return bin;
}

/** Which of [tools] the shell can't find with [env]'s PATH; null when there is no sh at all. */
function missingInShell(tools, env) {
  const r = spawnSync('sh', ['-c', `for t in ${tools.join(' ')}; do command -v "$t" >/dev/null || echo "$t"; done`], {encoding: 'utf8', env});
  if (r.error || r.status !== 0) return null;
  return r.stdout.split(/\s+/).filter(Boolean);
}

function androidSdk() {
  for (const v of [process.env.ANDROID_HOME, process.env.ANDROID_SDK_ROOT]) if (v && fs.existsSync(v)) return v;
  const props = path.join(ROOT, 'local.properties');
  if (fs.existsSync(props)) {
    const m = /^sdk\.dir\s*=\s*(.+)$/m.exec(fs.readFileSync(props, 'utf8'));
    if (m) {
      const dir = m[1].trim().replace(/\\:/g, ':').replace(/\\\\/g, '\\');
      if (fs.existsSync(dir)) return dir;
    }
  }
  return null;
}

function javaVersion() {
  const r = spawnSync('java', ['-version'], {encoding: 'utf8'});
  if (r.error || r.status !== 0) return null;
  return /version "([^"]+)"/.exec(r.stderr)?.[1] ?? 'unknown';
}

/** Whether `jq` as the shell finds it prints CRLF (a native Windows jq.exe without -b). */
function jqWritesCrlf(env) {
  // Looks at the bytes here rather than with od, which trimmed shells may not have.
  const r = spawnSync('sh', ['-c', 'jq -n -r 1'], {env});
  return r.status === 0 && r.stdout.includes(13);
}

export function detect(env = process.env) {
  const d = {platform: process.platform, arch: process.arch, node: process.versions.node, notes: []};
  d.sh = which('sh', env.PATH);
  d.gitUsrBin = null;
  if (WINDOWS) {
    // Use Git for Windows' tools when sh is missing, or when an install beats the sh on PATH
    // (portable copies bundled with other apps are often trimmed).
    const [best] = gitUsrBins();
    const shDir = d.sh && path.dirname(d.sh);
    if (best && (!d.sh || shellScore(best) > shellScore(shDir))) {
      d.gitUsrBin = best;
      d.sh = path.join(best, 'sh.exe');
    }
  }
  d.curl = which('curl', env.PATH) ?? (d.gitUsrBin && fs.existsSync(path.join(d.gitUsrBin, 'curl.exe')) ? path.join(d.gitUsrBin, 'curl.exe') : null);
  d.jq = which('jq', env.PATH);
  d.java = javaVersion();
  d.androidSdk = androidSdk();
  d.cargo = which('cargo', env.PATH);
  return d;
}

// --- jq ---------------------------------------------------------------------------------------

function sha256(file) {
  return crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex');
}

/** Downloads the pinned jq into .tools/ (once) and returns the directory to put on PATH. */
async function provideJq(log) {
  const key = `${process.platform}-${process.arch}`;
  const asset = JQ.assets[key];
  if (!asset) throw new Error(`no pinned jq build for ${key}; install jq yourself`);
  const [name, want] = asset;
  const dir = path.join(ROOT, '.tools', `jq-${JQ.version}`);
  const exe = path.join(dir, WINDOWS ? 'jq.exe' : 'jq');
  if (!fs.existsSync(exe) || sha256(exe) !== want) {
    log(`downloading jq ${JQ.version} (${name}) into ${path.relative(ROOT, dir)}`);
    fs.mkdirSync(dir, {recursive: true});
    const res = await fetch(JQ.url(name), {redirect: 'follow'});
    if (!res.ok) throw new Error(`jq download failed: HTTP ${res.status}`);
    const bytes = Buffer.from(await res.arrayBuffer());
    const got = crypto.createHash('sha256').update(bytes).digest('hex');
    if (got !== want) throw new Error(`jq checksum mismatch: expected ${want}, got ${got}; nothing was installed`);
    const tmp = exe + '.part';
    fs.writeFileSync(tmp, bytes, {mode: 0o755});
    fs.renameSync(tmp, exe);
    log(`jq ${JQ.version} verified (sha256 ${want.slice(0, 12)}…)`);
  }
  return WINDOWS ? lfWrapper(path.join(dir, 'bin'), '../jq.exe') : dir;
}

/**
 * A `jq` shell wrapper in [binDir] that runs [target] with -b, for LF output. [target] is
 * relative to binDir, or absolute (written with / so the shell takes C:/… paths).
 */
function lfWrapper(binDir, target) {
  fs.mkdirSync(binDir, {recursive: true});
  const exe = path.isAbsolute(target) ? target.split(path.sep).join('/') : `$(dirname "$0")/${target}`;
  const script = `#!/bin/sh\n# Native Windows jq writes CRLF unless asked for binary output.\nexec "${exe}" -b "$@"\n`;
  fs.writeFileSync(path.join(binDir, 'jq'), script, {mode: 0o755});
  return binDir;
}

// --- running ----------------------------------------------------------------------------------

function prependPath(env, dir) {
  const key = Object.keys(env).find(k => k.toUpperCase() === 'PATH') ?? 'PATH';
  return {...env, [key]: dir + path.delimiter + (env[key] ?? '')};
}

function run(cmd, args, opts) {
  return new Promise(resolve => {
    const started = Date.now();
    const child = spawn(cmd, args, {stdio: 'inherit', ...opts});
    child.on('error', e => resolve({code: 1, ms: Date.now() - started, error: e.message}));
    child.on('close', code => resolve({code: code ?? 1, ms: Date.now() - started}));
  });
}

/** Each suite: why it can't run here (a string), or how to run it. */
export function plan(d, env) {
  const nodeFiles = fs.readdirSync(path.join(ROOT, 'tests')).filter(f => f.endsWith('.test.cjs')).sort()
    .map(f => path.join('tests', f));
  return {
    node: {cmd: process.execPath, args: ['--test', ...nodeFiles], cwd: ROOT},
    jvm: !d.java ? 'no JDK: install JDK 17 or newer'
      : !d.androidSdk ? 'no Android SDK: set ANDROID_HOME or sdk.dir in local.properties'
      : WINDOWS
        // Node will not start a .bat without a shell. Its full path, since cmd may be set not to
        // look in the current directory (NoDefaultCurrentDirectoryInExePath), quoted verbatim so
        // paths with spaces survive cmd's /s quote handling.
        ? {cmd: env.ComSpec || 'cmd.exe', args: ['/d', '/s', '/c', `""${path.join(ROOT, 'gradlew.bat')}" --no-daemon testDebugUnitTest"`],
          cwd: ROOT, windowsVerbatimArguments: true}
        : {cmd: path.join(ROOT, 'gradlew'), args: ['--no-daemon', 'testDebugUnitTest'], cwd: ROOT},
    desktop: !d.cargo ? 'no cargo: install Rust from rustup.rs'
      : {cmd: 'cargo', args: ['test', '--locked'], cwd: path.join(ROOT, 'desktop')},
  };
}

function fmtMs(ms) { return ms < 60_000 ? `${(ms / 1000).toFixed(1)}s` : `${Math.floor(ms / 60_000)}m ${Math.round(ms % 60_000 / 1000)}s`; }

async function main() {
  let opts;
  try { opts = parseArgs(process.argv.slice(2)); } catch (e) { console.error(e.message); process.exit(2); }
  if (opts.help) { console.log(fs.readFileSync(fileURLToPath(import.meta.url), 'utf8').split('\n').slice(1, 22).map(l => l.replace(/^\/\/ ?/, '')).join('\n')); return; }
  const log = m => console.log(`[test] ${m}`);

  let env = {...process.env};
  const d = detect(env);
  if (d.gitUsrBin) { env = prependPath(env, d.gitUsrBin); log(`using Git for Windows tools from ${d.gitUsrBin}`); }

  // jq: only the node suite needs it, for the media-stack helper tests.
  if (opts.suites.includes('node') && d.sh) {
    if (!d.jq) {
      if (opts.install) {
        try { env = prependPath(env, await provideJq(log)); d.jq = `.tools/jq-${JQ.version} (pinned)`; }
        catch (e) { d.notes.push(`jq: ${e.message}; the media-stack tests will be skipped`); }
      } else d.notes.push('jq missing and --no-install given: the media-stack tests will be skipped');
    } else if (WINDOWS && jqWritesCrlf(env)) {
      // A jq.exe someone installed: wrap it too, so the shell gets LF output.
      env = prependPath(env, lfWrapper(path.join(ROOT, '.tools', 'jq-wrap', 'bin'), d.jq));
      d.notes.push(`wrapped ${d.jq} with -b so it writes LF line endings`);
    }
  }
  if (!d.sh) d.notes.push('no sh: the media-stack tests will be skipped (on Windows, install Git for Windows)');
  else if (opts.suites.includes('node')) {
    if (missingInShell(['flock'], env)?.length && !missingInShell(['perl'], env)?.length) {
      env = prependPath(env, flockShim());
      d.notes.push('no flock in this shell: using a Perl flock shim from .tools/flock-shim');
    }
    const missing = missingInShell(POSIX_TOOLS, env);
    d.shellMissing = missing ?? POSIX_TOOLS;
    if (d.shellMissing.length) {
      d.notes.push(`the shell lacks ${d.shellMissing.join(', ')}: the media-stack tests will be skipped` +
        (WINDOWS ? ' (install Git for Windows from git-scm.com, or run the tests in WSL)' : ` (install ${d.shellMissing.join(', ')})`));
    }
  }
  if (WINDOWS) d.notes.push('Windows: tests that need symbolic links are skipped unless Developer Mode is on, and one release-docs test needs a POSIX shell for its fake gh');

  console.log([
    '',
    `platform  ${d.platform}/${d.arch}, node ${d.node}`,
    `sh        ${d.sh ?? 'missing'}`,
    `curl      ${d.curl ?? 'missing'}`,
    `jq        ${d.jq ?? 'missing'}`,
    `java      ${d.java ?? 'missing'}`,
    `android   ${d.androidSdk ?? 'missing'}`,
    `cargo     ${d.cargo ?? 'missing'}`,
    ...d.notes.map(n => `note      ${n}`),
    '',
  ].join('\n'));

  const steps = plan(d, env);
  if (opts.list) {
    for (const s of opts.suites) console.log(`${s.padEnd(8)}  ${typeof steps[s] === 'string' ? `skip: ${steps[s]}` : `${path.basename(steps[s].cmd)} ${steps[s].args.join(' ')}`}`);
    return;
  }

  const results = [];
  for (const s of opts.suites) {
    const step = steps[s];
    if (typeof step === 'string') { results.push({suite: s, status: 'skipped', why: step}); continue; }
    log(`--- ${s} ---`);
    const r = await run(step.cmd, step.args, {cwd: step.cwd, env, windowsVerbatimArguments: step.windowsVerbatimArguments});
    results.push({suite: s, status: r.code === 0 ? 'passed' : 'FAILED', why: r.error ?? (r.code === 0 ? '' : `exit code ${r.code}`), ms: r.ms});
  }

  console.log('\n[test] summary');
  for (const r of results) console.log(`  ${r.suite.padEnd(8)} ${r.status.padEnd(8)} ${r.ms != null ? fmtMs(r.ms).padStart(7) : '       '}  ${r.why}`);
  process.exitCode = results.some(r => r.status === 'FAILED') ? 1 : 0;
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main().catch(e => { console.error(`[test] ${e.stack || e.message}`); process.exit(1); });
}
