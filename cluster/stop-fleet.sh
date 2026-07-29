#!/usr/bin/env bash
# Cleanly drains and stops the training fleet: drops a STOP file (islands finish their current
# game and exit; coordinator exits), then hard-kills anything still alive after a grace period.
set -u
ROOT="${TRIPLEA_CLAUDE_ROOT:-$HOME/triplea-claude}"
PIDFILE="$ROOT/fleet.pids"
GRACE="${GRACE:-40}"

echo "$(date '+%F %T') requesting fleet stop (STOP file)"
touch "$ROOT/STOP"

# give island loops a chance to exit between games
sleep "$GRACE"

# kill any running trainer JVMs and the loop/coordinator pids
pkill -f "claudetrainer.ClaudeTrainer" 2>/dev/null
if [ -f "$PIDFILE" ]; then
  while read -r p; do kill "$p" 2>/dev/null; done < "$PIDFILE"
  rm -f "$PIDFILE"
fi
echo "$(date '+%F %T') fleet stopped"
