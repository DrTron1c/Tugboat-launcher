# Tugboat launcher

An Android app that runs **Tugboat's Boneventure** (Windows/Steam version) like a native mobile game: open the app and the game starts, with an on-screen gamepad.

It contains **no game files**. On first launch it asks you for your own copy of the game (the folder with `Tugboat64.exe`, or a `.zip` of it) and copies it into the app.

## How it works

The app is [Winlator Cmod](https://github.com/coffincolors/winlator) (Wine + Box64 + DXVK + Mesa Turnip) with:

- a Tugboat home screen that imports the game and starts it straight away,
- a Windows container tuned for this game (Unity 6, Direct3D 11): DXVK 2.4.1 GPL-async, Turnip, render size matched to your screen,
- a touch gamepad layout (left stick to move, swipe area for the camera, ABXY, bumpers, triggers, Start/Back),
- a quick switch between the Turnip and Qualcomm GPU drivers,
- the full Winlator settings under *Advanced settings*.

The package name stays `com.winlator.cmod` because Winlator's system image depends on it, so this app can't be installed next to Winlator Cmod.

## Building

`.github/workflows/build.yml` fetches the pinned Cmod source, adds the system image from Cmod's release APK, applies `tugboat/apply.py`, builds and signs the APK, and publishes it as the `latest` release.

`signing/tugboat.jks` is a public signing key so updates install over each other (password `tugboat-launcher`). Anyone could sign with it: set `TUGBOAT_KEYSTORE` / `TUGBOAT_KEYSTORE_PASSWORD` in the workflow to use a private key.

## Credits

Winlator by brunodev85, Winlator Cmod by coffincolors, Wine, Box64/Box86 by ptitSeb, Mesa Turnip, DXVK, VKD3D. Tugboat's Boneventure is by Albino Moose Games; this project is unofficial and not affiliated with them.
