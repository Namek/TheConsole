<p align="center">
  <img src="assets/logo.svg" alt="The Console logo" width="128" height="128" />
</p>

<h1 align="center">The Console</h1>

<p align="center">
  JavaScript-able shell. Made on top of Kotlin, Java 21, OpenJFX 23, and GraalJS.
</p>

![The Console](https://namek.github.io/TheConsole/screenshots/ss1.png)

### Features:

* custom scripts to be called as commands (modern ES2023+ JavaScript via GraalJS, with Nashorn compatibility for legacy scripts)
* command aliasing
* **auto-reloading** of scripts when script file is modified
* command **invocation history** like in bash (keys UP, DOWN)
* run JavaScript one-liners *directly in shell* (do some math or whatever)
* separated JSON configuration for every script
* multiple **tabs** having separated JavaScript environments

### More features:
* modules in style of NodeJS
* scriptable argument/input/path completion
* scriptable [REPLs](https://en.wikipedia.org/wiki/Read%E2%80%93eval%E2%80%93print_loop), e.g. bash, zsh or whatever else can be connected through JavaScript

### Links

* [blogposts on NamekDev about development of this project](https://www.namekdev.net/topics/dailies/the-console/)
* [Trello - project planning](https://trello.com/b/4Ez5pAx7/the-console-2)
* [The Console - Proof of Concept](https://github.com/Namek/TheConsole_POC)
* [Scripting Documentation / Wiki](https://github.com/Namek/TheConsole/wiki)
* [Example Scripts & Modules](examples/README.md)
* [Slides for presentation at Daj Się Poznać 2016 in Microsoft](http://namekdev.net/presentations/TheConsole_DajSiePoznac2016/)

## Getting started

1. Latest released build can be found on [releases page](https://github.com/Namek/TheConsole/releases/).

2. To toggle visibility of The Console hit ``CTRL + ` `` or use the system tray icon (click on Windows/Linux to toggle; open the tray menu for **Show / Hide Console**, **Open Scripts Folder**, **Settings**, and **Exit**). (On macOS, grant Accessibility permission under **System Settings → Privacy & Security → Accessibility** for the global hotkey.)

3. The Console by itself can't do much besides running JavaScript. Put `.js` files in your scripts folder:
   * **Windows:** `%APPDATA%\TheConsole\scripts`
   * **macOS:** `~/Library/Application Support/TheConsole/scripts`
   * **Linux:** `~/.config/TheConsole/scripts`

   Every single `.js` file (which doesn't belong to a module) becomes a command name, e.g. `currency.js` can be called using the `currency` command.

### Keyboard shortcuts

* ``CTRL + ` `` — toggle console visibility (default global hotkey, configurable in Settings)
* `CTRL + ,` — open Settings window
* `CTRL + ALT + LEFT` / `RIGHT` — move console to previous / next screen
* `CTRL + ALT + SHIFT + 1..9` — move console to a specific numbered screen
* `TAB` — list / auto-complete commands and arguments
* `UP` / `DOWN` — navigate command history
* `CTRL + T` / `CTRL + W` — open / close tab
* `CTRL + PAGE UP` / `DOWN` — switch tab
* `CTRL + E` — reset active REPL to default command handler
* `CTRL + +` / `-` / `0` — increase / decrease / reset font size

## Build and run from sources

Requires **JDK 21** (Maven is bundled via Maven Wrapper).

* **Run tests:**
  ```sh
  ./mvnw test          # macOS / Linux
  .\mvnw.cmd test      # Windows
  ```
* **Run directly (dev):**
  ```sh
  ./mvnw compile exec:exec          # macOS / Linux
  .\mvnw.cmd compile exec:exec      # Windows
  ```
* **Build native installer (`jpackage` — bundles private Java 21 runtime, no Java required on target machine):**
  ```sh
  ./mvnw clean package -Pnative-installer          # macOS / Linux
  .\mvnw.cmd clean package -Pnative-installer      # Windows (requires WiX Toolset 3 on PATH)
  ```
  `jpackage` builds for the host OS/architecture only, so build each platform natively on that OS. Outputs land in `target/dist/`:
  * **Windows (x64):** `target/dist/TheConsole-<version>.msi` — installs per-user by default (no admin prompt), with directory chooser, Start Menu entry, optional Desktop shortcut, and a **Launch TheConsole** checkbox on finish. Override with `-Djpackage.installer.type=EXE` for an `.exe` installer or `-Djpackage.win.perUser=false` for a machine-wide install.
  * **macOS:** `target/dist/TheConsole-<version>.dmg` — drag-to-Applications disk image (override with `-Djpackage.installer.type=PKG` for `.pkg`). Note: JDK 21 `jpackage` requires macOS `CFBundleVersion` major `>= 1`, so `0.x.y` builds default to `1.0.0` on macOS (override with `-Djpackage.appVersion=<major.minor.patch>`).
  * **Linux:** `target/dist/theconsole_<version>_<arch>.deb` (override with `-Djpackage.installer.type=RPM`).

  *Unsigned builds:* On Windows, click **More info → Run anyway** if SmartScreen prompts. On macOS, after copying `TheConsole.app` to `/Applications`, clear the download quarantine attribute with `xattr -cr /Applications/TheConsole.app` if Gatekeeper blocks launch.

* **Build unpacked native app-image (`jpackage`):**
  ```sh
  ./mvnw clean package -Pnative-package          # macOS / Linux
  .\mvnw.cmd clean package -Pnative-package      # Windows
  ```
  Produces a self-contained app with bundled runtime in `target/dist/`:
  * **Windows:** `target/dist/TheConsole/TheConsole.exe`
  * **macOS:** `target/dist/TheConsole.app`
  * **Linux:** `target/dist/TheConsole/bin/TheConsole`

  Pass `-showOnStart` to display the window immediately on startup.


## APIs and help

Check out the [Wiki](../../wiki)!
