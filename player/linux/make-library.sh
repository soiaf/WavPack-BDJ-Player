#!/bin/sh
# Linux/macOS: runs the library tool on a disc folder, after you add or change music.
#   sh make-library.sh WVPLAYER-01
if [ -z "$1" ]; then
    echo "Usage:  sh make-library.sh WVPLAYER-01   (the slot folder you copied your music into)"
    exit 1
fi
if [ ! -d "$1" ]; then
    echo "No folder called '$1' here."
    exit 1
fi
if ! command -v java >/dev/null 2>&1; then
    echo "Java isn't installed (the library tool needs Java 11 or later). For example:"
    echo "  Debian/Ubuntu/Mint:  sudo apt install default-jre-headless"
    echo "  Fedora:              sudo dnf install java-latest-openjdk-headless"
    echo "  Arch:                sudo pacman -S jre-openjdk-headless"
    exit 1
fi
exec java -jar "$(dirname "$0")/wvlibrary.jar" "$1"
