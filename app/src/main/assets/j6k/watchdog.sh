#!/system/bin/sh
# J6K Tweaks thermal watchdog.
# Steps the max CPU frequency down when the SoC or the battery gets hot, and back up when it cools.
# SoC temp is in milli-degrees C, battery temp in tenths of a degree C.
D=/data/adb/j6k
CPU=/sys/devices/system/cpu

mkdir -p $D
# one instance only
if [ -f $D/wd.pid ] && kill -0 "$(cat $D/wd.pid)" 2>/dev/null; then
  exit 0
fi
echo $$ > $D/wd.pid

LVL=0
while :; do
  T=0
  for z in 0 1 2; do
    t=$(cat /sys/class/thermal/thermal_zone$z/temp 2>/dev/null)
    [ -n "$t" ] && [ "$t" -gt "$T" ] && T=$t
  done
  B=$(cat /sys/class/power_supply/battery/temp 2>/dev/null)
  [ -z "$B" ] && B=0

  # frequency chosen by the user (written by the app), default = hardware max
  USERMAX=$(cat $D/user_max 2>/dev/null)
  [ -z "$USERMAX" ] && USERMAX=$(cat $CPU/cpu0/cpufreq/cpuinfo_max_freq)

  # level wanted right now: 1 = 60 C / 38 C, 2 = 65 C / 40 C, 3 = 70 C / 42 C
  UP=0
  { [ $T -ge 60000 ] || [ $B -ge 380 ]; } && UP=1
  { [ $T -ge 65000 ] || [ $B -ge 400 ]; } && UP=2
  { [ $T -ge 70000 ] || [ $B -ge 420 ]; } && UP=3

  if [ $UP -gt $LVL ]; then
    LVL=$UP
  elif [ $UP -lt $LVL ]; then
    # step down only when clearly cooler (hysteresis)
    case $LVL in
      1) DT=55000; DB=360 ;;
      2) DT=60000; DB=380 ;;
      *) DT=65000; DB=400 ;;
    esac
    if [ $T -lt $DT ] && [ $B -lt $DB ]; then
      LVL=$((LVL - 1))
    fi
  fi

  case $LVL in
    0) CAP=$USERMAX ;;
    1) CAP=1248000 ;;
    2) CAP=902000 ;;
    *) CAP=676000 ;;
  esac
  [ $CAP -gt $USERMAX ] && CAP=$USERMAX

  for f in $CPU/cpu[0-9]*/cpufreq/scaling_max_freq; do
    [ -w $f ] || continue
    [ "$(cat $f)" = "$CAP" ] || echo $CAP > $f
  done

  echo "$(date +%s) $LVL $T $B $CAP" > $D/status
  sleep 2
done
