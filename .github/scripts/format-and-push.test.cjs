const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawnSync } = require('node:child_process');
const { test } = require('node:test');

const bash = process.env.TEST_BASH || 'bash';
const script = path.join(__dirname, 'format-and-push.sh');

function fixture() {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'jigsaw-format-'));
  process.once('exit', () => fs.rmSync(root, { recursive: true, force: true }));
  const repo = path.join(root, 'repo');
  const remote = path.join(root, 'remote.git');
  fs.mkdirSync(repo);
  function git(...args) {
    const result = spawnSync('git', args, { cwd: repo, encoding: 'utf8' });
    assert.equal(result.status, 0, result.stderr);
    return result.stdout.trim();
  }
  git('init', '--bare', remote);
  git('init');
  git('config', 'user.name', 'Test');
  git('config', 'user.email', 'test@example.invalid');
  git('checkout', '-b', 'lint-target');
  fs.mkdirSync(path.join(repo, '.github', 'scripts'), { recursive: true });
  if (fs.existsSync(script)) {
    fs.copyFileSync(script, path.join(repo, '.github', 'scripts', 'format-and-push.sh'));
  }
  fs.writeFileSync(path.join(repo, 'Piece.java'), 'class Piece { }\n');
  fs.writeFileSync(path.join(repo, 'README.md'), 'original\n');
  git('add', '.');
  git('commit', '-m', 'Initial');
  git('remote', 'add', 'origin', remote);
  git('push', 'origin', 'HEAD:refs/heads/lint-target');
  const initial = git('rev-parse', 'HEAD');
  const output = path.join(repo, 'output');
  const bin = path.join(repo, 'test-bin');
  fs.mkdirSync(bin);
  fs.writeFileSync(path.join(bin, 'mvn'), `#!/usr/bin/env bash
set -euo pipefail
if [[ "\${FAIL_FORMAT:-0}" == 1 ]]; then exit 17; fi
if [[ "$*" == *spotless:apply* && "\${FIX_FORMAT:-0}" == 1 ]]; then
  printf 'class Piece {\\n}\\n' > Piece.java
fi
`);
  fs.chmodSync(path.join(bin, 'mvn'), 0o755);
  function run(extra = {}) {
    fs.writeFileSync(output, '');
    const result = spawnSync(bash, ['.github/scripts/format-and-push.sh'], {
      cwd: repo,
      encoding: 'utf8',
      env: {
        ...process.env,
        PATH: `${bin}${path.delimiter}${process.env.PATH}`,
        PUSH_BRANCH: 'lint-target',
        GITHUB_OUTPUT: 'output',
        ...extra,
      },
    });
    return { ...result, output: fs.readFileSync(output, 'utf8') };
  }
  return { repo, git, run, initial };
}

test('already formatted code produces no commit or push', () => {
  const f = fixture();
  const result = f.run();
  assert.equal(result.status, 0, result.stderr);
  assert.equal(f.git('rev-parse', 'HEAD'), f.initial);
  assert.match(result.output, new RegExp(`sha=${f.initial}`));
});

test('fixes are pushed once and unrelated files are not committed', () => {
  const f = fixture();
  fs.writeFileSync(path.join(f.repo, 'README.md'), 'unrelated change\n');
  f.git('add', 'README.md');
  const result = f.run({ FIX_FORMAT: '1' });
  assert.equal(result.status, 0, result.stderr);
  const formatted = f.git('rev-parse', 'HEAD');
  assert.notEqual(formatted, f.initial);
  assert.equal(f.git('rev-parse', 'refs/remotes/origin/lint-target'), formatted);
  assert.equal(f.git('diff-tree', '--no-commit-id', '--name-only', '-r', 'HEAD'), 'Piece.java');
  assert.match(result.output, new RegExp(`sha=${formatted}`));
  assert.match(f.git('log', '-1', '--format=%B'), /Co-authored-by: Copilot/);
  assert.equal(f.run().status, 0);
  assert.equal(f.git('rev-parse', 'HEAD'), formatted);
});

test('formatter failure does not commit, push, or report success', () => {
  const f = fixture();
  const result = f.run({ FAIL_FORMAT: '1' });
  assert.equal(result.status, 17, result.stderr);
  assert.equal(f.git('rev-parse', 'HEAD'), f.initial);
  assert.equal(result.output, '');
});

test('a newer remote commit is never overwritten', () => {
  const f = fixture();
  fs.writeFileSync(path.join(f.repo, 'README.md'), 'new remote commit\n');
  f.git('add', 'README.md');
  f.git('commit', '-m', 'Newer commit');
  const newer = f.git('rev-parse', 'HEAD');
  f.git('push', 'origin', 'HEAD:refs/heads/lint-target');
  f.git('checkout', '--detach', f.initial);
  const result = f.run({ FIX_FORMAT: '1' });
  assert.notEqual(result.status, 0);
  assert.match(result.stderr, /non-fast-forward|fetch first/);
  assert.equal(f.git('ls-remote', 'origin', 'refs/heads/lint-target').split(/\s+/)[0], newer);
  assert.equal(result.output, '');
});
