#!/usr/bin/env bash
# Fails when any surefire/failsafe report records a skipped test, or when no tests ran at all.
set -euo pipefail

shopt -s nullglob
build_dir="${BUILD_DIR:-target}"
reports=("$build_dir"/surefire-reports/TEST-*.xml "$build_dir"/failsafe-reports/TEST-*.xml)

if [ "${#reports[@]}" -eq 0 ]; then
  echo "::error::No surefire/failsafe XML reports found - no tests were run"
  exit 1
fi

total=0
skipped=0
for f in "${reports[@]}"; do
  # The root <testsuite ...> element carries tests="N" skipped="M".
  header=$(grep -m1 -o '<testsuite [^>]*>' "$f")
  t=$(sed -n 's/.* tests="\([0-9]*\)".*/\1/p' <<<"$header")
  s=$(sed -n 's/.* skipped="\([0-9]*\)".*/\1/p' <<<"$header")
  total=$((total + ${t:-0}))
  skipped=$((skipped + ${s:-0}))
  if [ "${s:-0}" -gt 0 ]; then
    echo "::error::$f has $s skipped test(s)"
  fi
done

echo "Tests run: $total, skipped: $skipped"
if [ "$total" -eq 0 ]; then
  echo "::error::Test count is 0"
  exit 1
fi
if [ "$skipped" -gt 0 ]; then
  exit 1
fi
