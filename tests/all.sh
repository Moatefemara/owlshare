#!/bin/bash
# all.sh "java go" "go java" ... : every test for these pairs, four at a time
L=$(mktemp -d); T=$(grep -oP '^def t_\K\w+' "$(dirname "$0")/suite.py" | grep -v twice)
[ $# = 0 ] && set -- "java java" "go go" "java go" "go java"
for c in "$@"; do for t in ${ONLY:-$T}; do echo "$c $t"; done; done | xargs -P 4 -L 1 sh -c 'timeout 150 python3 '"$(dirname "$0")"'/suite.py $0 $1 $2 > '$L'/$0-$1-$2 2>&1 || true'
cat $L/* | grep -E '^(ok|FAIL)|Error' ; echo "$(cat $L/* | grep -c '^ok') good, $(cat $L/* | grep -c '^FAIL') bad"; B=$(cat $L/* | grep -cE "^FAIL|Traceback"); [ $B = 0 ] || tail -n 25 $(grep -lE "^FAIL|Traceback" $L/*); rm -r $L; [ $B = 0 ]
