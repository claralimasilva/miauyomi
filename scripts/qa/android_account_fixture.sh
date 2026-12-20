#!/usr/bin/env bash
set -euo pipefail
adb install account-fixture/app.apk
adb install account-fixture/test.apk
component="$(adb shell pm list instrumentation | tr -d '\r' | sed -nE 's/^instrumentation:([^ ]+) \(target=app\.clarals\.mangaswipe\.dev\)$/\1/p')"
test -n "$component"
adb shell am instrument -w -r -e class eu.kanade.tachiyomi.data.miau.MiauAccountAndroidTest "$component" | tee /tmp/miauyomi-account-fixture.log
grep -F 'OK (1 test)' /tmp/miauyomi-account-fixture.log
