#!/bin/sh
# Linux: makes a Blu-ray ISO (UDF 2.50) from a disc folder, ready to burn.
#   sh make-iso.sh WVPLAYER-01                 -> WVPLAYER-01.iso
#   sh make-iso.sh WVPLAYER-01 music1.iso      -> music1.iso
# It needs makefs from NetBSD, in its Linux port (see the user guide).
DIR=$1
OUT=${2:-$(basename "$DIR").iso}

if [ -z "$DIR" ]; then
    echo "Usage:  sh make-iso.sh WVPLAYER-01 [output.iso]"
    exit 1
fi
if [ ! -d "$DIR/BDMV" ] || [ ! -d "$DIR/CERTIFICATE" ]; then
    echo "'$DIR' isn't a disc folder: it should have BDMV and CERTIFICATE folders in it."
    exit 1
fi

# makefs: $MAKEFS if set, else next to this script, else on the PATH
if [ -n "$MAKEFS" ]; then
    :
elif [ -x "$(dirname "$0")/makefs" ]; then
    MAKEFS=$(dirname "$0")/makefs
elif command -v makefs >/dev/null 2>&1; then
    MAKEFS=makefs
else
    echo "makefs wasn't found. Build it once (Debian/Ubuntu/Mint shown):"
    echo "  sudo apt install build-essential libbsd-dev pkg-config git"
    echo "  git clone https://github.com/Randrianasulu/makefs_termux"
    echo "  make -C makefs_termux"
    echo "  cp makefs_termux/makefs ."
    exit 1
fi
# (FreeBSD's makefs, which some distributions package, can't write UDF)
if "$MAKEFS" -t udf 2>&1 | grep -qi "unknown\|unsupported\|invalid"; then
    echo "$MAKEFS doesn't seem to support UDF. Use the NetBSD port (see the user guide)."
    exit 1
fi

# disc label: the folder name in capitals, letters and digits only (WVPLAYER01)
LABEL=$(basename "$DIR" | tr 'a-z' 'A-Z' | tr -cd 'A-Z0-9_')
[ -n "$LABEL" ] || LABEL=WAVPACK

SIZE=$(du -sk "$DIR" | cut -f1)
GB=$((SIZE / 1000000))
if [ "$SIZE" -gt 48000000 ]; then
    echo "Note: about $GB GB, more than a BD-50 holds (you'd need a BD-XL disc)."
elif [ "$SIZE" -gt 24000000 ]; then
    echo "Note: about $GB GB: this needs a BD-50 (dual layer) disc."
fi

# -t udf before -o; -m (maximum size) after -o, so it lifts the 23.3 GB cap that
# T=bdrom sets. T=bdrom gives a read-only layout sized to the files.
echo "Making $OUT from $DIR (label $LABEL)..."
if ! "$MAKEFS" -t udf -o T=bdrom,v=2.50,L="$LABEL" -m 128g "$OUT" "$DIR"; then
    echo "makefs failed."
    exit 1
fi
# makefs pads the image past its last anchor, so a reader looking for anchors at
# the last block and 256 before it (as the UDF standard puts them, and ImgBurn
# writes them) finds none. Trim the file to end at makefs's last anchor.
if command -v python3 >/dev/null 2>&1; then
    python3 - "$OUT" <<'PYEOF'
import sys, struct, os
f = sys.argv[1]; n = os.path.getsize(f) // 2048
found = []
with open(f, 'rb') as fh:
    for s in range(max(0, n - 1200), n):
        fh.seek(s * 2048); t = fh.read(16)
        if len(t) == 16 and struct.unpack('<H', t[0:2])[0] == 2 and struct.unpack('<I', t[12:16])[0] == s:
            found.append(s)
if len(found) >= 2 and found[-1] - found[-2] == 256:
    os.truncate(f, (found[-1] + 1) * 2048)
else:
    print("Warning: couldn't find makefs's end anchors (found %s of %d blocks); the ISO is left as it is." % (found, n))
PYEOF
else
    echo "Warning: python3 isn't installed, so the end of the ISO couldn't be trimmed to its last"
    echo "anchor. Most players won't mind; install python3 and run this again to be safe."
fi
echo "Done: $OUT"
echo "To burn it (BD-RE or BD-R in the drive):  growisofs -Z /dev/sr0=$OUT"
