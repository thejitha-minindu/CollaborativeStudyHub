#!/usr/bin/env bash
# Runs the server-hosting test suites inside a throwaway workspace (build/test-workspace)
# so they never add test rooms, messages or uploads to your real data/ and shared_storage/.
# Close any running StudyHub host first: the tests need ports 9000, 9005, 9443, 9876, 9877.
set -e
cd -- "$(dirname -- "$0")"

bash build.sh

CLASSES="$(pwd)/out"
WORKSPACE="$(pwd)/build/test-workspace"
rm -rf -- "$WORKSPACE"
mkdir -p -- "$WORKSPACE/build"
cd -- "$WORKSPACE"

echo
echo "=== Discovery grouping tests (offline) ==="
java -cp "$CLASSES" com.studyhub.test.DiscoveryGroupingTest
echo
echo "=== Integration tests (workspace: build/test-workspace) ==="
java -cp "$CLASSES" com.studyhub.test.VerifyIntegrationTest
echo
echo "=== Host lifecycle tests ==="
java -cp "$CLASSES" com.studyhub.test.ServerLifecycleTest

echo
echo "[TESTS PASSED] Your real data/ and shared_storage/ were not touched."
