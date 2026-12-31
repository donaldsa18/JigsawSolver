#!/usr/bin/env bash
set -euo pipefail

: "${PUSH_BRANCH:?A destination branch is required}"
: "${GITHUB_OUTPUT:?GitHub Actions output file is required}"
git check-ref-format "refs/heads/$PUSH_BRANCH"

mvn --batch-mode --no-transfer-progress spotless:apply spotless:check

changed_files=$(git diff --name-only -- '*.java')
if [[ -n "$changed_files" ]]; then
  git -c user.name='github-actions[bot]' \
    -c user.email='41898282+github-actions[bot]@users.noreply.github.com' \
    commit --only -m 'Apply Spotless formatting' \
    -m 'Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>' -- '*.java'
  git push origin "HEAD:refs/heads/$PUSH_BRANCH"
fi

sha=$(git rev-parse HEAD)
printf 'sha=%s\n' "$sha" >> "$GITHUB_OUTPUT"
