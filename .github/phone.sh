#!/bin/bash
# Runs on GitHub, with an emulator that is on: the checks in phone/, and then the pictures of what failed
adb shell settings put global hide_error_dialogs 1
./gradlew :phone:connectedTriedAndroidTest --no-daemon
result=$?
mkdir -p phone/build/reports
adb pull /data/local/tmp/pictures phone/build/reports/pictures || true
if [ $result != 0 ]; then
  adb logcat -d -v time "*:W" > phone/build/reports/log.txt
fi
exit $result
