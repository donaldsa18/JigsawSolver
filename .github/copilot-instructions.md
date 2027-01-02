- Prefer to make changes in isolation, then make a report of what it did with pictures/data if applicable, and ask the user if they want to:
  1. Merge main into the branch locally, then merge the branch into main locally.
  2. Make a pull request with justification, data, attach before/after pictures in the description if relevant. Add "Fixes #" followed by the issue number if applicable so the PR is linked to the GitHub issue. Make the PR first, then merge main into the PR branch to fix any conflicts.
- Avoid being in a loop where you detect new changes from main, so you never create the PR and keep recompiling and gathering data. Make the PR first, then fix those merge conflicts, and push the updates.
- A pull request should include any data supporting the decisions made, pictures of the changes, etc. in the description.
- Run unit tests, linting, static analysis and review the results before merging changes back to main.
- Update the requirements document to reflect any new features added to the project.
- Document decisions and the reasoning behind them to maintain a clear project history, especially data backed decisions. Use the requirements and design document.
- When adding files, review that all of the namespace placements make sense. Ensure that nothing would be better organized differently.
- If you need to use a debugger, it does not work in a subagent. The debugging should be done in the main agent environment.
- Use TDD
- Update progress in the GitHub issue, add comments, change the status, etc.
- When optimizing against a sample scene or dataset, be sure to validate the changes against a wider dataset at the end to ensure general applicability. We don't want to optimize for a specific case at the expense of overall correctness.
- Avoid updating GitHub issues with comments about how you started working on something. Only comment when you've have results to share.
- Make GitHub issues as needed. Any PR should have a GitHub issue linked to it.
- Between small Java edits on Windows, prefer `.\validate.ps1 -Module solver-lib -Tests 'RelevantTest#method'` (or `solver-cli`) with combined related selectors. Quick mode keeps formatting, Error Prone and selected tests; report PMD/CPD, SpotBugs, coverage and packaging as deferred, not passed. Escalate to affected broader tests/full verification for cross-module, dependency, build/native or packaging changes, and run `.\validate.ps1 -Mode full` before merge. Do not repeat full verification after documentation-only edits.