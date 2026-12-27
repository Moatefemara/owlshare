#!/bin/bash
# Pictures, films and a sound made on the spot for the pretend phone.
mkdir -p "$1"; cd "$1"
for i in $(seq 9); do convert -size 1200x900 -seed $((i * 7)) plasma:grey$((i * 6 + 10))-grey$((i * 5 + 45)) -blur 0x4 -draw "fill grey$((i * 4 + 8)) rectangle $((i * 60)),$((520 - i * 30)) $((i * 60 + 340)),900" -fill grey92 -draw "circle $((980 - i * 50)),180 $((1030 - i * 50)),180" -colorspace Gray IMG_2026120$i.jpg; done
for i in 1 2; do ffmpeg -loglevel error -y -f lavfi -i "testsrc2=s=1280x720:d=$((i * 4)),hue=s=0" -pix_fmt yuv420p "VID_2026121$i.mp4"; done
ffmpeg -loglevel error -y -f lavfi -i "sine=d=5" "تسجيل الموقع.m4a"; ls
