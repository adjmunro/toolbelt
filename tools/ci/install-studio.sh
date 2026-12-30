#!/usr/bin/env bash
# Unpacks the Android Studio that Toolbelt is built against, and tells Gradle where it is. For CI, on Linux.
# A newer one: copy the address and checksum from https://developer.android.com/studio.
set -euo pipefail
url=https://edgedl.me.gvt1.com/android/studio/ide-zips/2026.2.3.7/android-studio-rabbit3-patch1-linux.tar.gz
sum=f2f7667e61226e0550d41f3382cd3da68774464b99146d5daa2e744bfda9cad9

target="$HOME/android-studio"
[[ -e $target ]] && { echo "There is an Android Studio in $target already"; exit 1; }
work=$(mktemp -d)
curl --fail --silent --show-error --location --retry 3 --output "$work/studio.tar.gz" "$url"
echo "$sum  $work/studio.tar.gz" | sha256sum --check
mkdir "$target"
tar -xzf "$work/studio.tar.gz" -C "$target" --strip-components=1
rm -r "$work"
mkdir -p "$HOME/.gradle"
echo "toolbelt.androidStudio=$target" >> "$HOME/.gradle/gradle.properties"
