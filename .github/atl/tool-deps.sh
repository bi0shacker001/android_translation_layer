# SPDX-License-Identifier: GPL-3.0-only
# Sourced by the Fedora and Alpine CI builds. Fetches the checksum-pinned,
# build-only jars the JNI wrapper generator needs and provides the XMvn lookup
# interface meson expects (xmvn5-resolve). Usage: . tool-deps.sh WORKDIR
atl_tool_deps_work=${1:?work directory}
atl_tool_deps_list="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/maven-build-deps.txt"
mkdir -p "$atl_tool_deps_work/build-jars" "$atl_tool_deps_work/tools"
while read -r digest file; do
  [[ -n "$digest" && "$digest" != \#* ]] || continue
  [[ "$digest" =~ ^[0-9a-f]{64}$ && "$file" =~ ^[[:alnum:]_./-]+\.jar$ ]]
  target="$atl_tool_deps_work/build-jars/$(basename "$file")"
  if ! curl -fsSL --retry 3 --retry-delay 2 "https://repo.maven.apache.org/maven2/$file" -o "$target"; then
    curl -fsSL --retry 3 --retry-delay 2 "https://repo1.maven.org/maven2/$file" -o "$target"
  fi
  printf '%s  %s\n' "$digest" "$target" | sha256sum -c
done < "$atl_tool_deps_list"
# Provide the existing generator's XMvn lookup interface using exact,
# checksum-pinned build-only jars instead of Maven's floating LATEST.
cat > "$atl_tool_deps_work/tools/xmvn5-resolve" <<'RESOLVER'
#!/usr/bin/env bash
set -euo pipefail
if [[ "${1:-}" == -rc ]]; then shift; fi
classpath=
for dep in "$@"; do
    case "$dep" in
        org.ow2.asm:asm) jar=asm-9.9.jar ;;
        org.ow2.asm:asm-tree) jar=asm-tree-9.9.jar ;;
        gnu.getopt:java-getopt) jar=java-getopt-1.0.13.jar ;;
        *) echo "Unknown ATL build dependency: $dep" >&2; exit 1 ;;
    esac
    test -f "$ATL_BUILD_JARS/$jar"
    classpath="${classpath:+$classpath:}$ATL_BUILD_JARS/$jar"
done
test -n "$classpath"
printf '%s\n' "$classpath"
RESOLVER
chmod +x "$atl_tool_deps_work/tools/xmvn5-resolve"
export ATL_BUILD_JARS="$atl_tool_deps_work/build-jars"
export PATH="$atl_tool_deps_work/tools:$PATH"
