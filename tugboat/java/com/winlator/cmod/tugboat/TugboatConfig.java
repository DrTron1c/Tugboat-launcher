package com.winlator.cmod.tugboat;

import android.app.Activity;
import android.util.DisplayMetrics;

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

    /**
     * Turnip debug flags. The flicker fix is the one from the GTA IV port (LibertyRecompAndroid):
     * noubwc turns off Adreno image compression (striped frames), nolrz turns off Turnip's
     * low-resolution early depth test (black or flickering areas). Both cost a little speed.
     */
    public static String turnipDebug(boolean flickerFix) {
        return "TU_DEBUG=noconform,sysmem" + (flickerFix ? ",noubwc,nolrz" : "");
    }

    /** No DXVK overlay, esync on, sysmem rendering for Turnip, flicker fix on. */
    public static final String ENV_VARS = "ZINK_DESCRIPTORS=lazy ZINK_DEBUG=compact MESA_SHADER_CACHE_DISABLE=false "
            + "MESA_SHADER_CACHE_MAX_SIZE=512MB mesa_glthread=true WINEESYNC=1 " + turnipDebug(true) + " "
            + "DXVK_HUD=0 MANGOHUD=0";

    /** DXVK 2.4.1 with GPL async: shaders compile in the background, so far less stutter. */
    public static final String DXVK_CONFIG = "version=2.4.1-gplasync,framerate=0,maxDeviceMemory=0,async=1,asyncCache=1"
            + ",vkd3dVersion=" + DefaultVersion.VKD3D + ",vkd3dLevel=12_1";

    private TugboatConfig() {}

    public static String driverConfig(String driverId) {
        return "version=" + driverId + ";blacklistedExtensions=;maxDeviceMemory=0;adrenotoolsTurnip=1;frameSync=Normal";
    }

    /** Render height 720, width follows the screen's shape so the game fills it without stretching. */
    public static int[] renderSize(Activity activity) {
        DisplayMetrics dm = new DisplayMetrics();
        activity.getWindowManager().getDefaultDisplay().getRealMetrics(dm);
        int longSide = Math.max(dm.widthPixels, dm.heightPixels);
        int shortSide = Math.max(1, Math.min(dm.widthPixels, dm.heightPixels));
        int height = 720;
        int width = Math.round(height * (float) longSide / shortSide);
        if (width % 2 != 0) width++;
        width = Math.max(960, Math.min(width, 1920));
        return new int[]{width, height};
    }

    public static JSONObject containerData(Activity activity) throws JSONException {
        int[] size = renderSize(activity);
        JSONObject data = new JSONObject();
        data.put("name", CONTAINER_NAME);
        data.put("screenSize", size[0] + "x" + size[1]);
        data.put("envVars", ENV_VARS);
        data.put("graphicsDriver", Container.DEFAULT_GRAPHICS_DRIVER);
        data.put("graphicsDriverConfig", driverConfig(DRIVER_TURNIP));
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
