#!/bin/bash
# phones.sh APK OUT [second] : runs phone.mjs on the emulator that is up, starting a second one beside it if asked.
export LC_ALL=C.UTF-8; S=
if [ -n "$3" ]; then
  V=${ANDROID_AVD_HOME:-$HOME/.android/avd}; A=$(ls $V/*.ini | head -1 | xargs basename | sed 's/.ini//'); mkdir -p $V/two.avd
  sed "s|$A\.avd|two.avd|" $V/$A.ini > $V/two.ini; sed "s/^\(AvdId\|avd.ini.displayname\)=.*/\1=two/" $V/$A.avd/config.ini > $V/two.avd/config.ini; cat $V/two.ini
  $ANDROID_HOME/emulator/emulator -avd two -port 5560 -no-window -gpu swiftshader_indirect -noaudio -no-boot-anim -no-snapshot -no-metrics -cores 2 -memory 2560 > /tmp/two.log 2>&1 &
  for i in $(seq 120); do [ "$(adb -s emulator-5560 shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && S=emulator-5560 && break; sleep 3; done; echo "second: $S"; [ -n "$S" ] || { tail -15 /tmp/two.log; ls $V; }
fi
node tests/phone.mjs "$1" "$2" $S; R=$?
# Some emulators never finish closing; the run should not wait for them.
pkill -9 -f owlshare-linux
setsid nohup sh -c 'sleep 20; pkill -9 -f qemu-system' > /dev/null 2>&1 &
exit $R
