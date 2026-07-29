#!/usr/bin/env bash
# Mac <- cluster sync, meant to run every few minutes (launchd/cron) or on demand.
#   - Regenerates the training dashboard from the distributed fleet's data and pulls it down.
#   - Pulls the cluster's champion weights so the AI you play against locally is the newest policy.
# Training now runs on the shared cluster path /cluster/triplea-claude (the distributed node fleet);
# the cluster is the source of truth for weights.
set -u
REMOTE="${REMOTE:-acropolis}"
CROOT="${CROOT:-/cluster/triplea-claude}"     # shared training root on the cluster
LOCAL="$HOME/triplea-claude-ai"
LOG="$LOCAL/sync.log"
log() { echo "$(date '+%F %T') [sync] $*" >> "$LOG"; }

# Refresh the dashboard on the cluster from the live fleet data, then pull it down.
if ssh -o BatchMode=yes -o ConnectTimeout=10 "$REMOTE" \
     "TRIPLEA_CLAUDE_ROOT='$CROOT' python3 '$CROOT/cluster/aggregate-stats.py' 2>/dev/null | python3 '$CROOT/cluster/build-dashboard.py' /dev/stdin > '$CROOT/dashboard-cluster.html' 2>/dev/null" 2>>"$LOG"; then
  rsync -az "$REMOTE:$CROOT/dashboard-cluster.html" "$LOCAL/dashboard-cluster.html" 2>>"$LOG" && log "refreshed dashboard"
fi

# Pull champion weights (atomic-ish: rsync to temp then move each).
TMP="$LOCAL/.best-pull"
rm -rf "$TMP"; mkdir -p "$TMP"
if rsync -az "$REMOTE:$CROOT/best/"weights-*.properties "$TMP/" 2>>"$LOG"; then
  n=0
  for f in "$TMP/"weights-*.properties; do
    [ -f "$f" ] || continue
    mv -f "$f" "$LOCAL/$(basename "$f")"
    n=$((n+1))
  done
  log "pulled $n champion weight files"
else
  log "pull failed (no champions yet or cluster unreachable)"
fi
rm -rf "$TMP"
