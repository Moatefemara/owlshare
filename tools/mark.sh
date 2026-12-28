#!/bin/bash
# Draws every form of the mark again: design/mark.py writes the vectors, this turns them into the pictures the screens and Windows use.
# Needs a Chromium at $CHROME (any recent one).
set -e; cd "$(dirname "$0")/.."; python3 -B design/mark.py; C=${CHROME:-chromium}
shot() { printf '<body style="margin:0"><img src="file://%s" width=%s height=%s style="display:block">' "$PWD/$1" $3 $3 > /tmp/mark.html; "$C" --headless --no-sandbox --hide-scrollbars --allow-file-access-from-files --default-background-color=00000000 --window-size=$3,$3 --screenshot="$PWD/$2" file:///tmp/mark.html 2> /dev/null; }
for n in iris blades; do shot design/live/$n.svg ui/$n.png 560; done; shot design/live/pupil.svg ui/pupil.png 160; shot design/live/owl.svg ui/owl.png 480
shot design/owlshare_icon.svg design/icon-1024.png 1024; shot design/owlshare_icon.svg design/icon-512.png 512; shot design/owlshare_icon.svg desktop/winres/icon256.png 256
for s in 128 64 48; do shot design/icon_small.svg desktop/winres/icon$s.png $s; done; shot design/icon_tiny.svg desktop/winres/icon32.png 32; for s in 24 20 16; do shot design/icon_micro.svg desktop/winres/icon$s.png $s; done
