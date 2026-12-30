#!/bin/zsh
# Runs the sandbox IDE without a window ever reaching the screen, the Dock or the focus.
#
#   tools/offscreen/run.sh <project folder> <file to open> <seconds> [IDE JVM options…]
#
# Uses the checkout it sits in, so each worktree has its own sandbox. The IDE has to close itself, for example with
# %exitApp in an IDE script (-Dtestscript.filename=…) or from a driver plugin. After <seconds> it is stopped.
# If a window does reach the screen, the IDE is killed at once and this exits with 1.
setopt null_glob err_return
here=${0:A:h} root=${0:A:h:h:h}
project=$1 file=$2 limit=$3
shift 3

build=$root/build/offscreen
studios=($TOOLBELT_STUDIO {$HOME,}/Applications/Android\ Studio.app(N))
java=$studios[1]/Contents/jbr/Contents/Home/bin
mkdir -p $build
if [[ ! $build/agent.jar -nt $here/OffscreenAgent.java ]]; then
  $java/javac -d $build/classes $here/OffscreenAgent.java
  print "Premain-Class: OffscreenAgent" > $build/manifest.txt
  $java/jar cfm $build/agent.jar $build/manifest.txt -C $build/classes .
fi
[[ $build/onscreen -nt $here/onscreen.swift ]] || swiftc -O $here/onscreen.swift -o $build/onscreen

# Answers the first-launch questions before they are asked: usage statistics, What's New and the Google sign-in.
export ANDROID_USER_HOME=$build/android-home
mkdir -p $ANDROID_USER_HOME
[[ -e $ANDROID_USER_HOME/analytics.settings ]] || cp $here/seed/analytics.settings $ANDROID_USER_HOME/
# Studio writes to the Android SDK it finds, so it gets a copy. On APFS that takes no room.
real=${ANDROID_HOME:-$HOME/Library/Android/sdk}
export OFFSCREEN_SDK=$build/sdk
if [[ -d $real && ! -e $OFFSCREEN_SDK/ready ]]; then
  mkdir -p $OFFSCREEN_SDK
  for part in build-tools cmdline-tools licenses platform-tools platforms sources; do
    [[ -e $real/$part ]] && cp -cR $real/$part $OFFSCREEN_SDK/
  done
  touch $OFFSCREEN_SDK/ready
fi
[[ -e $project/local.properties ]] && sed -i '' "s|^sdk\.dir=.*|sdk.dir=$OFFSCREEN_SDK|" $project/local.properties

configs=($root/.intellijPlatform/sandbox/toolbelt/*/config_runIde)
(( $#configs )) || $root/gradlew -p $root -q prepareSandbox_runIde
for config in $root/.intellijPlatform/sandbox/toolbelt/*/config_runIde; do
  mkdir -p $config/options
  for seed in $here/seed/*.xml; do [[ -e $config/options/${seed:t} ]] || cp $seed $config/options/; done
  grep -q StartupSignInDialog $config/options/other.xml ||
    sed -i '' 's/^  "keyToString": {$/&\n    "com.google.gct.login2.ui.StartupSignInDialog.shownVersion": "2099.1",/' $config/options/other.xml
done

mark="toolbelt.offscreen=$$"
export OFFSCREEN_AGENT=$build/agent.jar OFFSCREEN_IDE_ARGS="-D$mark $*"
# A script's background jobs ignore SIGINT, and so would everything this Gradle ever starts, tests included. The IDE
# stops Git with it. Perl puts it back to normal.
perl -e '$SIG{INT} = "DEFAULT"; exec @ARGV' $root/gradlew -p $root -I $here/offscreen.init.gradle.kts runIde --no-configuration-cache --args="$project $file" > $build/run.log 2>&1 &
gradle=$! start=$SECONDS result=0
while kill -0 $gradle 2>/dev/null; do
  ide=($(pgrep -f -- "$mark" || true))
  if (( $#ide )); then
    seen=$($build/onscreen $ide)
    if [[ $seen != *"ours: 0"* ]]; then
      print "A window reached the screen, so the IDE was killed: $seen"
      kill -9 $ide; result=1; break
    fi
    if (( SECONDS - start > limit )); then
      print "Stopped after $limit seconds"
      kill $ide; result=2; break
    fi
  fi
  sleep 0.3
done
wait $gradle || (( result )) || result=3
print "result $result after $((SECONDS - start)) s, output in $build/run.log"
exit $result
