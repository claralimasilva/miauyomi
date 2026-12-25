#!/usr/bin/env bash
set -euo pipefail
adb install account-fixture/app.apk
adb install account-fixture/test.apk
component="$(adb shell pm list instrumentation | tr -d '\r' | sed -nE 's/^instrumentation:([^ ]+) \(target=app\.clarals\.mangaswipe\.dev\)$/\1/p')"
test -n "$component"
run_fixture() {
  local test_class="$1"
  local test_count="$2"
  adb logcat -b crash -c
  if ! adb shell am instrument -w -r -e class "eu.kanade.tachiyomi.data.miau.$test_class" "$component" \
    | tee /tmp/miauyomi-account-fixture.log \
    || ! grep -Eq "^OK \(${test_count} tests?\)" /tmp/miauyomi-account-fixture.log; then
    # This runner contains only synthetic fixture APKs and has no credentials.
    adb logcat -d -b crash -v brief | tee -a /tmp/miauyomi-account-fixture.log || true
    return 1
  fi
}

run_fixture MiauAccountAndroidTest 1
run_fixture MiauyomiLargeRestoreAndroidTest 4
