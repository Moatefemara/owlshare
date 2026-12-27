#!/bin/bash
# net.sh up: two machines ("na" and "nb") as network namespaces, joined by the roads named as arguments (eth0 wlan0 p2p0 usb0 ...)
# net.sh down
if [ "$1" = down ]; then for n in na nb; do ip netns pids $n 2>/dev/null | xargs -r kill 2>/dev/null; ip netns del $n 2>/dev/null; done; exit 0; fi
shift; $0 down
for n in na nb; do ip netns add $n; ip -n $n link set lo up; done
i=1; for r in "$@"; do
  ip link add va$i type veth peer name vb$i
  ip link set va$i netns na; ip link set vb$i netns nb
  ip -n na link set va$i name $r; ip -n nb link set vb$i name $r
  ip -n na addr add 10.9.$i.1/24 brd + dev $r; ip -n nb addr add 10.9.$i.2/24 brd + dev $r
  ip -n na link set $r up; ip -n nb link set $r up; i=$((i+1))
done
