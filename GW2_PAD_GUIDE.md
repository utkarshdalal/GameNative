# Guild Wars 2 bottom-screen pad for the AYN Thor

An unofficial fork of [GameNative](https://github.com/utkarshdalal/GameNative) that turns the AYN Thor's second (bottom) screen into a Guild Wars 2 companion while the game runs on the top screen: buttons for your skills and menus, a live map that follows your character, mounts, world boss timers, a mouse and keyboard, and the GW2 wiki.

> **Not affiliated with ArenaNet, NCSOFT, AYN or the GameNative project.** Guild Wars 2 and all related names and images are trademarks of ArenaNet / NCSOFT. This project includes no game files.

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
| **Wiki** | The real GW2 wiki with back/forward/home, a search box, and quick links for your current map, area, profession and mount. |
| **⚙ Settings** | Keybinds, edit any button, vibration strength, screenshot folder, and help. |

While you're logging in, at character select, on character creation or on a loading screen, the pad shows a waiting screen. From there you can open a mouse or keyboard panel and minimize it again.

---

## Requirements

- An **AYN Thor** (or another dual-screen Android device that GameNative can use as an external display).
- **Guild Wars 2** installed in GameNative (Steam, or the standalone client).
- To build the app yourself: a computer with **Git** and **JDK 17** (Android Studio includes one), plus about 15 GB of free disk space.

This builds as a separate app called **GameNative GW2** (`app.gamenative.gw2pad`), so it installs **next to** the official GameNative instead of replacing it. Its games and containers are separate from the official app.

---

## 1. Build the app

Run these one at a time in a terminal:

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

When it says **BUILD SUCCESSFUL**, the APK is in:

```
app/build/outputs/apk/legacy/release/
```

On Windows, use `gradlew.bat` instead of `./gradlew`.

**If the build fails**

- *Out of disk space:* free up space, then run the build again.
- *"Could not lock" or lint errors:* run `./gradlew --stop`, then run the build command again.
- *To update later:* `git pull origin gw2pad`, then run the build again and install the new APK over the old one. Your settings and containers are kept.

---

## 2. Install and set up GW2

1. Copy the APK to the Thor, open it, and install. It appears as **GameNative GW2**.
2. Install Guild Wars 2 in it the same way as in normal GameNative.
3. Open the game's **container settings**:
   - **Controller → External Display Input:** choose **Guild Wars 2 button pad**.
   - **Display server:** use **X11**. Gamescope closes GW2 on start.
   - Turn on **Write to external storage** if you want your install kept outside the app.
4. Launch GW2. The pad appears on the bottom screen and shows "Waiting for your character" until you're in the world.

> The first launch can sit on **"Handling DRM"** for a while. The app gives up after 150 seconds and continues.

---

## 3. Keybinds

The pad presses keys the same way your controller does, so its buttons need to match your GW2 keybinds.

- **Built-in binds:** the pad ships with a keybind file made for the Thor's controller. On first launch it copies it into GW2's `InputBinds` folder as **"AYN Thor GW2 Controller (v4).xml"**. In GW2, open **Options → Control Options → Load** and pick that file.
- **Your own binds:** after changing keys in GW2, open the pad's **⚙ → Keybinds → Load** to use the newest binds GW2 saved.
- **Fix a single button:** **⚙ → Edit buttons**, tap the button, then either pick a different action or use **Set exact keys** to choose Ctrl/Shift/Alt plus any key.
- **Menus missing from your binds file** use GW2's default keys (for example O for Black Lion Trading and Y for Contacts). The PvP panel has no default key, so give it one with **Set exact keys**.

### Mounts

GW2 doesn't bind individual mounts by default. The pad sends **Ctrl+Alt+1 to 9**:

| Key | Mount | Key | Mount |
|---|---|---|---|
| Ctrl+Alt+1 | Raptor | Ctrl+Alt+6 | Roller Beetle |
| Ctrl+Alt+2 | Springer | Ctrl+Alt+7 | Warclaw |
| Ctrl+Alt+3 | Skimmer | Ctrl+Alt+8 | Skyscale |
| Ctrl+Alt+4 | Jackal | Ctrl+Alt+9 | Siege Turtle |
| Ctrl+Alt+5 | Griffon | | |

To bind them, open **Control Options** in GW2, click a mount's key slot, then tap that mount on the pad's **Mounts** tab.

---

## 4. Using it

- **Status line:** the line at the bottom of the pad shows what each tap sent and where that key came from. Use it when something doesn't work.
- **Quick phrases:** pick a channel, then tap a phrase. The pad opens chat, waits until GW2 confirms the chat box is open (so letters never trigger skills), types the phrase and sends it. Turn **Send right away** off to check a phrase before sending. Whisper types `/w , phrase` and leaves the cursor where the name goes.
- **Screenshot** saves **both screens as one image**. If Android won't allow your chosen folder, it saves to `Android/media/app.gamenative.gw2pad/GW2 Pad` instead, which still shows in your gallery.
- **Vibration** can be set to off, light, medium or strong in ⚙.

---

## How it works (and what it doesn't do)

- **Position, map and mount** come from GW2's **MumbleLink**, the official live data feed that overlays such as Blish HUD and TacO use. A small helper (`gw2pad_mumble.exe`, source in `tools/gw2pad-mumble/`) runs inside Wine and copies that data to the pad.
- **Map tiles, waypoints, hearts, mount pictures and the wiki** come from GW2's public API, tile server and wiki over the internet.
- **Buttons send ordinary key presses, one action per tap.** There are no macros and no automation.
- The pad **never reads or changes the game's memory or files**, apart from copying the keybind file into GW2's `InputBinds` folder on first launch.
- **Health, endurance and XP aren't on the pad.** GW2 doesn't share them through any official channel.
- **Login, character select, character creation and loading screens look the same to the pad**, because GW2 sends no live data on any of them. So the waiting screen uses timing to guess which one you're on.

---

## Troubleshooting

| Problem | Try |
|---|---|
| A button does nothing or the wrong thing | Check the status line, then **⚙ → Edit buttons → Set exact keys**. |
| Map shows the wrong place or nothing | Make sure you're in the world, not on a loading screen. Double-tap the map for a debug readout. |
| A mount says LOCKED but you own it | Bind its Ctrl+Alt key in GW2 (see Mounts), then ride it once. |
| Chat phrase says "Chat didn't open" | Make sure **Enter** opens chat in your GW2 keybinds. |
| Pad stuck on "Travelling…" | It switches to the character-select screen after about 25 seconds. Logging out with the pad's **Log out** button switches it immediately. |
| Screenshot saved somewhere unexpected | The status line shows exactly where it went. |

---

## Credits and license

- Built on **[GameNative](https://github.com/utkarshdalal/GameNative)** by Utkarsh Dalal and contributors, which is based on Winlator.
- Licensed under the **GNU GPL v3**, like GameNative. See [LICENSE](LICENSE). If you share a modified APK, you must also share its source code.
- Guild Wars 2 content comes from ArenaNet's public API and wiki. This is a non-commercial fan project.
