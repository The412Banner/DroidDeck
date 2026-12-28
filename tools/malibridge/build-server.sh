#!/bin/bash
# build-server.sh <MaliBridge dir> <NDK dir> <jniLibs out dir>: the bridge server with DroidDeck's patches,
# built from a copy so the submodule stays clean.
set -euo pipefail
src=$(cd "$1" && pwd)
here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cp -R "$src"/{common,server,scripts,third_party} "$work"
for patch in "$here"/patches/*.patch; do
    patch -d "$work" -p1 --forward --silent < "$patch"
done
# Upstream's script names the build after the checkout it runs in.
if git_dir=$(git -C "$src" rev-parse --absolute-git-dir 2>/dev/null); then
    export GIT_DIR=$git_dir GIT_WORK_TREE=$src
fi
bash "$work/scripts/build-server-android.sh" "$2" "$3"
