#!/usr/bin/env bash
# Starts the parallel training fleet on this host: N island loops + 1 coordinator, all detached.
# Sized for the acropolis head node (8 cores / 31 GB) by default; override with env vars.
#
#   ISLANDS   number of concurrent self-play islands (default 6)
#   GAME_XMX  heap per game JVM (default 3g)
#   MAX_ROUNDS / MAX_MIN   per-game caps
#
# Idempotent-ish: refuses to start if a fleet is already running (pid file present & alive).
set -u

ROOT="${TRIPLEA_CLAUDE_ROOT:-$HOME/triplea-claude}"
export TRIPLEA_CLAUDE_ROOT="$ROOT"
CLUSTER="$ROOT/cluster"
ISLANDS="${ISLANDS:-6}"
PIDFILE="$ROOT/fleet.pids"
LOG="$ROOT/fleet.log"

log() { echo "$(date '+%F %T') [fleet] $*" | tee -a "$LOG"; }

rm -f "$ROOT/STOP"

if [ -f "$PIDFILE" ] && xargs -a "$PIDFILE" -r -I{} sh -c 'kill -0 {} 2>/dev/null && echo alive' | grep -q alive; then
  log "a fleet appears to already be running (see $PIDFILE). Run stop-fleet.sh first."
  exit 1
fi
: > "$PIDFILE"

# seed islands from the shared best/ or the operator-provided seed weights, if present
mkdir -p "$ROOT/islands" "$ROOT/best"
SEED_DIR=""
if ls "$ROOT/best/"weights-*.properties >/dev/null 2>&1; then SEED_DIR="$ROOT/best"
elif ls "$ROOT/seed/"weights-*.properties >/dev/null 2>&1; then SEED_DIR="$ROOT/seed"; fi

for i in $(seq 1 "$ISLANDS"); do
  id=$(printf "%02d" "$i")
  mkdir -p "$ROOT/islands/$id"
  if [ -n "$SEED_DIR" ] && ! ls "$ROOT/islands/$id/"weights-*.properties >/dev/null 2>&1; then
    cp -f "$SEED_DIR/"weights-*.properties "$ROOT/islands/$id/" 2>/dev/null || true
    log "island $id seeded from $SEED_DIR"
  fi
  nohup bash "$CLUSTER/island-loop.sh" "$id" >/dev/null 2>&1 &
  echo $! >> "$PIDFILE"
  log "island $id started (pid $!)"
done

nohup bash "$CLUSTER/coordinator.sh" >/dev/null 2>&1 &
echo $! >> "$PIDFILE"
log "coordinator started (pid $!)"

log "fleet up: $ISLANDS islands + coordinator. pids in $PIDFILE"
