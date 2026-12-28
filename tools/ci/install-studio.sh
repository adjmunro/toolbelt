#!/bin/zsh
# Puts the Android Studio that Toolbelt is built against where the build looks for it. For CI, on an Apple silicon Mac.
# A newer one: copy the address and checksum from https://developer.android.com/studio/archive.
setopt err_exit pipe_fail
url=https://edgedl.me.gvt1.com/android/studio/install/2026.2.3.7/android-studio-rabbit3-patch1-mac_arm.dmg
sum=5c469a647c1e686c241e217faa71cec68c2b84b2755697cc9d2016c2f910bc43

target="$HOME/Applications/Android Studio.app"
[[ -e $target ]] && { print "There is an Android Studio in $target already"; exit 1 }
work=$(mktemp -d)
curl --fail --silent --show-error --location --retry 3 --output $work/studio.dmg $url
print "$sum  $work/studio.dmg" | shasum -a 256 --check
hdiutil attach -quiet -nobrowse -readonly -mountpoint $work/disk $work/studio.dmg
mkdir -p ${target:h}
ditto $work/disk/*.app $target
hdiutil detach -quiet $work/disk
rm $work/studio.dmg
