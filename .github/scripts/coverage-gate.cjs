'use strict';

const fs = require('node:fs');

const MINIMUMS = { LINE: 80, BRANCH: 70 };

function reportTotals(xml) {
  // Report-wide counters are the ones following the last package.
  const tail = xml.slice(xml.lastIndexOf('</package>') + 1);
  const totals = {};
  for (const [, type, missed, covered] of tail.matchAll(
    /<counter type="(\w+)" missed="(\d+)" covered="(\d+)"\s*\/>/g)) {
    totals[type] = { missed: Number(missed), covered: Number(covered) };
  }
  return totals;
}

function evaluate(reports) {
  let passed = true;
  const rows = [];
  for (const { module, xml } of reports) {
    const totals = reportTotals(xml);
    for (const [type, minimum] of Object.entries(MINIMUMS)) {
      const counter = totals[type];
      const total = counter ? counter.missed + counter.covered : 0;
      const percent = total ? (100 * counter.covered) / total : 0;
      const ok = total > 0 && percent >= minimum;
      passed &&= ok;
      rows.push(`| ${module} | ${type.toLowerCase()} | ${percent.toFixed(2)}% | ${minimum}% | ${ok ? 'pass' : 'FAIL'} |`);
    }
  }
  const summary = ['## Overall coverage', '', '| Module | Counter | Covered | Minimum | Result |',
    '|---|---|---|---|---|', ...rows, ''].join('\n');
  return { passed, summary };
}

function main(modules) {
  // A missing report throws, so an absent module cannot pass silently.
  const reports = modules.map((module) => ({
    module,
    xml: fs.readFileSync(`${module}/target/site/jacoco/jacoco.xml`, 'utf8'),
  }));
  const { passed, summary } = evaluate(reports);
  console.log(summary);
  if (process.env.GITHUB_STEP_SUMMARY) {
    fs.appendFileSync(process.env.GITHUB_STEP_SUMMARY, `${summary}\n`);
  }
  if (!passed) {
    console.error('::error::Overall coverage is below the minimum. See the table above.');
    process.exitCode = 1;
  }
}

if (require.main === module) {
  main(process.argv.slice(2));
}

module.exports = { evaluate };
