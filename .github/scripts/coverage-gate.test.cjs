'use strict';

const assert = require('node:assert/strict');
const { test } = require('node:test');
const { evaluate } = require('./coverage-gate.cjs');

const counter = (type, missed, covered) => `<counter type="${type}" missed="${missed}" covered="${covered}"/>`;
const report = (line, branch) => `<report><package>${counter('LINE', 0, 100)}${counter('BRANCH', 0, 100)}</package>`
  + `${counter('LINE', 100 - line, line)}${counter('BRANCH', 100 - branch, branch)}</report>`;

test('passes when every module meets both minimums exactly', () => {
  assert.equal(evaluate([{ module: 'lib', xml: report(80, 70) }]).passed, true);
});

test('fails when one module is low even if another is fully covered', () => {
  const result = evaluate([{ module: 'lib', xml: report(100, 100) }, { module: 'cli', xml: report(79, 90) }]);

  assert.equal(result.passed, false);
  assert.match(result.summary, /\| cli \| line \| 79\.00% \| 80% \| FAIL \|/);
});

test('fails on branch coverage alone', () => {
  assert.equal(evaluate([{ module: 'lib', xml: report(100, 69) }]).passed, false);
});

test('fails when a report holds no coverage', () => {
  assert.equal(evaluate([{ module: 'lib', xml: '<report></report>' }]).passed, false);
});
