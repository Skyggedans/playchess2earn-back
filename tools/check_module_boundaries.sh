#!/usr/bin/env bash
#
# Guard: a Spring Modulith module's internals are its own.
#
# The backend's answer to the front's tool/check_feature_boundaries.sh — the
# same dependency-free stopgap, for rules that today only `./gradlew test`
# enforces (ModularityTests, ModuleListenerAnnotationTest): a full Kotlin
# compile and minutes. This reads imports and annotations as text and is done
# in a fraction of a second, so a pre-commit hook can run it on every commit.
#
# It reads the WORKING TREE, not the index. A boundary is a property of the
# whole module graph — rule 2 cannot be computed from a subset of the files —
# and the scan is cheap enough that narrowing it buys nothing.
#
# A stopgap, not a replacement: it sees imports, not bytecode, so a reference
# that needs no import (same package, fully qualified, an inferred type) is
# invisible to it, and an import nothing uses is an edge it believes in.
# ModularityTests stays the real guarantee; this stops the obvious mistakes an
# hour before the suite does.
#
# The rules, and the failure each one mirrors:
#
#   1. internals     a module may import another module's ROOT package, or a
#                    package declared @NamedInterface, and nothing deeper.
#                    Modulith: "... is internal to module ...".
#   2. cycles        the cross-module import graph is acyclic. OPEN modules
#                    (shared) stay out of it, exactly as Modulith's own slice
#                    assignment leaves them out of its cycle check.
#                    Modulith: "Cycle detected: Slice a -> Slice b -> Slice a".
#   3. field         @Autowired / @Inject / @Resource on a PROPERTY whose type
#      injection     belongs to another module. Constructor and setter
#                    injection are fine (LobbyMapper.setPresence is one), and
#                    @Configuration classes are exempt.
#                    Modulith: "Module %s uses field injection in %s. Prefer
#                    constructor injection instead!".
#   4. listener tx   no @Transactional beside @ApplicationModuleListener unless
#                    REQUIRES_NEW or NOT_SUPPORTED. Spring refuses it at
#                    context refresh, so this one does not fail a request: it
#                    keeps the application from starting at all.
#                    Mirrors ModuleListenerAnnotationTest.
#
# Exit: 0 clean, 1 violations, 2 the guard itself scanned nothing (a guard that
# matches nothing passes anything).
#
set -euo pipefail
cd "$(dirname "$0")/.."

main=src/main
pkgdir=com/playchess2earn/chess

roots=
for r in "$main/kotlin/$pkgdir" "$main/java/$pkgdir"; do
  if [ -d "$r" ]; then roots="$roots $r"; fi
done
if [ -z "$roots" ]; then
  echo "✗ no sources under $main/{kotlin,java}/$pkgdir — run me from the back repo."
  exit 2
fi

# Every real package, so an import can be cut into package + type without
# guessing which segment is which.
# shellcheck disable=SC2086
packages="$(find $roots -type d |
  sed -e "s|^$main/kotlin/||" -e "s|^$main/java/||" -e 's|/|.|g' |
  LC_ALL=C sort -u)"

# A module's exposed packages, and the OPEN modules — both declared the only
# way Spring Modulith accepts them: a package-info.java, Kotlin having no
# package annotations.
named="$(grep -rl 'NamedInterface' --include='package-info.java' "$main" 2>/dev/null |
  sed -e "s|^$main/kotlin/||" -e "s|^$main/java/||" -e 's|/package-info\.java$||' -e 's|/|.|g' |
  LC_ALL=C sort -u || true)"
opened="$(grep -rl 'Type\.OPEN' --include='package-info.java' "$main" 2>/dev/null |
  sed -e "s|^$main/kotlin/||" -e "s|^$main/java/||" -e 's|/package-info\.java$||' -e 's|/|.|g' |
  LC_ALL=C sort -u || true)"

# One awk pass over the sorted file list: awk opens each file itself, so the
# list never travels through argv and the order — and so the output — is the
# same everywhere.
#
# The three package lists reach awk through its environment, not `-v`: they
# are newline-separated, and the BSD awk macOS ships rejects a newline inside
# a `-v` value ("newline in string") where gawk takes it, so `-v` failed the
# hook on every Mac. ENVIRON is POSIX and hands the value over untouched.
# shellcheck disable=SC2086
find $roots -type f \( -name '*.kt' -o -name '*.java' \) |
  LC_ALL=C sort |
  PKGS="$packages" NAMED="$named" OPENED="$opened" awk '
BEGIN {
  ROOT = "com.playchess2earn.chess"
  load(ENVIRON["PKGS"], pkg); load(ENVIRON["NAMED"], named); load(ENVIRON["OPENED"], opened)
}

{ files++; scan($0) }

function load(s, dest,   i, n, a) {
  n = split(s, a, "\n")
  for (i = 1; i <= n; i++) if (a[i] != "") dest[a[i]] = 1
}

function moduleOf(decl,   p) {                       # the module a package belongs to
  p = decl                                           # read from the declaration, as
  sub(/^package[ \t]+/, "", p)                       # Modulith does — not from the path,
  sub(/;.*$/, "", p)                                 # which Kotlin lets disagree with it
  sub(/[ \t].*$/, "", p)
  if (p !~ /^com\.playchess2earn\.chess\./) return "" # not ours, or the root package
  p = substr(p, length(ROOT) + 2)
  sub(/\..*$/, "", p)
  return p
}

function packageOf(fqn,   p) {                       # longest prefix that is a package
  p = fqn
  while (p != "") {
    if (p in pkg) return p
    if (p !~ /\./) return ""
    sub(/\.[^.]*$/, "", p)
  }
  return ""
}

function simpleOf(fqn) { sub(/^.*\./, "", fqn); return fqn }

# --------------------------------------------------------------- rules 1 + 2
function importLine(path, no, t,   rest, fqn, alias, star, p, to) {
  rest = t
  sub(/^import[ \t]+/, "", rest)
  sub(/;.*$/, "", rest)
  sub(/[ \t]+$/, "", rest)
  if (match(rest, /[ \t]+as[ \t]+/)) {
    alias = substr(rest, RSTART + RLENGTH)
    fqn = substr(rest, 1, RSTART - 1)
  } else { alias = ""; fqn = rest }
  if (fqn !~ /^com\.playchess2earn\.chess\./) return

  star = (fqn ~ /\.\*$/)
  if (star) sub(/\.\*$/, "", fqn)

  p = star ? fqn : packageOf(fqn)
  if (p == "" || p == ROOT) return                   # unknown, or the root package
  to = substr(p, length(ROOT) + 2)
  sub(/\..*$/, "", to)
  if (to == "" || to == from) return                 # inside its own module

  if (!star) {                                       # remembered for rule 3
    seen[simpleOf(fqn)] = to
    if (alias != "") seen[alias] = to
  }
  mod[from] = 1; mod[to] = 1
  if (!((from SUBSEP to) in edge)) {
    edge[from SUBSEP to] = 1
    witness[from SUBSEP to] = path ":" no "   " t
  }

  if ((ROOT "." to) in opened) return                # an OPEN module hides nothing
  if (p == ROOT "." to) return                       # the module root IS its API
  if (p in named) return                             # a declared named interface

  printf "✗ [%s] → [%s] internals   %s:%d\n", from, to, path, no
  printf "      %s\n", t
  bad++
}

# ------------------------------------------------------------------- rule 3
function injection(path, no, t,   ty, to) {
  if (configured) return                             # Modulith exempts @Configuration
  if (!match(t, /(^|[ \t])(val|var)[ \t]+[A-Za-z_][A-Za-z0-9_]*[ \t]*:/)) return
  ty = substr(t, RSTART + RLENGTH)
  sub(/^[ \t]*/, "", ty)
  sub(/[^A-Za-z0-9_.].*$/, "", ty)                   # drop ?, <...>, = ..., trailing text
  sub(/\..*$/, "", ty)                               # Outer.Inner -> Outer
  if (!(ty in seen)) return                          # same module, or not one of ours
  to = seen[ty]
  printf "✗ [%s] field-injects [%s] %s   %s:%d\n", from, to, ty, path, no
  printf "      %s\n", t
  bad++
}

# ------------------------------------------------------------------- rule 4
function listener(path, no, t) {
  listeners++
  if (buf !~ /@Transactional/) return
  if (buf ~ /Propagation\.(REQUIRES_NEW|NOT_SUPPORTED)/) return
  printf "✗ @Transactional on an @ApplicationModuleListener   %s:%d\n", path, no
  printf "      %s\n", t
  printf "      it already means @Transactional(REQUIRES_NEW); a second one makes Spring\n"
  printf "      refuse the context at refresh and the application never starts\n"
  bad++
}

function scan(path,   line, t, no, incomment, isann, isdecl) {
  delete seen
  from = ""; buf = ""; depth = 0; configured = 0
  no = 0; incomment = 0

  while ((getline line < path) > 0) {
    no++
    t = line
    sub(/^[ \t]*/, "", t); sub(/[ \t]+$/, "", t)

    if (incomment) { if (t ~ /\*\//) incomment = 0; continue }
    if (t ~ /^\/\*/) { if (t !~ /\*\//) incomment = 1; continue }
    if (t == "" || t ~ /^(\/\/|\*)/) continue        # blank and comment: transparent
    if (t ~ /^package[ \t]/) { from = moduleOf(t); continue }
    if (t ~ /^import[ \t]/) { if (from != "") importLine(path, no, t); continue }

    isann = (depth > 0 || t ~ /^@/)
    if (isann) {
      buf = buf " " t
      if (t ~ /@Configuration/) configured = 1
      depth += gsub(/\(/, "(", t) - gsub(/\)/, ")", t)
      if (depth < 0) depth = 0
      if (depth > 0) continue
    }
    isdecl = (t ~ /(^|[ \t])(val|var|fun)[ \t]/)
    if (isann && !isdecl) continue                   # a plain annotation line

    if (buf != "") {
      if (buf ~ /@ApplicationModuleListener/ && t ~ /(^|[ \t])fun[ \t]/)
        listener(path, no, t)
      if (from != "" && buf ~ /@(field:|set:|get:|property:)?(Autowired|Inject|Resource)/)
        injection(path, no, t)
      buf = ""
    }
  }
  close(path)
}

# --------------------------------------------- rule 2: cycles, reported last
function dfs(u,   i, v) {
  state[u] = 1; stack[++sp] = u
  for (i = 1; i <= nout[u]; i++) {
    v = out[u, i]
    if (state[v] == 1) { cycle(v); return 1 }
    if (state[v] == 0 && dfs(v)) return 1
  }
  state[u] = 2; sp--
  return 0
}

function cycle(v,   i, at, path, nx) {
  for (at = sp; at >= 1; at--) if (stack[at] == v) break
  path = ""
  for (i = at; i <= sp; i++) path = path stack[i] " → "
  printf "✗ cycle: %s%s\n", path, v
  for (i = at; i <= sp; i++) {
    nx = (i == sp) ? v : stack[i + 1]
    printf "      %s → %s   %s\n", stack[i], nx, witness[stack[i] SUBSEP nx]
  }
  bad++
}

function count(arr,   k, c) { c = 0; for (k in arr) c++; return c }

END {
  # Sorted module list, so the adjacency — and so the cycle reported — is the
  # same on every machine. Insertion sort: there are a few dozen modules.
  n = 0
  for (m in mod) {
    for (i = n; i >= 1 && order[i] > m; i--) order[i + 1] = order[i]
    order[i + 1] = m; n++
  }

  if (files < 100 || n < 5 || listeners < 5) {
    printf "✗ the guard scanned almost nothing: %d files, %d modules, %d module listeners.\n",
      files, n, listeners
    print  "  Something moved. Fix the guard before trusting a green run."
    exit 2
  }

  for (i = 1; i <= n; i++) {
    u = order[i]
    if ((ROOT "." u) in opened) continue             # OPEN: outside the cycle check
    nout[u] = 0
    for (j = 1; j <= n; j++) {
      v = order[j]
      if (!((ROOT "." v) in opened) && (u SUBSEP v) in edge) out[u, ++nout[u]] = v
    }
  }
  sp = 0
  for (i = 1; i <= n; i++)
    if (!((ROOT "." order[i]) in opened) && state[order[i]] == 0 && dfs(order[i])) break

  if (bad > 0) {
    printf "\n✗ %d module boundary violation(s) — %d files, %d modules.\n", bad, files, n
    print  "  internals   expose the type from the module root, or declare its package"
    print  "              @NamedInterface in a package-info.java, and import that."
    print  "  cycle       invert the new edge: a port interface in the module depended"
    print  "              UPON, an *Adapter @Component in the one already pointing at it."
    print  "  injection   wrap the other module'\''s bean in a thin @Component of your own"
    print  "              module and field-inject that (GameFrameSettings, MaintenanceDowntime)."
    print  "  listener    keep the listener bare and delegate to a @Transactional method"
    print  "              through a @param:Lazy self, as NotificationService does."
    exit 1
  }

  printf "✓ module boundaries OK — %d files, %d modules, %d cross-module edges, %d listeners.\n",
    files, n, count(edge), listeners
}
'
