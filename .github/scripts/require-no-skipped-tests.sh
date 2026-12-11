#!/usr/bin/env bash
# The database tests skip themselves when Docker is unavailable and the build still "succeeds".
# On the build server that would be a false green tick, so any skipped test is a failure there.
set -euo pipefail

mapfile -t reports < <(find . -path '*/target/surefire-reports/TEST-*.xml')

if [ "${#reports[@]}" -eq 0 ]; then
  echo "No test reports found: did the tests run?"
  exit 1
fi

if skipped=$(grep -lE '<testsuite [^>]*skipped="[1-9]' "${reports[@]}"); then
  echo "Skipped tests found in:"
  echo "$skipped"
  exit 1
fi

echo "${#reports[@]} test classes ran, none skipped."
