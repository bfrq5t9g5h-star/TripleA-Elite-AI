#!/usr/bin/env bash
# Island-model coordinator. Periodically:
#   1. For each power, find the champion island = highest fitness.ema among islands with
#      enough games, and publish its weights file to $ROOT/best/ (atomic rename).
#   2. Elitist migration: islands whose ema lags the champion by more than MIGRATE_GAP have
#      their weights for that power replaced by the champion's, so they resume exploring around
#      the best-known policy instead of a dead end. Weights are swapped between games (each game
#      is a fresh JVM that loads at start), so an atomic rename is race-free.
#
# This is what makes N parallel self-play islands cooperate without any shared-file contention:
# each island owns its files; the coordinator only reads them and occasionally overwrites a
# laggard's file atomically.
set -u

ROOT="${TRIPLEA_CLAUDE_ROOT:-$HOME/triplea-claude}"
ISLANDS_DIR="$ROOT/islands"
BEST_DIR="$ROOT/best"
LOG="$ROOT/coordinator.log"
PERIOD="${COORD_PERIOD:-600}"       # seconds between passes
MIN_GAMES="${COORD_MIN_GAMES:-6}"   # ignore islands with fewer games for a power
MIGRATE_GAP="${COORD_MIGRATE_GAP:-0.03}"  # ema gap that triggers migration; scaled to end-game fitness (~0.45-0.53)

umask 000   # shared filesystem across student (acropolis) + beowulf (nodes)
mkdir -p "$BEST_DIR"
log() { echo "$(date '+%F %T') [coord] $*" >> "$LOG"; }

prop() {  # prop <file> <key>  -> value or empty
  grep -m1 "^$2=" "$1" 2>/dev/null | cut -d'=' -f2-
}

powers_seen() {
  find "$ISLANDS_DIR" -maxdepth 2 -name 'weights-*.properties' 2>/dev/null \
    | sed -E 's#.*/weights-(.*)\.properties#\1#' | sort -u
}

log "coordinator starting: root=$ROOT period=${PERIOD}s minGames=$MIN_GAMES migrateGap=$MIGRATE_GAP"

while true; do
  [ -f "$ROOT/STOP" ] && { log "STOP file present - coordinator exiting"; exit 0; }

  for POWER in $(powers_seen); do
    champ_file=""; champ_ema="-1e9"; champ_island=""
    # find champion
    for wf in "$ISLANDS_DIR"/*/"weights-$POWER.properties"; do
      [ -f "$wf" ] || continue
      games=$(prop "$wf" "games"); games=${games:-0}
      ema=$(prop "$wf" "fitness.ema"); ema=${ema:-0}
      init=$(prop "$wf" "fitness.emaInit")
      [ "$init" = "true" ] || continue
      [ "$games" -lt "$MIN_GAMES" ] 2>/dev/null && continue
      if awk "BEGIN{exit !($ema > $champ_ema)}"; then
        champ_ema="$ema"; champ_file="$wf"; champ_island=$(basename "$(dirname "$wf")")
      fi
    done
    [ -z "$champ_file" ] && continue

    # publish champion to best/
    cp -f "$champ_file" "$BEST_DIR/.tmp-$POWER" && mv -f "$BEST_DIR/.tmp-$POWER" "$BEST_DIR/weights-$POWER.properties"
    log "power=$POWER champion=$champ_island ema=$champ_ema published"

    # elitist migration to laggards. We do NOT overwrite the island's weights file directly (a
    # game in progress would clobber it on its end-of-game save). Instead we drop the champion into
    # the island's migration inbox; island-loop.sh applies it in the gap between games (race-free).
    for wf in "$ISLANDS_DIR"/*/"weights-$POWER.properties"; do
      [ -f "$wf" ] || continue
      [ "$wf" = "$champ_file" ] && continue
      idir=$(dirname "$wf")
      isl=$(basename "$idir")
      ema=$(prop "$wf" "fitness.ema"); ema=${ema:-0}
      init=$(prop "$wf" "fitness.emaInit")
      games=$(prop "$wf" "games"); games=${games:-0}
      [ "$init" = "true" ] || continue
      [ "$games" -lt "$MIN_GAMES" ] 2>/dev/null && continue
      if awk "BEGIN{exit !($champ_ema - $ema > $MIGRATE_GAP)}"; then
        mkdir -p "$idir/.migrate"
        # Migrate only the POLICY (base.*/delta.* lines) from the champion; keep the recipient's
        # own games/ema/batch bookkeeping so exploration annealing and batch state stay per-island.
        awk -F= '
          FNR==NR { if ($1 ~ /^(base|delta)\./) champ[$1]=$0; next }
          { if ($1 ~ /^(base|delta)\./ && ($1 in champ)) print champ[$1]; else print }
        ' "$champ_file" "$wf" > "$idir/.migrate/.tmp-$POWER" \
          && mv -f "$idir/.migrate/.tmp-$POWER" "$idir/.migrate/weights-$POWER.properties"
        log "power=$POWER queue-migrate(policy) $champ_island -> $isl (ema $ema -> $champ_ema)"
      fi
    done
  done

  sleep "$PERIOD"
done
