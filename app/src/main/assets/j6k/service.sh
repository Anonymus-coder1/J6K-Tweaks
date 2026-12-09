#!/system/bin/sh
# J6K Tweaks: starts the thermal watchdog and applies the saved settings at boot.
# Installed by the app as /data/adb/service.d/j6k.sh (run by KernelSU after boot).
D=/data/adb/j6k

# thermal protection first
[ -f $D/watchdog_on ] && sh $D/watchdog.sh >/dev/null 2>&1 &

# then the saved settings, once the system has settled
(
  sleep 25
  [ -f $D/boot_apply.sh ] && sh $D/boot_apply.sh
) >/dev/null 2>&1 &
