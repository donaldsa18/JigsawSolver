'use strict';

const assert = require('node:assert/strict');
const { spawnSync } = require('node:child_process');
const path = require('node:path');
const { test } = require('node:test');

const root = path.resolve(__dirname, '../..');
const script = path.join(root, 'validate.ps1').replace(/'/g, "''");

function run(options, output = '[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0', exitCode = 0) {
  return spawnSync(process.platform === 'win32' ? 'powershell.exe' : 'pwsh', ['-NoProfile', '-Command', `
    function mvn {
      Write-Output ('INVOKED:' + (ConvertTo-Json -Compress -InputObject @{ arguments = @($args); cwd = $PWD.Path }))
      Write-Output '${output.replace(/'/g, "''")}'
      $global:LASTEXITCODE = ${exitCode}
    }
    Set-Location ([System.IO.Path]::GetTempPath())
    & '${script}' ${options}
    exit $LASTEXITCODE
  `], { encoding: 'utf8' });
}

test('quick mode selects CLI and prerequisites, preserves selector and reports deferred checks', () => {
  const result = run("-Mode quick -Module solver-cli -Tests 'FirstTest#one+two,SecondTest' -Offline");
  assert.equal(result.status, 0, result.stderr);
  const invocation = JSON.parse(result.stdout.match(/INVOKED:(.+)/)[1]);
  assert.equal(invocation.cwd.toLowerCase(), root.toLowerCase());
  assert.ok(invocation.arguments.includes('-o'));
  assert.ok(invocation.arguments.includes('solver-cli'));
  assert.ok(invocation.arguments.includes('-am'));
  assert.ok(invocation.arguments.includes('-Dtest=FirstTest#one+two,SecondTest'));
  assert.ok(invocation.arguments.includes('test'));
  assert.ok(invocation.arguments.includes('spotless:check'));
  assert.ok(!invocation.arguments.includes('verify'));
  assert.match(result.stdout, /Deferred:.*PMD.*CPD.*SpotBugs.*coverage.*packaging/);
});

test('quick mode requires explicit tests before running Maven', () => {
  const result = run('-Mode quick');
  assert.notEqual(result.status, 0);
  assert.doesNotMatch(result.stdout, /INVOKED:/);
});

test('quick mode fails if no selected tests actually ran', () => {
  for (const output of [
    '[INFO] No tests to run.',
    '[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 2',
  ]) {
    const result = run("-Mode quick -Tests 'MissingTest'", output);
    assert.notEqual(result.status, 0);
    assert.match(result.stderr, /No selected tests executed/);
  }
});

test('Maven failures propagate without a success-shaped summary', () => {
  const result = run("-Mode quick -Tests 'BrokenTest'", '[ERROR] Compilation failure', 7);
  assert.equal(result.status, 7);
  assert.doesNotMatch(result.stdout, /validation passed/i);
});

test('quick mode rejects test failures even if Maven was configured to ignore them', () => {
  const result = run("-Mode quick -Tests 'BrokenTest'",
    '[INFO] Tests run: 1, Failures: 1, Errors: 0, Skipped: 0');
  assert.notEqual(result.status, 0);
  assert.match(result.stderr, /tests reported failures/);
  assert.doesNotMatch(result.stdout, /validation passed/i);
});

test('full mode retains clean verify and forbids a partial full-validation run', () => {
  const result = run('-Mode full');
  assert.equal(result.status, 0, result.stderr);
  const invocation = JSON.parse(result.stdout.match(/INVOKED:(.+)/)[1]);
  assert.ok(invocation.arguments.includes('clean'));
  assert.ok(invocation.arguments.includes('verify'));
  assert.ok(!invocation.arguments.some(argument => argument.startsWith('-Dtest=')));
  for (const options of ["-Mode full -Tests 'OneTest'", '-Mode full -Module solver-lib']) {
    const invalid = run(options);
    assert.notEqual(invalid.status, 0);
    assert.doesNotMatch(invalid.stdout, /INVOKED:/);
  }
});
