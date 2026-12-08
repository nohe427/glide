#!/usr/bin/env bash
# Runs instrumentation tests on Firebase Test Lab (minSdk=23+ matrix).
#
# Usage:
#   ./scripts/run_instrumentation_tests.sh
#
# Optional environment variables:
#   FTL_GCP_PROJECT   GCP project ID (default: android-glide)
#   ORG_GRADLE_JVMARGS Bounded JVM args for Gradle (default: -Xmx2560M -XX:MaxMetaspaceSize=768M)

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
cd "${REPO_ROOT}"

export ORG_GRADLE_JVMARGS="${ORG_GRADLE_JVMARGS:--Xmx2560M -XX:MaxMetaspaceSize=768M}"
FTL_GCP_PROJECT="${FTL_GCP_PROJECT:-android-glide}"

if [[ ! -x "./gradlew" ]]; then
  echo "Missing executable ./gradlew in ${REPO_ROOT}." >&2
  exit 1
fi

./gradlew \
  :instrumentation:assembleDebug \
  :instrumentation:assembleDebugAndroidTest \
  :integration:compose:assembleDebugAndroidTest \
  :glide-compose:assembleAndroidDeviceTest \
  --parallel

instrumentation_app_apk="instrumentation/build/outputs/apk/debug/instrumentation-debug.apk"
instrumentation_test_apk="instrumentation/build/outputs/apk/androidTest/debug/instrumentation-debug-androidTest.apk"
compose_test_apk="integration/compose/build/outputs/apk/androidTest/debug/compose-debug-androidTest.apk"
glide_compose_test_apk="glide-compose/build/outputs/apk/androidTest/glide-compose-androidTest.apk"

for apk_path in \
  "${instrumentation_app_apk}" \
  "${instrumentation_test_apk}" \
  "${compose_test_apk}" \
  "${glide_compose_test_apk}"; do
  if [[ ! -f "${apk_path}" ]]; then
    echo "Expected APK not found: ${apk_path}" >&2
    exit 1
  fi
done

if ! command -v gcloud >/dev/null 2>&1; then
  echo "gcloud CLI not found in PATH." >&2
  exit 1
fi

run_ftl_instrumentation() {
  local app_apk="$1"
  local test_apk="$2"
  local env_vars="${3:-}"
  local -a cmd=(
    gcloud firebase test android run
    --type instrumentation
    --app "${app_apk}"
    --test "${test_apk}"
    --device model=Pixel2.arm,version=26,locale=en,orientation=portrait
    --device model=MediumPhone.arm,version=34,locale=en,orientation=portrait
    --project "${FTL_GCP_PROJECT}"
    --no-auto-google-login
  )
  if [[ -n "${env_vars}" ]]; then
    cmd+=(--environment-variables "${env_vars}")
  fi
  "${cmd[@]}"
}

run_ftl_instrumentation \
  "${instrumentation_app_apk}" \
  "${instrumentation_test_apk}" \
  "glide_fail_on_missing_golden=true"

run_ftl_instrumentation \
  "${instrumentation_app_apk}" \
  "${compose_test_apk}"

run_ftl_instrumentation \
  "${instrumentation_app_apk}" \
  "${glide_compose_test_apk}"
