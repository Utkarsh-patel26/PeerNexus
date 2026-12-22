#!/usr/bin/env bash
# From the repo root run sudo bash scripts/bench/storage_fault_linux.sh [jar].
# A root launcher without sudo must provide the unprivileged uid and gid after the jar.
set -euo pipefail
uid=${2:-${SUDO_UID:-}}
gid=${3:-${SUDO_GID:-}}
if [[ $EUID != 0 || ! $uid =~ ^[1-9][0-9]*$ || ! $gid =~ ^[1-9][0-9]*$ ]]; then
  echo "Namespace setup needs root and the test needs a non-root uid and gid" >&2
  exit 2
fi
exec unshare --mount --net --propagation private --fork bash -eu -c '
  scratch=$(mktemp -d)
  trap "umount $scratch && rmdir $scratch" EXIT
  mount -t tmpfs -o size=40M,mode=1777,nosuid,nodev,noexec tmpfs "$scratch"
  ip link set lo up
  setpriv --reuid="$1" --regid="$2" --clear-groups --no-new-privs env -i PATH=/usr/bin:/bin HOME=/tmp LANG=C.UTF-8 \
    python3 -B scripts/bench/storage_fault.py --scratch "$scratch" --jar "$3"
' bash "$uid" "$gid" "${1:-target/peernexus.jar}"
