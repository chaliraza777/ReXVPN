#!/bin/sh
# The VayDNS client sends at most 128 packets ahead (an upload must not push the ping to seconds), but takes 512 as before:
# with 128 in both directions a line that loses 1 to 3 % of its packets gives only half the download. Usage: vay_window.sh <source dir>
set -e
f="$1/client/client.go"
sed -i 's/conn.SetWindowSize(t.effectiveKCPWindowSize(), t.effectiveKCPWindowSize())/conn.SetWindowSize(min(128, t.effectiveKCPWindowSize()), t.effectiveKCPWindowSize())/' "$f"
[ "$(grep -c 'SetWindowSize(min(128, ' "$f")" = 2 ]
