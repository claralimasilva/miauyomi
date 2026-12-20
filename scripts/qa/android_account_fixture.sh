#!/usr/bin/env bash
set -euo pipefail
adb install account-fixture/app.apk
adb install account-fixture/test.apk
component="$(adb shell pm list instrumentation | tr -d '\r' | sed -nE 's/^instrumentation:([^ ]+) \(target=app\.clarals\.mangaswipe\.dev\)$/\1/p')"
test -n "$component"
adb logcat -b crash -c
if ! adb shell am instrument -w -r -e class eu.kanade.tachiyomi.data.miau.MiauAccountAndroidTest "$component" \
  | tee /tmp/miauyomi-account-fixture.log \
  || ! grep -Fq 'OK (1 test)' /tmp/miauyomi-account-fixture.log; then
  # This runner contains only synthetic fixture APKs and has no credentials.
  adb logcat -d -b crash -v brief | tee -a /tmp/miauyomi-account-fixture.log || true
  exit 1
fi
