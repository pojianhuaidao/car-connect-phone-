#!/usr/bin/env bash
#
# Refresh the single `UCarCommon$AudioAttributes.class` entry inside icar-sdk-stubs.jar from
# stubs/src/, so the stub exposes the vendor's real constructors.
#
#   ./rebuild-audio-attributes.sh            # rewrite the entry, verify, keep a timestamped backup
#   ./rebuild-audio-attributes.sh --check    # compile + compare signatures, touch nothing
#
# Why a script instead of editing the jar by hand: this jar is `compileOnly` and never packaged, so
# nothing can tell a correct stub from a stale one at run time until the app is on the car and throws
# NoSuchMethodError. The signature list below is the check against exactly that.
#
# The expected signatures were transcribed from the decompiled shipped dex —
# com/ucar/vehiclesdk/UCarCommon.java, class AudioAttributes:
#
#   public AudioAttributes(android.media.AudioAttributes, int, int)
#   public AudioAttributes(android.media.AudioAttributes, android.media.AudioAttributes, int, int)
#   public android.media.AudioAttributes getAudioAttributes()
#   public android.media.AudioAttributes getAudioFocusAudioAttributes()
#   public int getFocusGain()
#   public int getStreamType()
#   (7 public static int AUDIOFOCUS_* constants; no no-argument constructor)
#
# Re-verify against the dex whenever the SDK is upgraded; a stub that "compiles clean" but no longer
# matches the vendor class is worse than no stub at all.

set -euo pipefail

STUBS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
JAR="$STUBS_DIR/icar-sdk-stubs.jar"
SRC="$STUBS_DIR/src/com/ucar/vehiclesdk/UCarCommon.java"
# The only entry this script may touch. Everything else in the jar is the original vendor stub,
# including the outer UCarCommon.class that carries every other nested type.
ENTRY='com/ucar/vehiclesdk/UCarCommon$AudioAttributes.class'

CHECK_ONLY=0
if [[ "${1:-}" == "--check" ]]; then CHECK_ONLY=1; fi

ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
ANDROID_JAR="$ANDROID_HOME/platforms/android-36/android.jar"
[[ -f "$ANDROID_JAR" ]] || { echo "!! android.jar not found: $ANDROID_JAR (set ANDROID_HOME)"; exit 1; }
[[ -f "$JAR" ]] || { echo "!! stub jar not found: $JAR"; exit 1; }
[[ -f "$SRC" ]] || { echo "!! stub source not found: $SRC"; exit 1; }

JAVAC="$(readlink -f "$(command -v javac)")" || JAVAC=javac
JAVA_HOME_DIR="$(dirname "$(dirname "$JAVAC")")"
JAVAP="$JAVA_HOME_DIR/bin/javap"
[[ -x "$JAVAP" ]] || JAVAP=javap

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

echo "== compiling stub source against $(basename "$(dirname "$(dirname "$ANDROID_JAR")")") =="
"$JAVAC" -nowarn -source 8 -target 8 \
    -bootclasspath "$ANDROID_JAR" \
    -d "$WORK" \
    "$SRC" 2> >(grep -v 'bootstrap class path\|source value 8\|target value 8\|deprecat' >&2 || true)

[[ -f "$WORK/$ENTRY" ]] || { echo "!! expected $ENTRY to be produced"; exit 1; }
if [[ -f "$WORK/com/ucar/vehiclesdk/UCarCommon.class" ]]; then
    echo "   (outer UCarCommon.class compiled but will NOT be written into the jar)"
fi

echo "== signatures produced =="
# Keep only `public` members; drop the class declaration itself and the implicit static block.
NORMALISED="$("$JAVAP" -classpath "$WORK" 'com.ucar.vehiclesdk.UCarCommon$AudioAttributes' \
    | grep -E '^[[:space:]]+public[[:space:]]' \
    | grep -v '[[:space:]]class[[:space:]]' \
    | sed -E 's/^[[:space:]]+public[[:space:]]+//; s/[[:space:]]+/ /g' | sort)"
echo "$NORMALISED"

EXPECTED='android.media.AudioAttributes getAudioAttributes();
android.media.AudioAttributes getAudioFocusAudioAttributes();
com.ucar.vehiclesdk.UCarCommon$AudioAttributes(android.media.AudioAttributes, android.media.AudioAttributes, int, int);
com.ucar.vehiclesdk.UCarCommon$AudioAttributes(android.media.AudioAttributes, int, int);
int getFocusGain();
int getStreamType();
static int AUDIOFOCUS_ABANDONED;
static int AUDIOFOCUS_GAIN;
static int AUDIOFOCUS_LOSS;
static int AUDIOFOCUS_LOSS_TRANSIENT;
static int AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK;
static int AUDIOFOCUS_PRE_REQUEST;
static int AUDIOFOCUS_REQUEST_FAILED;'
EXPECTED="$(printf '%s\n' "$EXPECTED" | sort)"

if [[ "$NORMALISED" != "$EXPECTED" ]]; then
    echo "!! stub does not match the expected vendor signature — refusing to continue"
    diff <(printf '%s\n' "$EXPECTED") <(printf '%s\n' "$NORMALISED") || true
    exit 1
fi
echo "   matches the decompiled dex (2 ctors, 4 getters, 7 constants, no no-arg ctor)"

# The old entry is a lie we must not leave behind. Match the bare constructor only — a substring
# search for "AudioAttributes();" also hits the getAudioAttributes() accessor.
if printf '%s\n' "$NORMALISED" | grep -Eq 'UCarCommon\$AudioAttributes\(\);'; then
    echo "!! a no-argument constructor came back; the real SDK class has none"; exit 1
fi

if [[ "$CHECK_ONLY" == "1" ]]; then
    echo "== --check: signatures agree, jar untouched =="
    exit 0
fi

echo "== updating exactly one jar entry =="
python3 - "$JAR" "$WORK" "$ENTRY" <<'PY'
import shutil, sys, tempfile, time, zipfile, os

jar_path, work, entry = sys.argv[1], sys.argv[2], sys.argv[3]
new_bytes = open(os.path.join(work, entry), "rb").read()

with zipfile.ZipFile(jar_path) as src:
    names = src.namelist()
    assert entry in names, f"{entry} missing from the jar — wrong assumption, refusing to add"
    assert sorted(n for n in names if not n.endswith(".class")) == [], \
        "unexpected non-class entries (a manifest?) — keep the jar byte-shape stable"
    before = {n: src.getinfo(n).CRC for n in names}
    payload = {n: src.read(n) for n in names}

# Read everything, decide, and only then touch the disk: a re-run against an already-current jar must
# be a clean no-op, not something that leaves files behind.
if payload[entry] == new_bytes:
    print(f"   {entry} already matches the compiled stub — jar untouched")
    sys.exit(0)
payload[entry] = new_bytes

# The safety copy goes to the temp dir, never next to the jar: this jar is tracked in git, so the
# repository already holds the previous bytes, and a `*.jar.before-*` binary sitting in a compileOnly
# stubs directory just tempts someone into committing a second copy of the SDK surface.
backup = os.path.join(tempfile.gettempdir(),
                      "icar-sdk-stubs.jar." + time.strftime("%Y%m%d-%H%M%S"))
shutil.copy2(jar_path, backup)

tmp = jar_path + ".tmp"
with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as out:
    for n in names:                       # preserve the original order
        out.writestr(n, payload[n])
os.replace(tmp, jar_path)

with zipfile.ZipFile(jar_path) as chk:
    after = {n: chk.getinfo(n).CRC for n in chk.namelist()}

assert sorted(after) == sorted(before), "entry set changed — only one class should have been replaced"
drift = [n for n in before if n != entry and after[n] != before[n]]
assert not drift, f"collateral damage, CRC moved on: {drift}"
assert after[entry] != before[entry], "the target entry did not change"
print(f"   replaced {entry}")
print(f"   {len(after) - 1} other entries byte-identical (CRC verified)")
print(f"   safety copy (outside the repo; git holds the previous bytes too): {backup}")
PY

echo "== re-reading the jar to confirm =="
"$JAVAP" -classpath "$JAR" 'com.ucar.vehiclesdk.UCarCommon$AudioAttributes' \
    | grep -E 'AudioAttributes\(|get(FocusGain|StreamType|AudioAttributes|AudioFocusAudioAttributes)\('
echo "done."
