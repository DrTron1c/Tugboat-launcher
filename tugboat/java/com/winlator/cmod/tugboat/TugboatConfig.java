package com.winlator.cmod.tugboat;

import android.app.Activity;

import com.winlator.cmod.box86_64.Box86_64Preset;
import com.winlator.cmod.container.Container;
import com.winlator.cmod.core.DefaultVersion;
import com.winlator.cmod.core.WineInfo;

import org.json.JSONException;
import org.json.JSONObject;

/** Container and launch settings tuned for Tugboat's Boneventure (Unity 6, Direct3D 11, 64-bit). */
public final class TugboatConfig {
    public static final String CONTAINER_NAME = "Tugboat";
    public static final String GAME_FOLDER = "Tugboat";
    public static final String GAME_EXE = "Tugboat64.exe";
    public static final String SHORTCUT_NAME = "Tugboat";
    public static final int CONTROLS_PROFILE_ID = 4;

    /** Adreno GPUs: Mesa Turnip runs DXVK best. "System" uses the phone's own Qualcomm driver. */
    public static final String DRIVER_TURNIP = "turnip25.1.0";
    public static final String DRIVER_SYSTEM = "System";
    /** Newer Turnip (Mesa 26.2 stable) built into the app by CI; the id is its folder name. */
    public static final String DRIVER_TURNIP_NEW = "turnip26";

    public static boolean hasNewTurnip(android.content.Context context) {
        try (java.io.InputStream in = context.getAssets().open("graphics_driver/adrenotools-" + DRIVER_TURNIP_NEW + ".tzst")) {
            return true;
        }
        catch (java.io.IOException e) {
            return false;
        }
    }

    /** The fastest Turnip in this build. */
    public static String bestTurnip(android.content.Context context) {
        return hasNewTurnip(context) ? DRIVER_TURNIP_NEW : DRIVER_TURNIP;
    }

    /**
     * Turnip debug flags. Turnip's normal tiled (GMEM) rendering is kept: "sysmem" turned it off and
     * cost a lot of speed. The flicker fix is the one from the GTA IV port (LibertyRecompAndroid):
     * noubwc turns off Adreno image compression (striped frames), nolrz turns off Turnip's
     * low-resolution early depth test (black or flickering areas). Both cost a little speed.
     */
    public static String turnipDebug(boolean flickerFix) {
        return "TU_DEBUG=noconform" + (flickerFix ? ",noubwc,nolrz" : "");
    }

    /** The game is held to a steady 30 frames a second (DXVK's frame limiter): even pacing, less heat. */
    public static final int FRAME_RATE = 30;

    /** Second container: Wine built for ARM64EC. Wine and DXVK run natively; only the game's own x86-64 code goes through FEX. */
    public static final String ARM_CONTAINER_NAME = "Tugboat ARM64";
    public static final String ARM_WINE_VERSION = "proton-9.0-arm64ec";
    public static final String DXVK_X64 = "2.4.1-gplasync";
    public static final String DXVK_ARM64EC = "2.3.1-arm64ec-gplasync";

    public static String dxvkConfig(String version) {
        return "version=" + version + ",framerate=" + FRAME_RATE + ",maxDeviceMemory=0,async=1,asyncCache=1"
                + ",vkd3dVersion=" + DefaultVersion.VKD3D + ",vkd3dLevel=12_1";
    }

    public static JSONObject armContainerData(Activity activity) throws JSONException {
        JSONObject data = containerData(activity);
        data.put("name", ARM_CONTAINER_NAME);
        data.put("wineVersion", ARM_WINE_VERSION);
        data.put("emulator", "FEXCore");
        data.put("fexcoreVersion", DefaultVersion.FEXCORE);
        data.put("dxwrapperConfig", dxvkConfig(DXVK_ARM64EC));
        return data;
    }

    /**
     * The phone's fast cores: every core whose top clock is above the slowest cluster's (on a
     * Snapdragon 8 Gen 2 / Gen 3 that leaves out the small efficiency cores). Empty if unknown.
     */
    public static String fastCores() {
        int n = Runtime.getRuntime().availableProcessors();
        long[] max = new long[n];
        long lowest = Long.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(
                    "/sys/devices/system/cpu/cpu" + i + "/cpufreq/cpuinfo_max_freq"))) {
                max[i] = Long.parseLong(r.readLine().trim());
                lowest = Math.min(lowest, max[i]);
            }
            catch (Exception e) {
                return "";
            }
        }
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (int i = 0; i < n; i++) {
            if (max[i] > lowest) {
                if (sb.length() > 0) sb.append(',');
                sb.append(i);
                count++;
            }
        }
        return count >= 4 ? sb.toString() : "";
    }

    /** No DXVK overlay, esync on, flicker fix on. */
    public static final String ENV_VARS = "ZINK_DESCRIPTORS=lazy ZINK_DEBUG=compact MESA_SHADER_CACHE_DISABLE=false "
            + "MESA_SHADER_CACHE_MAX_SIZE=512MB mesa_glthread=true WINEESYNC=1 " + turnipDebug(true) + " "
            + "DXVK_HUD=0 MANGOHUD=0";

    /** DXVK 2.4.1 with GPL async: shaders compile in the background, so far less stutter. */
    public static final String DXVK_CONFIG = dxvkConfig(DXVK_X64);

    private TugboatConfig() {}

    public static String driverConfig(String driverId) {
        return "version=" + driverId + ";blacklistedExtensions=;maxDeviceMemory=0;adrenotoolsTurnip=1;frameSync=Normal";
    }

    /** Render height 720, width follows the screen's shape so the game fills it without stretching. */
    /**
     * The game is made for 4:3: it draws a 640x480 picture and, when the screen has another shape,
     * fits it with its own bars. That fitting breaks on screens narrower than 4:3 (the picture ends
     * up small in a corner), so the game always runs at exactly 4:3 and the app adds any bars.
     */
    public static int[] renderSize(Activity activity) {
        return RESOLUTIONS[resolutionIndex(activity)];
    }

    /**
     * Game resolutions, all 4:3. The size the game shows is copied from the GPU to the screen
     * every frame, and that copy is what slows the game down at larger sizes: at 320x240 it runs
     * smoothly (found on a Snapdragon 8 Gen 2). The X screen is set to this size too, so the game
     * can't start larger and its own Resolution option only offers this size or smaller.
     */
    public static final int[][] RESOLUTIONS = {{320, 240}, {480, 360}, {640, 480}, {960, 720}};
    public static final String[] RESOLUTION_NAMES = {
            "320 x 240: Fastest (smooth 30 fps)",
            "480 x 360: Balanced",
            "640 x 480: Sharp (the game's own detail)",
            "960 x 720: Sharpest (slow)"};
    public static final String PREF_RESOLUTION = "tugboat_resolution";

    public static int resolutionIndex(android.content.Context context) {
        int i = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).getInt(PREF_RESOLUTION, 0);
        return i >= 0 && i < RESOLUTIONS.length ? i : 0;
    }

    public static JSONObject containerData(Activity activity) throws JSONException {
        int[] size = renderSize(activity);
        JSONObject data = new JSONObject();
        data.put("name", CONTAINER_NAME);
        data.put("screenSize", size[0] + "x" + size[1]);
        data.put("envVars", ENV_VARS);
        data.put("graphicsDriver", Container.DEFAULT_GRAPHICS_DRIVER);
        data.put("graphicsDriverConfig", driverConfig(bestTurnip(activity)));
        data.put("dxwrapper", "dxvk");
        data.put("dxwrapperConfig", DXVK_CONFIG);
        data.put("audioDriver", Container.DEFAULT_AUDIO_DRIVER);
        data.put("wincomponents", Container.DEFAULT_WINCOMPONENTS);
        data.put("drives", Container.DEFAULT_DRIVES);
        data.put("showFPS", false);
        // Normal startup: Wine's controller services (winebus, winehid, PlugPlay) must run, or
        // Rewired, the game's input system, finds no controller. Winlator's default "Essential"
        // switches them off.
        data.put("startupSelection", Container.STARTUP_SELECTION_NORMAL);
        data.put("fullscreenStretched", false);
        data.put("box64Version", DefaultVersion.BOX64);
        data.put("box64Preset", Box86_64Preset.INTERMEDIATE);
        data.put("wineVersion", WineInfo.MAIN_WINE_VERSION.identifier());
        return data;
    }

    /** Unity player arguments: D3D11 only (the game ships only D3D11 shaders), fullscreen at the render size. */
    public static String execArgs(Activity activity) {
        return execArgs(renderSize(activity));
    }

    public static String execArgs(int[] size) {
        return "-force-d3d11 -screen-fullscreen 1 -screen-width " + size[0] + " -screen-height " + size[1];
    }
}
