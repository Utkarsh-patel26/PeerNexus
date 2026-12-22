#!/usr/bin/env bash
# sudo bash scripts/bench/discovery_trace_linux.sh [Maven output directory]
set -euo pipefail
uid=${2:-${SUDO_UID:-}}
gid=${3:-${SUDO_GID:-}}
if [[ $EUID != 0 || ! $uid =~ ^[1-9][0-9]*$ || ! $gid =~ ^[1-9][0-9]*$ ]]; then
  echo "Provide an unprivileged uid and gid via sudo or after the build directory" >&2
  exit 2
fi
exec unshare --net --fork bash -eu -c '
  ip link set lo up
  exec setpriv --reuid="$1" --regid="$2" --clear-groups --no-new-privs env -i PATH=/usr/bin:/bin LANG=C.UTF-8 \
    python3 - "$3"
' bash "$uid" "$gid" "${1:-target}" <<'PY'
import os
from pathlib import Path
import subprocess
import sys
import tempfile

build = Path(sys.argv[1]).resolve()
with tempfile.TemporaryDirectory(prefix="discovery-") as work:
    env = dict(os.environ, HOME=work, PEERNEXUS_DATA_DIR=work, PEERNEXUS_SKIP_PROTOCOL_REGISTRATION="1")
    command = ["java", "-Djava.io.tmpdir=" + work, "-Duser.home=" + work, "-XX:ActiveProcessorCount=4",
               "-cp", str(build / "test-classes") + ":" + str(build / "peernexus.jar"),
               "com.example.jtorrent.core.DiscoveryTrace"]
    result = subprocess.run(command, cwd=work, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            text=True, timeout=240)
    for line in result.stdout.splitlines():
        if line.startswith(("TRACE ", "Exception in thread", "Caused by:", "\tat com.example.jtorrent.core.DiscoveryTrace")):
            print(line.replace(work, "<temp>"))
    sys.exit(result.returncode)
PY
