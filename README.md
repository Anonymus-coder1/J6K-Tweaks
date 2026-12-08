# J6K-Tweaks

A simple tweaks app for the **Samsung Galaxy J6 (SM-J600, j6lte, Exynos 7870)**, made to go with my custom kernel (the **K** is for kernel):
[Anonymus-coder1/android_kernel_samsung_exynos7870](https://github.com/Anonymus-coder1/android_kernel_samsung_exynos7870).

This is a fork of [MTweaks](https://github.com/morogoku/MTweaks-KernelAdiutorMOD) by morogoku, which is itself a mod of Kernel Adiutor by Willi Ye (Grarak).

> **Status: work in progress.** The code is currently still the original MTweaks. Nothing below is finished unless it is ticked.

## Goals

- [ ] Builds on GitHub Actions (no PC needed)
- [ ] Own package name, so it can be installed next to the original MTweaks
- [ ] Fix the Samsung hotplug path for this kernel: `/sys/devices/system/cpu/cpuhotplug`
- [ ] One simple screen instead of the full Kernel Adiutor UI:
  - CPU cores on/off, max/min frequency, governor
  - live SoC and battery temperature
  - profiles (Eco / Normal / Mining)
- [ ] Thermal watchdog: lowers the max frequency step by step when the SoC or the battery gets too warm
- [ ] Boot support through KernelSU scripts (`/data/adb/service.d/`), so the settings are applied even if the app is never opened

## Requirements

- Samsung Galaxy J6 (j6lte) with root (KernelSU / KernelSU Next)
- Tested kernel: `3.18.140-Anonymus-coder1-Kernel+KSUN`
- Other devices and kernels are untested and may expose different `/sys` paths

## Warning

Changing CPU settings can make the phone hot and unstable. Overclocking is not part of this project yet. Use it at your own risk, and watch the temperature, especially if the phone runs with a dead or switched-off screen.

## Credits and license

- **MTweaks** by morogoku
- **Kernel Adiutor** by Willi Ye (Grarak)
- Several sysfs paths come from the UKM project

Licensed under the **GNU General Public License v3.0 or later**, like the projects it is based on. Changes made in this fork are published under the same license.
