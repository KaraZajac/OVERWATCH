#!/bin/sh
# Sign a release APK with OVERWATCH's private key, then check what came out.
#
#   scripts/sign-release.sh <unsigned.apk> <signed.apk> [expected version name]
#
# The key is not in this repository and not on GitHub. It is read from
# $OVERWATCH_SIGNING (default ~/.config/overwatch-signing): release.p12, and its
# password in the file "password".
#
# Why there are two keys. Through v0.6.3 every release was signed with
# debug.keystore, which is in this repository: anyone could build an "update" that
# Android would install over the real app, with its data and its permissions.
# Since v0.6.4 the key is private. signing/lineage is the old key's signed statement
# that the new one takes its place, which is what lets an installed v0.6.3 update
# without being removed first. After that update Android refuses anything signed
# with the old key alone. That needs Android 9. Android 8 does not know about
# lineages, so the APK carries an old-key signature for it as well, and those
# phones stay as exposed as they were.
#
# In signing/lineage the old key keeps two rights: "installed data", without which
# the update is refused, and "permission", without which it is refused too, over a
# permission androidx declares for the app (INSTALL_FAILED_DUPLICATE_PERMISSION,
# seen on Android 16). The one that matters, "rollback", it does not have.
set -eu

[ $# -ge 2 ] || { sed -n '2,4p' "$0"; exit 2; }
IN=$1; OUT=$2; WANT=${3:-}
ROOT=$(cd "$(dirname "$0")/.." && pwd)
KEYS=${OVERWATCH_SIGNING:-$HOME/.config/overwatch-signing}
PACKAGE=org.soulstone.overwatch
NEW_CERT=48db8c9b752bfb69d53c2691495bf6db0da1dc5797d01dcdb9fb86b057d3b0eb
OLD_CERT=83b658b9bdd13f979ac8201bd572734fba4e1b9859a5f52df976d4a126fb9c16

die() { echo "sign-release: $*" >&2; rm -f "$OUT"; exit 1; }
[ -f "$KEYS/release.p12" ] && [ -f "$KEYS/password" ] || die "no signing key in $KEYS"
SDK=${ANDROID_HOME:-$HOME/Android/Sdk}
TOOLS=$(ls -d "$SDK"/build-tools/* 2>/dev/null | sort -V | tail -1)
[ -x "$TOOLS/apksigner" ] || die "no Android build-tools under $SDK"

# Before signing: is this the app, and is it a release build?
BADGING=$("$TOOLS/aapt2" dump badging "$IN")
case $BADGING in *"package: name='$PACKAGE' "*) ;; *) die "$IN is not $PACKAGE" ;; esac
case $BADGING in *application-debuggable*) die "$IN is a debug build" ;; esac
VERSION=$(printf '%s\n' "$BADGING" | sed -n "s/^package:.* versionName='\([^']*\)'.*/\1/p")
[ -z "$WANT" ] || [ "$VERSION" = "$WANT" ] || die "$IN is version $VERSION, not $WANT"
"$TOOLS/zipalign" -c -P 16 4 "$IN" >/dev/null || die "$IN is not aligned"

"$TOOLS/apksigner" sign --v4-signing-enabled false \
  --ks "$ROOT/debug.keystore" --ks-key-alias androiddebugkey --ks-pass pass:android \
  --next-signer --ks "$KEYS/release.p12" --ks-key-alias overwatch --ks-pass "file:$KEYS/password" \
  --lineage "$ROOT/signing/lineage" --rotation-min-sdk-version 28 \
  --out "$OUT" "$IN" 2>/dev/null || die "apksigner failed"

# After: does each Android version see the certificate it should?
cert() { "$TOOLS/apksigner" verify --min-sdk-version "$1" --max-sdk-version "$2" --print-certs "$OUT" 2>/dev/null |
  sed -n 's/^Signer.* certificate SHA-256 digest: //p' | sort -u | tr '\n' ' ' | sed 's/ $//'; }
[ "$(cert 28 36)" = "$NEW_CERT" ] || die "Android 9 and later would not see the new key"
[ "$(cert 26 27)" = "$OLD_CERT" ] || die "Android 8 would not see the old key"
"$TOOLS/apksigner" lineage --in "$OUT" --print-certs -v 2>/dev/null |
  awk '/^Signer #1 in lineage/ {old=1} /^Signer #2/ {old=0} old && /rollback capability *: false/ {ok=1} END {exit !ok}' ||
  die "the old key could still replace this APK"

(cd "$(dirname "$OUT")" && sha256sum "$(basename "$OUT")" > "$(basename "$OUT").sha256")
echo "signed $PACKAGE $VERSION: $OUT"
cat "$OUT.sha256"
