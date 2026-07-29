#!/usr/bin/env bash
# Deploys the turn-level Claude trainer to the acropolis head node over the existing ssh config.
# Run from the Mac. Idempotent: rsync only ships changed files.
#
#   REMOTE   ssh host alias (default: acropolis)
#   RROOT    remote root dir (default: ~/triplea-claude)
set -euo pipefail

REMOTE="${REMOTE:-acropolis}"
RROOT="${RROOT:-triplea-claude}"           # relative to remote $HOME
LOCAL_REPO="$HOME/triplea-claude-ai"
JAR="${JAR:-$1}"                            # pass the patched jar path as arg 1
MAP_SRC="${MAP_SRC:-$HOME/triplea/downloadedMaps/world_war_ii_global}"

echo ">> ensuring remote dirs"
ssh "$REMOTE" "mkdir -p $RROOT/trainer/classes $RROOT/maps $RROOT/cluster $RROOT/seed"

echo ">> shipping patched jar ($(du -h "$JAR" | cut -f1))"
rsync -az "$JAR" "$REMOTE:$RROOT/game-headed-claude.jar"

echo ">> shipping trainer classes + logback"
rsync -az "$LOCAL_REPO/trainer/classes/" "$REMOTE:$RROOT/trainer/classes/"
rsync -az "$LOCAL_REPO/trainer/trainer-logback.xml" "$REMOTE:$RROOT/trainer/trainer-logback.xml"

echo ">> shipping map (~41MB)"
rsync -az "$MAP_SRC" "$REMOTE:$RROOT/maps/"

echo ">> shipping cluster scripts"
rsync -az "$LOCAL_REPO/cluster/" "$REMOTE:$RROOT/cluster/"
ssh "$REMOTE" "chmod +x $RROOT/cluster/*.sh"

echo ">> seeding current learned weights"
if ls "$LOCAL_REPO"/weights-*.properties >/dev/null 2>&1; then
  rsync -az "$LOCAL_REPO"/weights-*.properties "$REMOTE:$RROOT/seed/"
fi

echo ">> verifying remote java + jar"
ssh "$REMOTE" "$RROOT/jre/bin/java -version 2>&1 | head -1; ls -la $RROOT/game-headed-claude.jar"
echo ">> deploy complete. Start training with:  ssh $REMOTE 'ISLANDS=6 bash $RROOT/cluster/run-fleet.sh'"
