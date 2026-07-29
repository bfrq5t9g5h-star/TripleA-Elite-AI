#!/usr/bin/env bash
# Launches the training fleet ACROSS the compute nodes (192.168.2.x), once student can SSH to them.
# Runs from acropolis. Each node runs K island loops that read the shared bundle over NFS
# (/data/swing_momentum/triplea-claude) and write their island data back to the same shared path,
# so the single coordinator on acropolis aggregates every island (local + all nodes) uniformly.
#
# Prereqs (the one thing that must be arranged out-of-band):
#   student's key ~/.ssh/triplea_fleet must be authorized for SSH_USER on the nodes, i.e. its .pub
#   is in  SSH_USER@node:~/.ssh/authorized_keys  (nodes mount the shared bundle already).
#
# Config via env:
#   HOSTFILE          list of node IPs, one per line (default /cluster/good_hosts)
#   SSH_USER          user to ssh into nodes as (default beowulf)
#   SSH_KEY           identity file (default ~/.ssh/triplea_fleet)
#   ISLANDS_PER_NODE  island loops per node (default 2; nodes have ~15 GB / 4-8 cores)
#   GAME_XMX MAX_ROUNDS MAX_MIN   passed through to each game
set -u

SHARED="${SHARED:-/cluster/triplea-claude}"   # nodes mount /cluster; acropolis is its NFS server
HOSTFILE="${HOSTFILE:-/cluster/good_hosts}"
SSH_USER="${SSH_USER:-beowulf}"
SSH_KEY="${SSH_KEY:-$HOME/.ssh/beowulf_rsa}"
ISLANDS_PER_NODE="${ISLANDS_PER_NODE:-2}"
export GAME_XMX="${GAME_XMX:-3g}"
export MAX_ROUNDS="${MAX_ROUNDS:-10}"
export MAX_MIN="${MAX_MIN:-15}"

SSH="ssh -o BatchMode=yes -o ConnectTimeout=8 -o StrictHostKeyChecking=accept-new -i $SSH_KEY"
NODELIST="$SHARED/fleet.nodes"
LOG="$SHARED/fleet-distributed.log"
log() { echo "$(date '+%F %T') [dist] $*" | tee -a "$LOG"; }

rm -f "$SHARED/STOP"
: > "$NODELIST"

[ -f "$HOSTFILE" ] || { log "FATAL: hostfile $HOSTFILE not found"; exit 1; }
[ -f "$SSH_KEY" ]  || { log "FATAL: ssh key $SSH_KEY not found (generate it / get it authorized)"; exit 1; }

log "starting distributed fleet: user=$SSH_USER key=$SSH_KEY perNode=$ISLANDS_PER_NODE shared=$SHARED"
# Read the hostfile into a list up front - iterating it via stdin would let the ssh calls below
# consume the remaining lines (the ssh commands use -n too, belt and suspenders).
mapfile -t HOSTS < <(grep -vE '^\s*(#|$)' "$HOSTFILE")
up=0; down=0
for host in "${HOSTS[@]}"; do
  if ! $SSH -n "$SSH_USER@$host" 'test -x '"$SHARED"'/jre/bin/java' 2>/dev/null; then
    log "node $host UNREACHABLE (no ssh, or shared mount missing) - skipping"
    down=$((down+1)); continue
  fi
  octet="${host##*.}"
  for k in $(seq 1 "$ISLANDS_PER_NODE"); do
    id="n${octet}-${k}"
    $SSH -n "$SSH_USER@$host" \
      "TRIPLEA_CLAUDE_ROOT='$SHARED' GAME_XMX='$GAME_XMX' MAX_ROUNDS='$MAX_ROUNDS' MAX_MIN='$MAX_MIN' \
       setsid bash '$SHARED/cluster/island-loop.sh' '$id' </dev/null >>'$SHARED/islands-launch.log' 2>&1 &" \
      2>/dev/null
    log "node $host: island $id launched"
  done
  echo "$host" >> "$NODELIST"
  up=$((up+1))
done

log "nodes up=$up down=$down, $((up*ISLANDS_PER_NODE)) islands total"

# one coordinator on acropolis over the shared root. Match the coordinator's own path, not the bare
# script name: a head-node fleet running out of a different root has its own coordinator, and a
# name-only match would see that one and silently leave THIS root with none (no champions, no
# migrations - the islands would run forever without ever cooperating).
export TRIPLEA_CLAUDE_ROOT="$SHARED"
if ! pgrep -f "$SHARED/cluster/coordinator.sh" >/dev/null 2>&1; then
  setsid bash "$SHARED/cluster/coordinator.sh" </dev/null >/dev/null 2>&1 &
  log "coordinator started over shared root"
else
  log "a coordinator for $SHARED is already running - leaving it"
fi
log "distributed fleet up. champions publish to $SHARED/best/"
