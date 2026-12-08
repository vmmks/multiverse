#!/usr/bin/env bash
# Pushes *.log files of the current job to branch ci-logs/<name> so they can be read without a token.
set -u
name="$1"; status="$2"
dir=$(mktemp -d)
cp ./*.log ./*.png "$dir"/ 2>/dev/null || true
echo "status=$status run=$GITHUB_RUN_ID sha=$GITHUB_SHA" > "$dir/STATUS"
cd "$dir" && git init -q && git checkout -q -b logs && git add -A \
  && git -c user.name=ci -c user.email=ci@users.noreply.github.com commit -qm "logs $GITHUB_RUN_ID $status" \
  && git push -qf "https://x-access-token:${GH_TOKEN}@github.com/${GITHUB_REPOSITORY}.git" "logs:refs/heads/ci-logs/$name" || true
