# Tribrid: design notes

For people who work on the code. How to install and use it is in the [README](README.md).

## Own identity (3.0)

- App ID `com.goodstuffstudios.tribrid`. Up to 2.7 it was Shizuku's own ID; Shizuku's authors ask others not to use that, their name, their icons or their permission names.
- Tribrid does not declare `moe.shizuku.manager.permission.*`. It only looks whether an app asks for it, to recognise apps made for Shizuku (`ServerConstants.PERMISSION`). Approvals are kept in Tribrid's own list, `tribrid.json` in the shell's folder.
- With Shizuku installed and enabled, `ShizukuService.isShizukuInstalled` leaves those apps to it.
- The service process is `tribrid_server`. The starter kills an older process with its own name, so sharing the name would make the two apps stop each other.
- Some names stay because they are the protocol those apps speak (`moe.shizuku.server.IShizukuService`, the `.shizuku` provider, the binder extra), and the Java packages stay to keep the origin of the code clear and because the native libraries refer to them.

## Limits

- Without root, the service can only return after a reboot once the phone joins a Wi-Fi network it has approved.
- System apps and device admin apps cannot be moved.
- Whether a portable (not "internal storage") card is accepted depends on the phone maker. The app asks the phone itself.

- Cache clearing is all apps or none: Android ignores per-app requests from the shell identity. A small part stays.
- Developer mode can't be faked per app without root, so it is really switched off while a chosen app is open. Hiding USB debugging pauses the service for that time. An app can still find Tribrid itself in the list of installed apps, or use checks of its own.

## Changes from the fork

- `cache/`, `worker/CacheWorker.kt`: clears caches with `pm trim-caches`, by hand, on a schedule, or when space is low.
- `devhide/`: hides developer settings from chosen apps. `hidden-stub/` only helps it compile.
- `net/`: speed, data package with its own start time and length, daily warning and pause, pings, 5G/4G only, use per app. Shown in the Watchdog notification.
  - Speed is read per real connection, because totals count VPN traffic twice. Data use is Android's own count and includes the hotspot.
  - Pausing is `svc data disable`. The day it happened is saved, so it is undone at midnight even after a restart.
  - "Stay on 5G and 4G" uses `cmd phone set-allowed-network-types-for-users` (Android 12+). The original is saved first. Never allow 5G alone: most 5G needs 4G underneath.
  - No code from PCAPdroid (GPL-3.0) or Network Monitor (MIT) is used.
- `boost/`: refresh rate, memory and battery saver while a chosen game is open, render resolution per game, and frame rate results from SurfaceFlinger. The idea of checking every tweak, and the `cmd game` commands, come from WaffleBoost (MIT).
- `files/`: file manager for the phone and every card partition. `FileEngine` does the work in a helper process started by the service, or in the app if the user allows file access. No code from the GPL file managers.
- `files/AutoMove.kt`, `worker/MoveWorker.kt`: rules that empty a folder into another place, checked every 15 minutes.
- `space/`: what fills the phone and each card, including apps whose program files were on a card that is gone.
- `freeze/`: freezes apps with Android's own disabled state, on the card too, and again when the screen goes off. `FrozenPanelActivity` is the quick panel behind the Watchdog notification's Frozen apps button; it shows names remembered from last time first, because reading them takes seconds. Apps that Samsung put to sleep ("disabled until used") are shown apart: the shell may not change that state, only starting the app ends it. Not based on Ice Box, whose SDK only talks to the Ice Box app.
- `remove/`: uninstalls apps for this user, preinstalled ones too, and puts those back. The idea comes from Canta (LGPL-3.0); none of its code is used. `assets/removal.tsv` is the Universal Android Debloater list (GPL-3.0, 2026-12-23), refreshed with `tools/update-removal-list.py`. `assets/phones/<model>.tsv` holds advice checked for one model. Removals are noted in `Tribrid/Removed apps.txt` on the phone, with the adb commands that undo them.
- The Watchdog notice stays first through its colour and, on Samsung phones that sort by time, a date in 2100.
- `running/`: what is running and its memory, closing apps with `am stop-app` (keeps alarms and jobs), and apps that get the phone to themselves.
- `backup/`: saves an app's APKs and its folders in Android/data, obb and media to `Tribrid/Backups`.
- `patch/`, `patcher/`: adds modules to a copy of an app. See Patching.
- `sd/Cards.kt`: partitioned cards, and which partition Android mounts for apps.
- `reliability/Shortcuts.kt`: opens exact settings pages. `authorization/EarlierApprovals.kt`: offers approvals lost by a reinstall.
- `sd/`: the app mover. `reliability/`: checks and fixes. `service/ServiceTile.kt`: Quick Settings tile.
- Recovery: `service/WatchdogService.kt`, `service/KeepAlive.kt`, `worker/HealthCheckWorker.kt`, `receiver/PackageReplacedReceiver.kt`.
- Starting: `worker/AdbStartWorker.kt`, `adb/AdbStarter.kt`, `adb/AdbClient.kt`.
- Permissions are saved after 0.5 s instead of 10 s, with a backup copy: `ShizukuConfigManager.java`.
- The fork's updater is off. It now points at Tribrid's own releases, but is untested.

## Patching

- The engine is LSPatch by JingMatrix (canary 492, GPL-3.0): `manager/libs/lspatch-1.2-492.jar`, `manager/src/main/assets/lspatch` and `assets/public.xml`, unmodified except that its starter, `metaloader.dex`, is replaced. Source: github.com/JingMatrix/LSPatch. Licence: `patcher/LICENSE-GPL-3.0.txt`.
- Tribrid as a whole is under GPL-3.0 because the engine is part of it.
- `patcher/starter`: our starter. LSPatch either crashes the sandboxed processes of Chromium browsers (normal mode) or loads its framework on top of the app's own classes, which breaks modules (`--injectdex`). The starter keeps the app's code in place and gives the framework a class loader without it.
- `patcher/screens`: the Allow screenshots module.
- Each phone makes its own signing key. LSPatch's built-in key is public.
- Android 17 needs a newer LSPatch core (their issue 134).

## Private app data

Android's backup service can copy private data without root: `bmgr` with `com.android.localtransport/.LocalTransport` and the secure setting `backup_local_transport_parameters` = `is_device_transfer=true`. On an Android 17 emulator it restored even an app that forbids backups, also after a reinstall. It is left out because:

- An app over 25 MB fails, and its earlier copy is lost.
- It only restores to an app with the same signature, so not to a patched one.
- The service has to stay on, which copies every app daily. Switching it off erases all copies, Google's too.
- **Never set `backup_manager_constants` with a fuzz of 0. It crashes Android in a loop.**

## Android 9 (32-bit, 2 GB)

The same app runs there; no second version is needed. What differs from newer Android:

- `pm uninstall-system-updates` ignores the app name and strips the updates of **every** preinstalled app. Tribrid reads `pm help` first and otherwise uses `pm uninstall <app>` without a user, which only takes back that app's updates.
- No wireless debugging: after a restart the service has to be started from a computer.
- Apps coming to the front are reported through `activity` instead of `activity_task`, with only a task number.
- `am stop-app` is missing, so closing uses `am kill`: idle apps only.
- `dumpsys meminfo -c` takes 7 seconds there, with `--oom` under one.
- `cmd notification set_dnd` is missing; Do not disturb is set by the app itself after `allow_dnd`.
- `cmd game` is missing, so the sharpness setting is hidden.
- XOS force-kills apps when notifications or recent apps are cleared, even ones with a running service, and doesn't restart them. `BinderSender.reviveSoon` in the server starts Tribrid again within seconds, on any phone, while `/data/local/tmp/.tribrid_watchdog` exists. Not after Force stop.
- After an update, restart the service once so that it runs the new server code.

## Build

`gradlew.bat :manager:testDebugUnitTest :manager:assembleRelease` with JDK 21, platform android-37.0 and build-tools 36.0.0.

No NDK is needed: `manager/src/main/jniLibs` holds the native libraries from the fork's official 13.7.0 release APK. In `libshizuku.so` only the process name was changed, from `shizuku_server` to `tribrid_server` (same length), to match `jni/starter.cpp`. The others are unmodified.
Releases need a signing key, see `signing.gradle`. Release builds stop if it is missing, because phones refuse updates signed with another key.

## Room for the buttons (2.5)

`fit/`: for apps that draw under the three navigation buttons (Android 15 makes apps targeting SDK 35+ draw edge to edge).
The task is switched to multi-window mode with `startActivityFromRecents` and resized with `am task resize` to end above the buttons, without a restart.
Used by the "Fit app" quick settings tile, once from the list, or always (needs the Watchdog's app watching). It ends when the app is closed. Needs Android 12.
A fitted app stays upright, because Android only lets full screen apps turn the screen. `ENFORCE_EDGE_TO_EDGE` can't be overridden per app on release builds.
Testing: open the panel (`cmd statusbar expand-settings`) before `click-tile`, because the tile is disconnected while it is closed.

## Modules from files and Game tools (2.6)

- `patch/Patch.kt`: the + button copies a picked module to the app's private `modules` folder after checking that it is an Xposed/LSPosed module. A module's own scope list only causes a warning.
- `patcher/games`: the Game tools module, our own code. It runs inside the patched game, so it needs no root. `Search` (number search, tested on the computer), `OwnMemory` (`/proc/self/mem`, opened while the process is briefly dumpable), `Saves` (settings and text saves, with undo), `Overlay` (the floating button, a window of the game's own screen), `Panel`.
- Java's own memory is left out of the search, because Android moves things in it. So numbers in games written purely in Java can't be found; their saves can be changed.
- Offline games only: `isOnlineGame` blocks known online makers and anti-cheat libraries. No fake purchases or licence removal, on purpose. Nothing was taken from the LuckyPatcher, KingPatcher or PatchGenshin sources.
- `patcher/testgame` and `patcher/testmodule` are for testing and never shipped. The game can start with `--ez direct true` (tools without patching) and `--ei big 600` (as much memory as a big game).

## FTP server and apps that are gone (2.7)

- `ftp/`: our own server, no code from other FTP apps. `FtpServer` has no Android in it and is tested on the computer. Port 2121, passive and active mode, resuming, several shared folders, each read-only or not. Files go through the same helper as Files, so Android/data works.
- One address: `Mdns` and `Announcer` answer for `tribrid.local` on Wi-Fi, hotspot and USB networks, whatever number the phone gets. Two phones with the same name: the second becomes `tribrid-2`. Devices that don't know `.local` names need the number.
- It only accepts those home networks, not mobile data or a VPN. FTP isn't encrypted. After 6 wrong passwords that device waits 5 minutes. Tested by hand from Windows (curl, Python, .NET). Active mode failed there, not looked into further; passive mode is what programs normally use.
- `traces/`: records of apps whose program is gone (card removed, uninstalled with data kept, other profile, archived). They make Android offer "Update" for a new install. `pm uninstall --user 0` answers "not installed for 0" for them; `pm uninstall <app>` for the whole phone removes them. This deletes the app's data, so nothing is picked beforehand. Preinstalled apps are left out: those belong to the uninstaller.
- "Check an app file" says whether an APK would install as new, update, or be blocked, and why. Not tested on a phone yet.
