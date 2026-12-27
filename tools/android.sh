#!/bin/bash
# Builds build/OWLSHARE-unsigned.apk with nothing but Android's SDK (ANDROID_HOME) and a JDK.
# android.sh [EXE] : the laptop program to carry inside, so that a phone can hand it to a laptop.
set -e; cd "$(dirname "$0")/.."; R=$PWD; W=$R/build/apk; rm -rf $W; mkdir -p $W/{gen,cls,assets/ui}
V=$(cat VERSION); CODE=$(cat VERSION_CODE)
cp ui/* $W/assets/ui/
if [ -n "$1" ]; then cp "$1" $W/assets/laptop.bin; stat -c %s "$1" > $W/assets/laptop.size; else echo 0 > $W/assets/laptop.size; : > $W/assets/laptop.bin; fi
BT=$(ls -d $ANDROID_HOME/build-tools/* | sort -V | tail -1); FW=$(ls -d $ANDROID_HOME/platforms/android-3[56]/android.jar | sort -V | tail -1); AAPT=$BT/aapt2
$AAPT compile --dir android/res -o $W/res.zip
$AAPT link -I $FW --manifest android/AndroidManifest.xml --min-sdk-version 26 --target-sdk-version 35 --version-code $CODE --version-name $V --replace-version -A $W/assets --java $W/gen -o $W/base.apk $W/res.zip
javac -nowarn -Xlint:-options -encoding UTF-8 -source 8 -target 8 -bootclasspath $FW -d $W/cls $(find core/src android/src $W/gen -name '*.java') 2>&1 | grep -v "^Note:\|JAVA_TOOL" || true
[ -f $W/cls/com/owlshare/app/Main.class ]
$BT/d8 --release --min-api 26 --lib $FW --output $W $(find $W/cls -name '*.class')
[ -s $W/classes.dex ]; cp $W/base.apk $W/u.apk; (cd $W; zip -qj u.apk classes.dex)
$BT/zipalign -f -p 4 $W/u.apk build/OWLSHARE-unsigned.apk; ls -l build/OWLSHARE-unsigned.apk
