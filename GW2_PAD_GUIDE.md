# Guild Wars 2 bottom-screen pad for the AYN Thor

An unofficial fork of [GameNative](https://github.com/utkarshdalal/GameNative) that turns the AYN Thor's second (bottom) screen into a Guild Wars 2 companion while the game runs on the top screen: buttons for your skills and menus, a live map that follows your character, mounts, world boss timers, a mouse and keyboard, and the GW2 wiki.

> **Not affiliated with ArenaNet, NCSOFT, AYN or the GameNative project.** Guild Wars 2 and all related names and images are trademarks of ArenaNet / NCSOFT. This project includes no game files.

<p align="center">
  <img src="docs/gw2pad/main.png" width="32%" alt="Main tab">
  <img src="docs/gw2pad/menu.png" width="32%" alt="Menu tab">
  <img src="docs/gw2pad/map.png" width="32%" alt="Map tab">
</p>

*Pictures are illustrations of the pad's layout. On the device, the map uses the real GW2 map and the mount buttons show the official mount pictures.*

**Contents:** [Download](#1-download-the-app) · [Set up the container](#2-set-up-gw2-in-the-app) · [Controller layout](#3-set-up-the-thors-controller) · [GW2 keybinds](#4-set-up-gw2s-keybinds) · [Mounts](#5-bind-the-mounts) · [Using the pad](#6-using-the-pad) · [Troubleshooting](#troubleshooting) · [Building it yourself](#building-it-yourself)

---

## What's on the pad

| Tab | What it does |
|---|---|
| **Main** | Skills 1–5, Dodge, Heal, Utilities, Elite and Weapon Swap down both sides, the live map in the middle with F1–F5 under it, and a row of everyday buttons (Action cam, Mount, Autorun, Special, Interact, Inventory, Hero, Full map). |
| **Menu** | GW2's windows grouped by kind: Hero, Inventory, Wizard's Vault, Contacts, Party, Guild, Mail, Black Lion Trading, World vs World, Options, Hide UI, Log out and Screenshot. Each button shows the key it presses. |
| **Map** | Full-size live map with real GW2 map tiles, your position and facing, a view cone, a fading trail, area names and heart tasks. Tap a waypoint or heart to see its name. |
| **World** | Movement and utility actions, targeting and camera (next/previous enemy, nearest ally, about face, zoom) and squad markers. |
| **Mounts** | Every mount with its official picture. The mount you're riding is outlined in gold. A mount that doesn't come out is marked **LOCKED**. |
| **Bosses** | World boss timers, counting down to the next spawns. |
| **Input** | **Mouse:** a trackpad with adjustable cursor speed and a big mouse (left click, right click, scroll). **Keyboard and chat:** chat channel picker, quick phrases you can edit, and a keyboard. |
| **Wiki** | The real GW2 wiki with back/forward/home, a search box, and quick links for your current map, profession and mount. |
| **⚙ Settings** | Keybinds, edit any button, vibration strength, screenshot folder, and help. |

While you're logging in, at character select, on character creation or on a loading screen, the pad shows a waiting screen. From there you can open a mouse or keyboard panel and minimize it again.

<p align="center">
  <img src="docs/gw2pad/world.png" width="24%" alt="World tab">
  <img src="docs/gw2pad/mounts.png" width="24%" alt="Mounts tab">
  <img src="docs/gw2pad/bosses.png" width="24%" alt="Bosses tab">
  <img src="docs/gw2pad/wiki.png" width="24%" alt="Wiki tab">
</p>
<p align="center">
  <img src="docs/gw2pad/input.png" width="24%" alt="Input tab, mouse">
  <img src="docs/gw2pad/keyboard.png" width="24%" alt="Input tab, keyboard and chat">
  <img src="docs/gw2pad/settings.png" width="24%" alt="Settings">
  <img src="docs/gw2pad/waiting.png" width="24%" alt="Waiting screen">
</p>

---

## Requirements

- An **AYN Thor** (or another dual-screen Android device that GameNative can use as an external display).
- **Guild Wars 2** installed in GameNative (Steam, or the standalone client).

The app installs as **GameNative GW2** (`app.gamenative.gw2pad`), **next to** the official GameNative instead of replacing it. Its games and containers are separate from the official app, so you'll install GW2 in it once.

---

## 1. Download the app

1. On the Thor, open the **[latest release](../../releases/latest)** and download the `.apk` file.
2. Open the downloaded file and tap **Install**. If Android asks, allow installing apps from your browser or file manager.
3. **To update later:** download the newer `.apk` and install it over the old one. Your settings, containers and GW2 install are kept. **Don't uninstall first**, or you'll lose your GW2 install unless it's on external storage.

> Prefer to build it yourself? See [Building it yourself](#building-it-yourself). An APK you build is signed with your computer's key. To switch between a downloaded APK and your own build, you have to uninstall first.

---

## 2. Set up GW2 in the app

1. Open **GameNative GW2** and install Guild Wars 2 the same way as in normal GameNative.
2. Open GW2's **container settings** (long-press the game, or the settings on its page):
   - **Controller → External Display Input:** choose **Guild Wars 2 button pad**.
   - **Display server:** choose **X11**. Gamescope closes GW2 on start.
   - Turn on **Write to external storage** if you want the GW2 install kept outside the app. That way it survives an uninstall.
3. Launch GW2. The pad appears on the bottom screen and shows **"Waiting for your character"** until you're in the world.

> The first launch can sit on **"Handling DRM"** for a while. The app gives up after 150 seconds and continues.

---

## 3. Set up the Thor's controller

The Thor's buttons are turned into keyboard and mouse presses by GameNative's **physical controller layout**. Set it once, and the controller and the pad will use the same keys.

1. Launch GW2 from GameNative GW2.
2. Open GameNative's in-game menu and choose **Edit Physical Controller**.
3. Set each control as below, then save.

| Thor control | Bind to in GameNative | What it does in GW2 |
|---|---|---|
| Left stick ↑ / ↓ / ← / → | `W` / `S` / `A` / `D` | Move |
| Right stick | Relative Mouse | Move the camera in Action Camera mode |
| L3 (press left stick) | Mouse Right Click | Right-click |
| R3 (press right stick) | Mouse Left Click | Left-click |
| LT | Left Ctrl | Weapon skill modifier |
| RT | Left Shift | Utility skill modifier |
| LB | Left Alt | Part of the fifth utility combo |
| RB | `P` | Part of the fifth utility combo |
| A | `E` | Interact |
| B | `Space` | Jump |
| Y | `Q` | Swap weapons |
| X | `G` | Mount/dismount selected mount |
| D-pad Right | `6` | First skill on the utility bar with RT |
| D-pad Down | `7` | Second skill on the utility bar with RT |
| D-pad Left | `8` | Third skill on the utility bar with RT |
| D-pad Up | `9` | Fourth skill on the utility bar with RT |
| Select | `C` | Toggle Action Camera |
| Start | `Esc` | Escape/menu |

**How the combos work with the keybind file in step 4**

| Hold | Then press | GW2 action |
|---|---|---|
| LT (Ctrl) | A / B / Y / X / RB | Weapon skills 1–5 (weapon skill 5 also works with LT + RT) |
| RT (Shift) | A / B / Y / X / RB | Profession skills F1–F5 |
| RT (Shift) | D-pad Right / Down / Left / Up | Heal, Utility 1, Utility 2, Utility 3 |
| LB (Alt) | RB | Elite skill |
| LB (Alt) | A / B / X / Y | Special Action, Skyscale Leap, Conjured Doorway, About Face |

Actions on keys the controller doesn't have, like fishing, the skiff, the Jade Bot and rift scanning, are on the pad's **World** tab.

---

## 4. Set up GW2's keybinds

GW2 has to know which keys do what. The keybind file that matches the controller layout above is included here: **[AYN_Thor_GW2_Controller_v4.xml](docs/gw2pad/AYN_Thor_GW2_Controller_v4.xml)**.

GW2 only lets you load keybind files that are inside its own `InputBinds` folder in the container. There are two ways to get the file there.

### Option A: automatic (easiest)

When you launch GW2 with the pad turned on, the app copies its built-in keybind file into GW2's `InputBinds` folder as **"AYN Thor GW2 Controller (v4).xml"**. It's the same file as the download above. You only need to load it in GW2:

1. In GW2, open **Options (F11) → Control Options**.
2. At the bottom, click **Load** (the folder icon).
3. Pick **AYN Thor GW2 Controller (v4)** and confirm.

### Option B: install the file yourself

Use this to install the downloadable file above, or a keybind file of your own.

1. Download the `.xml` file on the Thor so it's in your **Download** folder.
2. Launch GW2 once from GameNative GW2, so its folders exist.
3. On the pad, open **⚙ → Keybinds → Install a keybind file from Download → Install**. The pad copies the newest GW2 keybind file from Download into the container at `C:\users\xuser\Documents\Guild Wars 2\InputBinds\`, and starts using it for its own buttons too.
4. In GW2, open **Options → Control Options → Load** and pick the file.

> **After an app update**, load **AYN Thor GW2 Controller (v4)** in GW2 again. Updates can change the file, and GW2 only reads it when you load it.

> If the pad says it can't read Download, open Android **Settings → Apps → GameNative GW2 → Permissions** and allow access to files.

### Keeping the pad in sync

- **After changing keys in GW2:** open the pad's **⚙ → Keybinds → Load** to use the newest binds GW2 saved.
- **To fix one button:** turn on **⚙ → Edit buttons**, tap the button, then pick another action or use **Set exact keys** to choose Ctrl/Shift/Alt plus any key.
- **Menus that aren't in the keybind file** use GW2's default keys, for example M for the map, O for Black Lion Trading and Y for Contacts. The PvP panel has no default key, so give it one with **Set exact keys**.

---

## 5. Bind the mounts

GW2 doesn't bind individual mounts by default. The pad's Mounts tab sends **Ctrl+Alt+1 to 9**:

| Key | Mount | Key | Mount |
|---|---|---|---|
| Ctrl+Alt+1 | Raptor | Ctrl+Alt+6 | Roller Beetle |
| Ctrl+Alt+2 | Springer | Ctrl+Alt+7 | Warclaw |
| Ctrl+Alt+3 | Skimmer | Ctrl+Alt+8 | Skyscale |
| Ctrl+Alt+4 | Jackal | Ctrl+Alt+9 | Siege Turtle |
| Ctrl+Alt+5 | Griffon | | |

1. In GW2, open **Options → Control Options** and scroll to the mount section.
2. Click the key slot for a mount, for example Raptor.
3. While GW2 waits for a key, tap that mount on the pad's **Mounts** tab. GW2 records Ctrl+Alt+1.
4. Repeat for each mount you own.

A mount you don't own, or haven't bound yet, shows **LOCKED** after you tap it. The mark clears the first time you ride that mount.

---

## 6. Using the pad

- **Status line:** the line at the bottom of the pad shows what each tap sent and where that key came from. Check it when something doesn't work.
- **Quick phrases** (Input → Keyboard and chat): pick a channel, then tap a phrase. The pad opens chat, waits until GW2 confirms the chat box is open (so letters never trigger skills), types the phrase and sends it.
  - **Send right away:** turn it off to check a phrase before sending.
  - **Whisper:** types `/w , phrase` and leaves the cursor where the name goes.
  - **Edit phrases:** change, add or delete your phrases.
- **Mouse** (Input → Mouse): drag on the trackpad to move the cursor and tap it to click. L and R stay held while your finger is down, so you can drag items. Use **−** and **+** to change the cursor speed.
- **Screenshot** (Menu tab): saves **both screens as one image**. If Android won't allow your chosen folder, it saves to `Android/media/app.gamenative.gw2pad/GW2 Pad` instead, which still shows in your gallery.
- **Vibration:** set it to off, light, medium or strong in ⚙.
- **Waiting screen:** while logging in, at character select or creation, and on loading screens, tap **Mouse** or **Keyboard** for a panel, and **Minimize** to hide it again.

---

## How it works (and what it doesn't do)

- **Position, map and mount** come from GW2's **MumbleLink**, the official live data feed that overlays such as Blish HUD and TacO use. A small helper (`gw2pad_mumble.exe`, source in `tools/gw2pad-mumble/`) runs inside Wine and copies that data to the pad.
- **Map tiles, waypoints, hearts, mount pictures and the wiki** come from GW2's public API, tile server and wiki over the internet.
- **Buttons send ordinary key presses, one action per tap.** There are no macros and no automation.
- The pad **never reads or changes the game's memory**. The only files it changes are keybind files, copied into GW2's `InputBinds` folder.
- **Health, endurance and XP aren't on the pad.** GW2 doesn't share them through any official channel.
- **Login, character select, character creation and loading screens look the same to the pad**, because GW2 sends no live data on any of them. The waiting screen uses timing to guess which one you're on.

Third-party tools are used at your own risk under ArenaNet's rules. This pad only sends normal key presses, one action per tap, like a keyboard.

---

## Troubleshooting

| Problem | Try |
|---|---|
| A button does nothing or the wrong thing | Check the status line, then **⚙ → Edit buttons → Set exact keys**. |
| Controller and pad disagree | Make sure GW2 has the same keybind file loaded that the pad uses (**⚙ → Keybinds** shows which one). |
| Map shows the wrong place or nothing | Make sure you're in the world, not on a loading screen. Double-tap the map for a debug readout. |
| A mount says LOCKED but you own it | Bind its Ctrl+Alt key in GW2 (see [Mounts](#5-bind-the-mounts)), then ride it once. |
| Chat phrase says "Chat didn't open" | Make sure **Enter** opens chat in your GW2 keybinds. |
| Pad stuck on "Travelling…" | It switches to the character-select screen after about 25 seconds. Logging out with the pad's **Log out** button switches it immediately. |
| GW2 closes right after starting | Set **Display server** to **X11** in the container settings. |
| Screenshot saved somewhere unexpected | The status line shows exactly where it went. |

---

## Building it yourself

You need **Git**, **JDK 17** (Android Studio includes one) and about 15 GB of free disk space. Run these one at a time:

```
git clone https://github.com/kabirzaid05-tech/GameNativeAynThorGW2.git
```

```
cd GameNativeAynThorGW2
```

```
git checkout gw2pad
```

```
./gradlew assembleLegacyRelease --no-build-cache -x lintVitalAnalyzeLegacyRelease -x lintVitalReportLegacyRelease -x lintVitalLegacyRelease
```

When it says **BUILD SUCCESSFUL**, the APK is in `app/build/outputs/apk/legacy/release/`. On Windows, use `gradlew.bat` instead of `./gradlew`.

- **Out of disk space:** free up space, then run the build again.
- **"Could not lock" or lint errors:** run `./gradlew --stop`, then run the build again.
- **To update:** `git pull origin gw2pad`, then build again.

---

## Credits and license

- Built on **[GameNative](https://github.com/utkarshdalal/GameNative)** by Utkarsh Dalal and contributors, which is based on Winlator.
- Licensed under the **GNU GPL v3**, like GameNative. See [LICENSE](LICENSE). If you share a modified APK, you must also share its source code.
- Guild Wars 2 content comes from ArenaNet's public API and wiki. This is a non-commercial fan project.
