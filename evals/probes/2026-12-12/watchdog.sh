#!/bin/bash
# unload only on a true hang: Ollama log silent > 8 min AND GPU idle in 5 samples
cd "/private/tmp/claude-503/s/821961615545/scratchpad/probe"; LOG=~/.ollama/logs/server.log
while true; do sleep 60
  [ -f watchdog.stop ] && exit 0
  age=$(( $(date +%s) - $(stat -f %m "$LOG") ))
  [ $age -gt 480 ] && [ -f current.model ] || continue
  busy=0; for i in 1 2 3 4 5; do u=$(ioreg -r -d 1 -c IOAccelerator | grep -o '"Device Utilization %"=[0-9]*' | head -1 | cut -d= -f2); [ "${u:-0}" -gt 20 ] && busy=1; sleep 2; done
  if [ $busy -eq 0 ]; then echo "WATCHDOG $(date +%T): log silent ${age}s and GPU idle, unloading $(cat current.model)" >> tools4.log; ollama stop "$(cat current.model)" >/dev/null 2>&1; touch "$LOG"; fi
done
