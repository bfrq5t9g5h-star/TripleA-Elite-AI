#!/usr/bin/env bash
# Stops the distributed fleet: drops the shared STOP file (islands finish their current game and
# exit), then hard-kills any lingering trainer JVMs on each node and the coordinator on acropolis.
set -u
SHARED="${SHARED:-/cluster/triplea-claude}"
SSH_USER="${SSH_USER:-beowulf}"
SSH_KEY="${SSH_KEY:-$HOME/.ssh/beowulf_rsa}"
NODELIST="$SHARED/fleet.nodes"
GRACE="${GRACE:-40}"
SSH="ssh -o BatchMode=yes -o ConnectTimeout=8 -i $SSH_KEY"

echo "$(date '+%F %T') requesting distributed fleet stop (shared STOP file)"
touch "$SHARED/STOP"
sleep "$GRACE"

if [ -f "$NODELIST" ]; then
  while read -r host; do
    [ -z "$host" ] && continue
    $SSH "$SSH_USER@$host" 'pkill -9 -f claudetrainer.ClaudeTrainer; pkill -9 -f island-loop.sh' 2>/dev/null \
      && echo "  stopped $host" || echo "  (could not reach $host to hard-stop)"
  done < "$NODELIST"
fi

pkill -f "coordinator.sh" 2>/dev/null
echo "$(date '+%F %T') distributed fleet stopped"
