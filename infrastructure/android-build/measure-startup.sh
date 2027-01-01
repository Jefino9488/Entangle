#!/usr/bin/env bash
# Measures cold-start time and post-start memory of the debug app on the
# attached device/emulator. Read-only with respect to app data (force-stop).
#
# Usage:
#   RUNS=5 ANDROID_SERIAL=emulator-5554 infrastructure/android-build/measure-startup.sh
#
# Record the output in docs/build-results.md when comparing changes.
set -euo pipefail

serial="${ANDROID_SERIAL:-}"
runs="${RUNS:-5}"
package="${PACKAGE:-dev.entangle.app}"
component="${COMPONENT:-$package/.MainActivity}"
settle_seconds="${SETTLE_SECONDS:-3}"

adb_cmd=(adb)
if [[ -n "$serial" ]]; then adb_cmd+=(-s "$serial"); fi

times=$(mktemp)
pss=$(mktemp)
trap 'rm -f "$times" "$pss"' EXIT

for _ in $(seq 1 "$runs"); do
  "${adb_cmd[@]}" shell am force-stop "$package" >/dev/null
  sleep 1
  "${adb_cmd[@]}" shell am start -W -n "$component" | awk -F': ' '/TotalTime/ {print $2}' >> "$times"
  sleep "$settle_seconds"
  "${adb_cmd[@]}" shell dumpsys meminfo "$package" | awk '/TOTAL PSS/ {print $3}' >> "$pss"
done

sort -n "$times" | awk '{a[NR]=$1} END {printf "cold_start_ms: n=%d min=%d median=%d max=%d\n", NR, a[1], a[int((NR+1)/2)], a[NR]}'
sort -n "$pss" | awk '{a[NR]=$1} END {printf "post_start_pss_kb: n=%d min=%d median=%d max=%d\n", NR, a[1], a[int((NR+1)/2)], a[NR]}'
