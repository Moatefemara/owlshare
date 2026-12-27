#!/bin/bash
# phones.sh APK OUT [second] : runs phone.mjs on the emulator that is up, starting a second one beside it if asked.
export LC_ALL=C.UTF-8; S=
if [ -n "$3" ]; then
  A=$(ls ~/.android/avd/*.ini | head -1 | xargs basename | sed 's/.ini//'); IMG=$(grep -oP 'image.sysdir.1=\K.*' ~/.android/avd/$A.avd/config.ini | sed 's|/$||; s|/|;|g')
  echo no | $ANDROID_HOME/cmdline-tools/latest/bin/avdmanager create avd -f -n two -k "$IMG" -d pixel_6; echo 'disk.dataPartition.size=6G' >> ~/.android/avd/two.avd/config.ini
  $ANDROID_HOME/emulator/emulator -avd two -port 5560 -no-window -gpu swiftshader_indirect -noaudio -no-boot-anim -cores 2 -memory 2560 > /tmp/two.log 2>&1 &
  for i in $(seq 120); do [ "$(adb -s emulator-5560 shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && S=emulator-5560 && break; sleep 3; done; echo "second: $S"; [ -n "$S" ] || { tail -15 /tmp/two.log; ls ~/.android/avd; }
fi
node tests/phone.mjs "$1" "$2" $S; R=$?
# Some emulators never finish closing; the run should not wait for them.
(sleep 20; pkill -9 -f qemu-system) > /dev/null 2>&1 &
exit $R
