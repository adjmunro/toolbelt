#!/usr/bin/env bash
# Writes down what the threads of a test run are doing after nine minutes. Gradle stops it after ten, and then nothing
# says where it hung. For CI, next to Gradle.
mkdir -p build/reports/hangs
while sleep 15; do
  for pid in $(pgrep -f 'Gradle Test Executor'); do
    dump=build/reports/hangs/$pid.txt
    age=$(ps -o etimes= -p "$pid") || continue
    if (( age > 540 )) && [[ ! -e $dump ]]; then jcmd "$pid" Thread.print -l > "$dump" 2>&1; fi
  done
done
