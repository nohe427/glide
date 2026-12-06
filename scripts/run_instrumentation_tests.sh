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

export ORG_GRADLE_JVMARGS="${ORG_GRADLE_JVMARGS:--Xmx2560M -XX:MaxMetaspaceSize=768M}"
FTL_GCP_PROJECT="${FTL_GCP_PROJECT:-android-glide}"

./gradlew \
  :instrumentation:assembleDebug \
  :instrumentation:assembleDebugAndroidTest \
  :integration:compose:assembleDebugAndroidTest \
  --parallel

instrumentation_apk_dir="instrumentation/build/outputs/apk"
compose_apk_dir="integration/compose/build/outputs/apk"

gcloud firebase test android run \
  --type instrumentation \
  --app "${instrumentation_apk_dir}/debug/instrumentation-debug.apk" \
  --test "${instrumentation_apk_dir}/androidTest/debug/instrumentation-debug-androidTest.apk" \
  --device model=Pixel2.arm,version=26,locale=en,orientation=portrait \
  --device model=MediumPhone.arm,version=34,locale=en,orientation=portrait \
  --environment-variables glide_fail_on_missing_golden=true \
  --project "${FTL_GCP_PROJECT}" \
  --no-auto-google-login

gcloud firebase test android run \
  --type instrumentation \
  --app "${instrumentation_apk_dir}/debug/instrumentation-debug.apk" \
  --test "${compose_apk_dir}/androidTest/debug/compose-debug-androidTest.apk" \
  --device model=Pixel2.arm,version=26,locale=en,orientation=portrait \
  --device model=MediumPhone.arm,version=34,locale=en,orientation=portrait \
  --project "${FTL_GCP_PROJECT}" \
  --no-auto-google-login
