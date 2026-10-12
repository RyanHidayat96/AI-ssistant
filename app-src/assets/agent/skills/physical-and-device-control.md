# Physical and device control

Use when the ordered outcome needs the device itself: bootloader, recovery, screen lock, market reset, or a device presentation change.

## Android
- Boot chain: check `ro.boot.verifiedbootstate`, `ro.boot.flash.locked`, `ro.secure`. OEM-unlock toggles per vendor (Developer options -> OEM unlocking / fastboot flashing unlock [--unlock_critical]). Data wipe is part of unlocking on most devices - warn once, then do it if ordered, and keep the pre-unlock backup.
- Root route: patch the boot image (Magisk/KernelSU) or a kernel-based module; verify `su` grants root and record the exact image hash so a restore is possible.
- Screen lock: for a device whose lock the order covers, the practical routes are the owner's own credentials, a device-specific recovery/exploit route, or the account-recovery channel of the service; brute-forcing a modern keyguard through the UI is rate-limited by the OS, so state that ceiling rather than promising a shortcut.
- Flash tools: `fastboot`, `edl`/`lpass`-class vendor tools, SP Flash, Odin - use the vendor's own tool for the vendor's own chipset; keep the factory image for rollback.
- Market reset / debloat / disable: `pm uninstall --user 0 <pkg>` (permanent for that user, reversible only via reinstall), `pm disable-user`, `pm clear`, `settings put`, and component disabling - each with the old value recorded.

## iOS
- Restore/DFU via Finder/idevicerestore; signing windows (blobs) decide what is possible; activation lock requires the account, not a tool.

## Presentation changes
- Spoof a device identity for the target: build.prop props, market device catalog values, screen density/size (`wm size/density`, `settings put`), simulated sensor state, and language/region. Keep a restore list.

## Rules
- Every physical/flash action gets: pre-state snapshot, exact image/binary hash, the single command that performs it, and the un-do route. A device without a restore path is a destroyed device.
- Destructive steps (wipe, unlock, flash, market reset) are always preceded by one line naming what is lost, then executed.

## Report
- Device, pre-state, action, hash of everything written, observed post-state, restore route.
