#!/bin/bash
# A phone's screens on m1 and a laptop's on m2, each reachable from here through a port of its own.
R=$(cd "$(dirname "$0")/.." && pwd); T=/root/t; export LC_ALL=C.UTF-8 JAVA_TOOL_OPTIONS=
pkill -f "[r]elay.py"; pkill -f "[o]wlshare-linux"; sleep .2
"$R/tests/net3.sh" up 3; for i in 1 2; do tc -n m$i qdisc replace dev wlan0 root tbf rate ${MBIT:-320}mbit burst 256k latency 50ms; done
rm -rf $T/lap $T/phone/OWLSHARE $T/phone/data; mkdir -p $T/lap
(ip netns exec m1 java -Dfile.encoding=UTF-8 -Dsun.jnu.encoding=UTF-8 -cp $R/build/core:$R/build/jvm Screen $T/phone "موبايل محمد" ${UI:-$R/ui} ${APK:-} > $T/screen.log 2>&1 &)
(OWL_WINDOWS=1 OWL_DRIVES="${DRIVES:-$T/phone/phone}" OWL_HOME=$T/lap OWL_NAME="لاب المكتب" OWL_PICK="$T/phone/phone/مشروع الفيلا" ip netns exec m2 $R/build/owlshare-linux > $T/lap.log 2>&1 &)
sleep 2.5; U=$(grep -oP 'SCREEN \K.*' $T/lap.log); P=$(echo $U | grep -oP '127.0.0.1:\K\d+')
pkill -f "[r]elay.py"; (python3 $R/tests/relay.py 8101 m1 8088 >/dev/null 2>&1 &); (python3 $R/tests/relay.py $P m2 $P > /dev/null 2>&1 &) ; I=$(grep -oP 'PICS .*:\K\d+' $T/lap.log); (python3 $R/tests/relay.py $I m2 $I > /dev/null 2>&1 &); (python3 $R/tests/relay.py 8103 m3 47800 10.7.0.1 >/dev/null 2>&1 &); sleep .4
echo "http://127.0.0.1:8101/ $U"
