#!/bin/bash
# motion.sh NEW OLD OUT : runs motion.mjs on the emulator that is up.
export LC_ALL=C.UTF-8; mkdir -p "$3"; node tests/motion.mjs "$1" "$2" "$3" 2>&1 | tee "$3/run.txt"; R=${PIPESTATUS[0]}
pkill -9 -f owlshare-linux
setsid nohup sh -c 'sleep 20; pkill -9 -f qemu-system' > /dev/null 2>&1 &
exit $R
