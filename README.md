<img src="docs/icon.png" width="112" alt="Tribrid icon">

# Tribrid

**Three tools in one: Files · Access · Speed**

A file manager, high-level access without root, and an optimizer for your Android phone.

[Download](https://github.com/goodstuffstudios/Tribrid/releases/latest) · [Report a problem](https://github.com/goodstuffstudios/Tribrid/issues) · [Buy me a coffee](https://ko-fi.com/goodstuffstudios)

</div>

## Why the name

| | Part | What it does |
|---|---|---|
| 📁 | **Files** | Manages the phone and every partition of an SD card, moves apps to the card, shares folders over FTP, backs up apps |
| 🔑 | **Access** | Gives Tribrid, and apps you approve, the same rights a computer has over adb. No root |
| ⚡ | **Speed** | Clears caches, frees memory, freezes and uninstalls apps, boosts games |

## What it can do

**Files**
- File manager for the phone and all SD card partitions, including `Android/data`
- Move apps to the SD card, and empty folders to it automatically
- FTP server that keeps one address, `ftp://tribrid.local:2121`, with several folders, each read-only or not
- See what fills the phone and card; back up apps and their files

**Access**
- Starts with Wireless debugging or a computer, comes back after a reboot, and restarts if it is stopped
- Serves many apps made for [Shizuku](https://github.com/RikkaApps/Shizuku) (see below)
- Hides developer mode from apps you choose
- Adds modules to a copy of an app, such as allowing screenshots, your own LSPosed modules, or tools for offline games

**Speed**
- Clears all app caches, on a schedule or when space is low
- Shows what is running, closes it, or gives one app the whole phone
- Freezes apps, and uninstalls any app, including ones that came with the phone, with advice on what is safe
- Removes records of apps that are gone, which make Android offer "Update" instead of "Install"
- Game boost with measured frame rates
- Network speed, data package tracking and pings in one notification
- Makes room for the back, home and recents buttons in apps that slip under them (Android 12 and newer)

## Install

1. Download the APK from [Releases](https://github.com/goodstuffstudios/Tribrid/releases/latest) and open it. Made for Android 7 and newer, tested on Android 9 and 15. On Samsung phones, Auto Blocker may have to be off.
2. [Start the service](#start-the-service).
3. Open **Reliability** and tap **Fix what's possible**.

## Start the service

**Android 11 and newer, without a computer**
1. Turn on Developer options: Settings > About phone > Software information, tap Build number seven times.
2. Join any Wi-Fi network and turn on Wireless debugging in Developer options.
3. In Tribrid tap **Pairing**, then in Wireless debugging tap **Pair device with pairing code** and type the code into Tribrid's notification.
4. Tap **Start**. Tick "Always allow" if the phone asks.

**With a computer, any version**
Connect the phone with USB debugging on, and run the command that Tribrid shows under "Start by connecting to a computer".

Some phones limit what adb may do. On Xiaomi, turn on "USB debugging (Security settings)". On OPPO and OnePlus, turn off "Permission monitoring".

## If something doesn't work

- **The service is gone after a reboot.** Without root it can only return once the phone joins a Wi-Fi network it has approved.
- **It stops by itself.** Open Reliability. On Samsung, also add Tribrid to "Never sleeping apps".
- **An app doesn't find Shizuku.** See the next section.
- **`tribrid.local` isn't found.** Some devices don't know `.local` names. Use the number shown below it.

## Apps made for Shizuku

Tribrid is its own app with its own ID, so it can be installed next to Shizuku.

- When Shizuku is installed, its apps are left to it.
- When it isn't, Tribrid serves them. You approve each app first.
- Apps that check whether Shizuku itself is installed won't accept Tribrid. That is for their developers to change.

## Automation

Send a broadcast to start or stop the service from apps such as Tasker or MacroDroid. The app shows the action, package and key to use under **Automation**.

## Please read

- These are powerful tools. Uninstalling system apps, removing records and patching apps can lose data or break an app. Tribrid explains what will happen and asks first.
- FTP is not encrypted. Use it only on networks you trust.
- Game tools are for offline games. There are no fake purchases, licence removal or online cheats, and there won't be.
- No ads and no tracking.

## Build

JDK 21, Android platform `android-37.0`, build-tools 36.0.0:

```
./gradlew :manager:testDebugUnitTest :manager:assembleDebug
```

A release needs your own key in `signing.properties` (`KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEYSTORE_ALIAS`, `KEYSTORE_ALIAS_PASSWORD`). Without one, debug builds use the debug key. Design notes are in [TRIBRID.md](TRIBRID.md).

## Credits and licence

Tribrid as a whole is under the [GNU GPL v3](LICENSE). It contains, with thanks:

- [Shizuku](https://github.com/RikkaApps/Shizuku) by RikkaApps and the [fork by thedjchi](https://github.com/thedjchi/Shizuku) it started from, [Apache 2.0](LICENSE-APACHE-2.0.txt), changed
- [Shizuku-API](https://github.com/RikkaApps/Shizuku-API), MIT, in `api/`
- [LSPatch](https://github.com/JingMatrix/LSPatch) by JingMatrix, GPL-3.0
- The app list of the [Universal Android Debloater](https://github.com/Universal-Debloater-Alliance/universal-android-debloater-next-generation), GPL-3.0

Tribrid is not made, checked or supported by any of them. Please report problems here, not to them.

<div align="center">
  <table>
    <tr>
      <td><img src="docs/Tribrid%20(1).png" width="220" alt="Tribrid Screen 1" /></td>
      <td><img src="docs/Tribrid%20(2).png" width="220" alt="Tribrid Screen 2" /></td>
      <td><img src="docs/Tribrid%20(3).png" width="220" alt="Tribrid Screen 3" /></td>
      <td><img src="docs/Tribrid%20(4).png" width="220" alt="Tribrid Screen 4" /></td>
    </tr>
    <tr>
      <td><img src="docs/Tribrid%20(5).png" width="220" alt="Tribrid Screen 5" /></td>
      <td><img src="docs/Tribrid%20(6).png" width="220" alt="Tribrid Screen 6" /></td>
      <td><img src="docs/Tribrid%20(7).png" width="220" alt="Tribrid Screen 7" /></td>
      <td><img src="docs/Tribrid%20(8).png" width="220" alt="Tribrid Screen 8" /></td>
    </tr>
  </table>
</div>
