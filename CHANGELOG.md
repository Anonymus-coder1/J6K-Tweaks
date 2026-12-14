# Changelog

## 1.0.1
- Fix: cores 4-7 can be turned on/off again (the kernel locks their `online` file as read-only while offline, the app now runs `chmod 644` first).

## 1.0.0
- First signed release, in-app update check.
