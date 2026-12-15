#!/bin/sh
# Fallback when a native build is not possible: a small Java runtime of only the modules the daemon uses, started
# with a small heap and a serial collector. Usage: scripts/native/jlink.sh <class-path> <out-dir>
# The class path is the one of the native build (target/classes and the jars it needs, never the JavaFX ones).
set -eu
CP="$1"
OUT="${2:-jlink-out}"
MODULES=$(jdeps --multi-release 21 --ignore-missing-deps --print-module-deps -cp "$CP" "$(echo "$CP" | cut -d: -f1)" 2>/dev/null || echo java.base)
rm -rf "$OUT"
jlink --add-modules "$MODULES,jdk.crypto.ec,jdk.net,jdk.unsupported" --strip-debug --no-header-files --no-man-pages \
  --compress zip-6 --output "$OUT/runtime"
cat > "$OUT/peernexus" <<'LAUNCH'
#!/bin/sh
HERE=$(cd "$(dirname "$0")" && pwd)
exec "$HERE/runtime/bin/java" -XX:+UseSerialGC -Xss512k -Xmx160m -Xms16m -XX:MaxNewSize=24m -XX:TieredStopAtLevel=1 \
  -XX:+UseStringDeduplication -XX:-UsePerfData -Xshare:auto -cp "$HERE/app/*" com.example.jtorrent.DaemonMain "$@"
LAUNCH
chmod +x "$OUT/peernexus"
mkdir -p "$OUT/app"
echo "$CP" | tr ':' '\n' | while read -r entry; do
  if [ -d "$entry" ]; then (cd "$entry" && jar cf "$OUT/app/classes.jar" .) ; else cp "$entry" "$OUT/app/"; fi
done
