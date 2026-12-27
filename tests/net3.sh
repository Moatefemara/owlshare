#!/bin/bash
# net3.sh up N : N machines (m1..mN) on one pretend Wi-Fi, 10.7.0.x ; net3.sh down
for n in $(ip netns list | grep -oP '^m\d+'); do ip netns pids $n | xargs -r kill 2>/dev/null; ip netns del $n; done; ip link del owlbr 2>/dev/null
for l in $(ip -o link | grep -oP "^\d+: \Kw\d+(?=@)"); do ip link del $l; done
[ "$1" = up ] || exit 0
ip link add owlbr type bridge; ip link set owlbr up
for i in $(seq $2); do ip netns add m$i; ip -n m$i link set lo up; ip link add w$i type veth peer name wlan0 netns m$i; ip link set w$i master owlbr up; ip -n m$i addr add 10.7.0.$i/24 brd + dev wlan0; ip -n m$i link set wlan0 up; done
