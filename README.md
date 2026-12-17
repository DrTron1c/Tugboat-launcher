# Tugboat launcher

An Android app that runs **Tugboat's Boneventure** (Windows/Steam version) like a native mobile game: open the app and the game starts, with an on-screen gamepad.

It contains **no game files**. On first launch it asks you for your own copy of the game (the folder with `Tugboat64.exe`, or a `.zip` of it) and copies it into the app.

## How it works

The app is [Winlator Cmod](https://github.com/coffincolors/winlator) (Wine + Box64 + DXVK + Mesa Turnip) with:

- a Tugboat home screen that imports the game and starts it straight away,
- a Windows container tuned for this game (Unity 6, Direct3D 11): DXVK 2.4.1 GPL-async, Turnip, and a 4:3 picture (the game is made for 4:3 and its own fitting for other shapes breaks on narrow screens). A Resolution picker sets the game and X screen size: 320x240 (default, smooth), 480x360, 640x480 or 960x720. Every frame is copied from the GPU to the screen, and at the larger sizes that copy is what holds the frame rate down,
- a custom touch HUD in four styles, switchable from the home screen or the in-game pull-out menu (*HUD style*):
  - **Frame**: the game plays inside the window of the HUD art; buttons, triggers and the D-pad show pressed art, and the sticks move over their wells,
  - **Standard**: the same art as separate buttons over a full-screen game,
  - **Classic**: Winlator's own on-screen gamepad,
  - **Off**: no touch controls,
- controls through the game's own keyboard bindings (read from its input setup), so they work whether or not the game sees a gamepad. The touch HUD and any real controller press: left stick W A S D, right stick I J K L (pulsed for slow turns), A Space + Enter (jump, confirm), B 1 + Right Ctrl (weapon swap, skip/back), X F + Z (attack), Y E + X (interact), LB/LT Q and RB/RT R (menu tabs), Menu Esc (pause), View Right Ctrl (skip/back), D-pad arrow keys with up/down also turning the mouse wheel (camera zoom). When a real controller connects, the touch HUD turns off and the game goes full screen,
- a CRT screen filter that comes on with the Frame HUD,
- Xbox button icons in the game's prompts: a small patch to the game's own code (`gamepatch/`, applied on the device to your copy, recognised by its SHA-256, original kept as `.original`) shows the Xbox button that sends each key, e.g. Y for interact, A for jump, X for attack,
- an offline Steam layer (`steamshim/`, built with clang): the game keeps its saves in Steam Cloud and won't load a level without Steam, which can't run on Android. A small stand-in for its `steam_api64.dll` keeps those saves as files in `AppData\Roaming\TugboatSaves` and answers every other Steam call with nothing. It doesn't fake ownership or achievements. The game's own DLL is kept as `steam_api64.dll.steam-original`,
- leaving the game and coming back: while the game runs, a "Tugboat is running" notification (a foreground service) keeps Android from closing the app when another app is opened; the first Play asks once to let Tugboat run in the background (HyperOS battery saver), and a home-screen button shows that setting. If Android re-creates the game screen anyway, left-over game processes are closed before the game starts again. A lost GL context is rebuilt. "Save game logs" includes `tugboat-events.log` (leaving/returning, how long, whether the game was still running) and the app's Android log,
- a GPU driver picker: **Turnip 26.2** (newest stable Mesa Turnip, fetched from whitebelyash/freedreno_turnip-CI and built into the app at build time; default), Turnip 25.1, or the phone's own Qualcomm driver,
- two engines: **ARM64EC** (default; Proton 9 built for ARM64EC with FEX: Wine and DXVK 2.3.1 run natively and only the game's own x86-64 code is translated) and **x86-64** (everything through Box64, fast preset; Stable mode uses Box64's safe preset). The ARM64EC container shares the game folder and saves with the main one through links,
- speed settings: a steady 30 fps (DXVK frame limiter), the game kept on the phone's fast CPU cores, Turnip's normal tiled rendering (no `sysmem`), an optional FPS counter,
- the full Winlator settings under *Advanced settings*.

The package name stays `com.winlator.cmod` because Winlator's system image depends on it, so this app can't be installed next to Winlator Cmod.

## Building

`.github/workflows/build.yml` fetches the pinned Cmod source, adds the system image from Cmod's release APK, applies `tugboat/apply.py`, builds and signs the APK, and publishes it as the `latest` release.

`signing/tugboat.jks` is a public signing key so updates install over each other (password `tugboat-launcher`). Anyone could sign with it: set `TUGBOAT_KEYSTORE` / `TUGBOAT_KEYSTORE_PASSWORD` in the workflow to use a private key.

## HUD art

`skin-src/` has the source images and `make_skin.py`, which cuts them into the HUD sprites and layout in `tugboat/assets/tugboat_skin/` (`python3 make_skin.py`, needs OpenCV and NumPy).

## Credits

Winlator by brunodev85, Winlator Cmod by coffincolors, Wine, Box64/Box86 by ptitSeb, Mesa Turnip, DXVK, VKD3D. Tugboat's Boneventure is by Albino Moose Games; this project is unofficial and not affiliated with them.
