package com.winlator.cmod.tugboat;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.hardware.input.InputManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.SparseArray;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.preference.PreferenceManager;

import com.winlator.cmod.XServerDisplayActivity;
import com.winlator.cmod.inputcontrols.Binding;
import com.winlator.cmod.inputcontrols.ControllerManager;
import com.winlator.cmod.inputcontrols.ControlsProfile;
import com.winlator.cmod.inputcontrols.InputControlsManager;
import com.winlator.cmod.renderer.EffectComposer;
import com.winlator.cmod.renderer.effects.CRTEffect;
import com.winlator.cmod.widget.XServerView;
import com.winlator.cmod.widget.InputControlsView;
import com.winlator.cmod.winhandler.WinHandler;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Tugboat's touch HUD, drawn from the user's art (assets/tugboat_skin).
 *
 * HUD styles: Frame (the game sits in the frame's window), Standard (separate buttons over a
 * full-screen game), Classic (Winlator's own buttons) and Off. Every style but Off drives
 * Winlator's virtual gamepad, which Wine's XInput layer shows to the game as an Xbox controller.
 * When a physical controller is connected the touch HUD switches off and the game fills the
 * screen; it comes back when the controller disconnects.
 */
public final class TugboatSkin {
    private static final String TAG = "TugboatSkin";
    public static final int HUD_FRAME = 0;
    public static final int HUD_STANDARD = 1;
    public static final int HUD_CLASSIC = 2;
    public static final int HUD_OFF = 3;
    public static final String PREF_HUD = "tugboat_hud";
    public static final String[] HUD_NAMES = {
            "Frame (game in the middle)",
            "Standard (buttons over the game)",
            "Classic (Winlator buttons)",
            "Off (no touch controls)"
    };
    /** Width / height of the frame art's game window (see skin.json "game"). */
    public static final float FRAME_WINDOW_ASPECT = 808f / 669f;

    private static HudView current;

    private static long pausedAt;

    public static void onAppPause() {
        pausedAt = android.os.SystemClock.elapsedRealtime();
        TugboatKeepAlive.TugboatEvents.log("left the app; game processes: " + com.winlator.cmod.core.ProcessHelper.listRunningWineProcesses().size());
        HudView v = current;
        if (v != null) v.onAppPause();
    }

    public static void onAppResume() {
        long away = pausedAt == 0 ? 0 : (android.os.SystemClock.elapsedRealtime() - pausedAt) / 1000;
        int alive = com.winlator.cmod.core.ProcessHelper.listRunningWineProcesses().size();
        TugboatKeepAlive.TugboatEvents.log("back in the app after " + away + " s; game processes: " + alive
                + (alive == 0 ? "  <-- the game was closed while away" : ""));
        HudView v = current;
        if (v != null) v.onAppResume();
    }

    // What each control presses, from the game's own key bindings (its Rewired keyboard map) and the
    // button the game gives each action on a gamepad:
    //   move W A S D, camera I J K L, jump Space, interact E, attack F, weapon swap 1, pause Esc,
    //   confirm / select choice Enter, skip / back Right Ctrl, tab left Q, tab right R, menu extras Z / X,
    //   camera zoom mouse wheel, menus also arrow keys.
    private static final Map<String, Binding[]> BUTTON_KEYS = new HashMap<>();
    static {
        BUTTON_KEYS.put("a", new Binding[]{Binding.KEY_SPACE, Binding.KEY_ENTER});   // jump; confirm, select choice
        BUTTON_KEYS.put("b", new Binding[]{Binding.KEY_1, Binding.KEY_CTRL_R});      // weapon swap; skip, back
        BUTTON_KEYS.put("x", new Binding[]{Binding.KEY_F, Binding.KEY_Z});           // attack; menu extra 1
        BUTTON_KEYS.put("y", new Binding[]{Binding.KEY_E, Binding.KEY_X});           // interact; menu extra 2
        BUTTON_KEYS.put("lb", new Binding[]{Binding.KEY_Q});                          // menu tab left
        BUTTON_KEYS.put("lt", new Binding[]{Binding.KEY_Q});
        BUTTON_KEYS.put("rb", new Binding[]{Binding.KEY_R});                          // menu tab right
        BUTTON_KEYS.put("rt", new Binding[]{Binding.KEY_R});
        BUTTON_KEYS.put("menu", new Binding[]{Binding.KEY_ESC});                      // pause
        BUTTON_KEYS.put("view", new Binding[]{Binding.KEY_CTRL_R});                   // skip, back
    }
    /** up, right, down, left */
    private static final Binding[] MOVE_KEYS = {Binding.KEY_W, Binding.KEY_D, Binding.KEY_S, Binding.KEY_A};
    private static final Binding[] CAMERA_KEYS = {Binding.KEY_I, Binding.KEY_L, Binding.KEY_K, Binding.KEY_J};
    private static final Binding[] DPAD_KEYS = {Binding.KEY_UP, Binding.KEY_RIGHT, Binding.KEY_DOWN, Binding.KEY_LEFT};
    private static final int TOUCH = 0, PAD = 1;

    /** A real controller's buttons, turned into the game's keys. Called first by the game screen. */
    public static boolean onPhysicalKey(KeyEvent event) {
        HudView hud = current;
        return hud != null && hud.physicalKey(event);
    }

    /** A real controller's sticks, triggers and D-pad, turned into the game's keys. */
    public static boolean onPhysicalMotion(MotionEvent event) {
        HudView hud = current;
        return hud != null && hud.physicalMotion(event);
    }

    static boolean isGamepadDevice(InputDevice device) {
        if (device == null || device.isVirtual()) return false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !device.isExternal()) return false; // built into the phone
        int sources = device.getSources();
        boolean gamepad = (sources & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD;
        boolean joystick = (sources & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
        if (!gamepad && !joystick) return false;
        boolean[] keys = device.hasKeys(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B);
        boolean stick = device.getMotionRange(MotionEvent.AXIS_X, InputDevice.SOURCE_JOYSTICK) != null
                && device.getMotionRange(MotionEvent.AXIS_Y, InputDevice.SOURCE_JOYSTICK) != null;
        return keys[0] && keys[1] && (stick || gamepad);
    }

    private TugboatSkin() {}

    public static int hudStyle(Context context) {
        int mode = PreferenceManager.getDefaultSharedPreferences(context).getInt(PREF_HUD, HUD_FRAME);
        return mode < HUD_FRAME || mode > HUD_OFF ? HUD_FRAME : mode;
    }

    public static void setHudStyle(Context context, int mode) {
        PreferenceManager.getDefaultSharedPreferences(context).edit().putInt(PREF_HUD, mode).apply();
    }

    /**
     * The first connected game controller, or null. Strict on purpose: Winlator's own check also
     * accepts keyboards and the tablet's built-in keys (their "button" source bit overlaps the
     * gamepad one), which switched the touch HUD off with no controller in sight.
     */
    public static InputDevice physicalController() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice device = InputDevice.getDevice(id);
            if (isGamepadDevice(device)) return device;
        }
        return null;
    }

    /**
     * Called by the Tugboat screen before each launch: puts the Tugboat controls profile in place
     * (Winlator only copies bundled profiles on a fresh install, never adds new ones) and turns off
     * Winlator's "hide the controls after 5 seconds without a touch".
     */
    public static void prepare(Context context) {
        try {
            new InputControlsManager(context).getProfiles(); // lets Winlator copy its own profiles first
            File target = ControlsProfile.getProfileFile(context, TugboatConfig.CONTROLS_PROFILE_ID);
            try (InputStream in = context.getAssets().open("inputcontrols/profiles/controls-" + TugboatConfig.CONTROLS_PROFILE_ID + ".icp");
                 OutputStream out = new FileOutputStream(target)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
        }
        catch (Exception e) {
            Log.e(TAG, "prepare profile", e);
        }
        PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putBoolean("touchscreen_timeout_enabled", false)
                .apply();
    }

    public static boolean hasPhysicalController() {
        return physicalController() != null;
    }

    /** Game resolution for a launch: always 4:3, the shape the game is made for (see TugboatConfig.renderSize). */
    public static int[] launchRenderSize(android.app.Activity activity) {
        return TugboatConfig.renderSize(activity);
    }

    /** Winlator's own overlay stays out of the way (no drawing, no touches) while the skin is up. */
    public static boolean hidesClassic(InputControlsView view) {
        HudView hud = current;
        return hud != null && hud.icv == view && hud.skinActive();
    }

    public static void install(XServerDisplayActivity activity, FrameLayout root, View xServerView, View touchpadView, InputControlsView icv) {
        try {
            HudView hud = new HudView(activity, xServerView, touchpadView, icv);
            root.addView(hud, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            current = hud;
            hud.start();
        }
        catch (Exception e) {
            Log.e(TAG, "HUD skin unavailable", e);
            Toast.makeText(activity, "Touch HUD couldn't load (" + e + "), using the Classic buttons", Toast.LENGTH_LONG).show();
        }
    }

    /** "HUD style" in the in-game pull-out menu. */
    public static void showHudPicker(XServerDisplayActivity activity) {
        int mode = hudStyle(activity);
        new AlertDialog.Builder(activity)
                .setTitle("HUD style")
                .setSingleChoiceItems(HUD_NAMES, mode, (dialog, which) -> {
                    dialog.dismiss();
                    setHudStyle(activity, which);
                    HudView hud = current;
                    if (hud != null) hud.applyStyle();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    // ================================================================= the view

    private static final class Button {
        String id;
        RectF hit;
        RectF pressedAt;
        Bitmap pressed;
        int downCount;
    }

    private static final class Stick {
        float cx, cy, travel, touchRadius, fullTilt;
        boolean left; // left stick moves, right stick turns the camera
        Bitmap cap;
        Bitmap base;
        RectF baseRect;
        float valueX, valueY;
        int pointer = -1;
    }

    private static final class DPad {
        float cx, cy, hitRadius;
        final Bitmap[] arm = new Bitmap[4];   // the main D-pad's pressed side: up, right, down, left
        final RectF[] armRect = new RectF[4];
        final float[] depth = new float[4];    // press animation, 0..1
        int pointer = -1;
    }

    private static final class Layout {
        final List<Button> buttons = new ArrayList<>();
        final List<Stick> sticks = new ArrayList<>();
        final List<Bitmap> sprites = new ArrayList<>();
        final List<RectF> spriteRects = new ArrayList<>();
        DPad dpad;
    }

    @SuppressLint("ViewConstructor")
    private static final class HudView extends View {
        private static final float ART_W = 1536f;
        private static final float ART_H = 1024f;

        final XServerDisplayActivity activity;
        final View xServerView;
        final View touchpadView;
        final InputControlsView icv;
        final Handler handler = new Handler(Looper.getMainLooper());
        final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        final Paint black = new Paint();
        final Map<String, Bitmap> bitmaps = new HashMap<>();
        Bitmap frame;
        RectF gameWindow;
        Layout frameLayout;
        Layout standardLayout;
        ControlsProfile profile;
        boolean controllerConnected;
        final SparseArray<Object> pointers = new SparseArray<>();
        final Map<Binding, Integer> held = new HashMap<>();
        final boolean[][] dpadDown = new boolean[2][4];   // [TOUCH or PAD][direction]
        final boolean[][] moveDown = new boolean[2][4];
        final java.util.Set<String> padButtons = new java.util.HashSet<>();
        final float[] camX = new float[2], camY = new float[2];
        final boolean[] camHeld = new boolean[4];
        int camTick;
        boolean camRunning, wheelRunning;
        long lastAnim;
        final Paint armPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        CRTEffect crt;
        private InputManager inputManager;

        private final InputManager.InputDeviceListener deviceListener = new InputManager.InputDeviceListener() {
            @Override public void onInputDeviceAdded(int deviceId) { onDevicesChanged(); }
            @Override public void onInputDeviceRemoved(int deviceId) { onDevicesChanged(); }
            @Override public void onInputDeviceChanged(int deviceId) { onDevicesChanged(); }
        };

        private int syncTicks;
        private final Runnable syncLoop = new Runnable() {
            @Override
            public void run() {
                syncLayout();
                if (syncTicks++ % 20 == 6) dumpDisplay(); // 3 s in, then every 10 s
                handler.postDelayed(this, 500);
            }
        };

        /**
         * Writes what is on the game screen (every X window with its position and size, the screen
         * and view sizes) to files/tugboat-display.log, which "Save game logs" includes, so picture
         * size and placement problems can be pinned down.
         */
        private void dumpDisplay() {
            try {
                com.winlator.cmod.xserver.XServer xs = activity.getXServer();
                if (xs == null) return;
                StringBuilder sb = new StringBuilder();
                sb.append("time ").append(new java.util.Date()).append('\n');
                sb.append("x screen ").append(xs.screenInfo.width).append('x').append(xs.screenInfo.height).append('\n');
                sb.append("hud style ").append(effectiveStyle()).append(" skinActive ").append(skinActive()).append('\n');
                sb.append("hud view ").append(getWidth()).append('x').append(getHeight()).append('\n');
                sb.append("game view ").append(xServerView.getLeft()).append(',').append(xServerView.getTop()).append(' ')
                        .append(xServerView.getWidth()).append('x').append(xServerView.getHeight()).append('\n');
                try (com.winlator.cmod.xserver.XLock lock = xs.lock(com.winlator.cmod.xserver.XServer.Lockable.WINDOW_MANAGER)) {
                    dumpWindow(sb, xs.windowManager.rootWindow, 0, 0, 0);
                }
                sb.append('\n');
                java.io.File f = new java.io.File(activity.getFilesDir(), "tugboat-display.log");
                boolean append = f.length() < 200_000;
                try (java.io.FileWriter w = new java.io.FileWriter(f, append)) {
                    w.write(sb.toString());
                }
            }
            catch (Throwable e) {
                Log.e(TAG, "display dump", e);
            }
        }

        private static void dumpWindow(StringBuilder sb, com.winlator.cmod.xserver.Window w, int depth, int ox, int oy) {
            if (depth > 12) return;
            for (int i = 0; i < depth; i++) sb.append("  ");
            com.winlator.cmod.xserver.Drawable c = w.getContent();
            sb.append("win ").append(Integer.toHexString(w.id)).append(" '").append(w.getClassName()).append("' at ")
                    .append(ox + w.getX()).append(',').append(oy + w.getY()).append(' ')
                    .append(w.getWidth()).append('x').append(w.getHeight())
                    .append(w.attributes.isMapped() ? " mapped" : " unmapped");
            if (c != null) sb.append(" content ").append(c.width).append('x').append(c.height);
            sb.append('\n');
            for (com.winlator.cmod.xserver.Window child : w.getChildren()) {
                dumpWindow(sb, child, depth + 1, ox + w.getX(), oy + w.getY());
            }
        }

        HudView(XServerDisplayActivity activity, View xServerView, View touchpadView, InputControlsView icv) throws IOException {
            super(activity);
            this.activity = activity;
            this.xServerView = xServerView;
            this.touchpadView = touchpadView;
            this.icv = icv;
            black.setColor(Color.BLACK);
            setWillNotDraw(false);
            setHapticFeedbackEnabled(true);
            loadSkin(activity.getAssets());
        }

        void start() {
            InputDevice pad = physicalController();
            controllerConnected = pad != null;
            if (pad != null) {
                Toast.makeText(activity, "Controller found (" + pad.getName() + "): touch HUD off, full screen", Toast.LENGTH_LONG).show();
            }
            inputManager = (InputManager) activity.getSystemService(Context.INPUT_SERVICE);
            if (inputManager != null) inputManager.registerInputDeviceListener(deviceListener, handler);
            // after XServerDisplayActivity has shown the shortcut's controls profile
            handler.postDelayed(this::applyStyle, 800);
            handler.postDelayed(syncLoop, 1000);
        }

        /** The app went to the background: let go of every key so nothing stays held. */
        void onAppPause() {
            releaseEverything();
            invalidate();
        }

        /** Back from the background: put the game view and CRT back as the style wants, redraw. */
        void onAppResume() {
            releaseEverything();
            handler.post(this::syncLayout);
            handler.postDelayed(this::syncLayout, 400);
            invalidate();
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            releaseEverything();
            handler.removeCallbacksAndMessages(null);
            if (inputManager != null) inputManager.unregisterInputDeviceListener(deviceListener);
            if (current == this) current = null;
        }

        private void onDevicesChanged() {
            boolean now = hasPhysicalController();
            if (now == controllerConnected) return;
            controllerConnected = now;
            releaseEverything();
            applyStyle();
            Toast.makeText(activity, now ? "Controller connected: touch controls off, full screen" : "Controller disconnected: touch controls back on",
                    Toast.LENGTH_SHORT).show();
        }

        int effectiveStyle() {
            return controllerConnected ? HUD_OFF : hudStyle(activity);
        }

        boolean skinActive() {
            int style = effectiveStyle();
            if (style != HUD_FRAME && style != HUD_STANDARD) return false;
            ControlsProfile p = icv.getProfile();
            return p != null && p.id == TugboatConfig.CONTROLS_PROFILE_ID;
        }

        private ControlsProfile tugboatProfile() {
            ControlsProfile p = icv.getProfile();
            if (p != null && p.id == TugboatConfig.CONTROLS_PROFILE_ID) profile = p;
            if (profile == null) profile = new InputControlsManager(activity).getProfile(TugboatConfig.CONTROLS_PROFILE_ID);
            return profile;
        }

        /** Shows or hides the virtual gamepad for the current style and controller state. */
        void applyStyle() {
            try {
                int style = effectiveStyle();
                if (style == HUD_OFF) {
                    releaseAll();
                    if (icv.getProfile() != null || icv.getVisibility() == View.VISIBLE) activity.hideInputControls();
                    InputDevice pad = controllerConnected ? physicalController() : null;
                    if (pad != null) {
                        // the real controller becomes player 1 (an Xbox pad to the game, through XInput)
                        ControllerManager manager = ControllerManager.getInstance();
                        manager.scanForDevices();
                        if (manager.getAssignedDeviceForSlot(0) == null) manager.assignDeviceToSlot(0, pad);
                        manager.setSlotEnabled(0, true);
                    }
                }
                else {
                    ControlsProfile p = tugboatProfile();
                    ControlsProfile shown = icv.getProfile();
                    if (p == null) {
                        Toast.makeText(activity, "Touch HUD: Tugboat controls profile missing. Go back and press Play again.",
                                Toast.LENGTH_LONG).show();
                    }
                    else if (shown == null || shown.id != p.id || icv.getVisibility() != View.VISIBLE) {
                        activity.showInputControls(p);
                    }
                }
                WinHandler winHandler = activity.getWinHandler();
                if (winHandler != null) winHandler.refreshControllerMappings();
            }
            catch (Exception e) {
                Log.e(TAG, "applyStyle", e);
            }
            syncLayout();
            icv.invalidate();
            invalidate();
        }

        /** Game view size and HUD visibility follow the current style. */
        void syncLayout() {
            boolean active = skinActive();
            setCrt(active && effectiveStyle() == HUD_FRAME); // the stylised frame comes with the CRT look
            if (!active && !pointersEmpty()) releaseAll();
            setVisibility(active ? View.VISIBLE : View.GONE);
            if (getWidth() == 0) return;
            int w, h, left, top;
            if (active && effectiveStyle() == HUD_FRAME) {
                RectF r = toScreenFrame(gameWindow);
                left = Math.round(r.left) - 1;
                top = Math.round(r.top) - 1;
                w = Math.round(r.width()) + 2;
                h = Math.round(r.height()) + 2;
            }
            else {
                left = 0;
                top = 0;
                w = ViewGroup.LayoutParams.MATCH_PARENT;
                h = ViewGroup.LayoutParams.MATCH_PARENT;
            }
            place(xServerView, w, h, left, top);
            place(touchpadView, w, h, left, top); // so taps in the game window land in the right spot
        }

        private void setCrt(boolean on) {
            try {
                if (!(xServerView instanceof XServerView)) return;
                EffectComposer composer = ((XServerView) xServerView).getRenderer().getEffectComposer();
                CRTEffect existing = composer.getEffect(CRTEffect.class);
                if (on && existing == null) {
                    crt = new CRTEffect();
                    composer.addEffect(crt);
                }
                else if (!on && existing != null && existing == crt) { // only the one the HUD turned on
                    composer.removeEffect(crt);
                    crt = null;
                }
            }
            catch (Exception e) {
                Log.e(TAG, "CRT", e);
            }
        }

        private static void place(View view, int w, int h, int left, int top) {
            if (view == null || !(view.getLayoutParams() instanceof FrameLayout.LayoutParams)) return;
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) view.getLayoutParams();
            if (lp.width != w || lp.height != h || lp.leftMargin != left || lp.topMargin != top) {
                lp.width = w;
                lp.height = h;
                lp.leftMargin = left;
                lp.topMargin = top;
                lp.gravity = Gravity.TOP | Gravity.START;
                view.setLayoutParams(lp);
            }
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            handler.post(this::syncLayout);
        }

        // ------------------------------------------------------------ coordinates

        private float frameScale() {
            return Math.min(getWidth() / ART_W, getHeight() / ART_H);
        }

        private RectF toScreenFrame(RectF art) {
            float s = frameScale();
            float ox = (getWidth() - ART_W * s) / 2f, oy = (getHeight() - ART_H * s) / 2f;
            return new RectF(ox + art.left * s, oy + art.top * s, ox + art.right * s, oy + art.bottom * s);
        }

        private float standardScale() {
            return Math.min(getHeight() / ART_H, getWidth() / ART_W * 1.35f);
        }

        /** Standard HUD: left-half art keeps to the left edge, right-half art to the right edge. */
        private float stdX(float artX, boolean rightSide) {
            float s = standardScale();
            return rightSide ? getWidth() - (ART_W - artX) * s : artX * s;
        }

        private RectF toScreenStd(RectF art) {
            boolean right = art.centerX() > ART_W / 2;
            float s = standardScale();
            return new RectF(stdX(art.left, right), art.top * s, stdX(art.right, right), art.bottom * s);
        }

        private RectF toScreen(RectF art, boolean frameStyle) {
            return frameStyle ? toScreenFrame(art) : toScreenStd(art);
        }

        private float[] toArt(float x, float y, boolean frameStyle) {
            if (frameStyle) {
                float s = frameScale();
                float ox = (getWidth() - ART_W * s) / 2f, oy = (getHeight() - ART_H * s) / 2f;
                return new float[]{(x - ox) / s, (y - oy) / s};
            }
            float s = standardScale();
            boolean right = x > getWidth() / 2f;
            float ax = right ? ART_W - (getWidth() - x) / s : x / s;
            return new float[]{ax, y / s};
        }

        // ------------------------------------------------------------ drawing

        @Override
        protected void onDraw(Canvas canvas) {
            if (!skinActive()) return;
            boolean frameStyle = effectiveStyle() == HUD_FRAME;
            Layout layout = frameStyle ? frameLayout : standardLayout;
            if (frameStyle) {
                RectF f = toScreenFrame(new RectF(0, 0, ART_W, ART_H));
                if (f.left > 0) canvas.drawRect(0, 0, f.left, getHeight(), black);
                if (f.right < getWidth()) canvas.drawRect(f.right, 0, getWidth(), getHeight(), black);
                if (f.top > 0) canvas.drawRect(0, 0, getWidth(), f.top, black);
                if (f.bottom < getHeight()) canvas.drawRect(0, f.bottom, getWidth(), getHeight(), black);
                canvas.drawBitmap(frame, null, f, paint);
            }
            for (int i = 0; i < layout.sprites.size(); i++) {
                canvas.drawBitmap(layout.sprites.get(i), null, toScreen(layout.spriteRects.get(i), false), paint);
            }
            for (Button b : layout.buttons) {
                if (b.downCount > 0 && b.pressed != null) canvas.drawBitmap(b.pressed, null, toScreen(b.pressedAt, frameStyle), paint);
            }
            // D-pad: the main one from the art; the pressed side sinks and darkens (quick animation)
            DPad d = layout.dpad;
            if (d != null) {
                long now = SystemClock.uptimeMillis();
                float dt = lastAnim == 0 ? 0.016f : Math.min(0.05f, (now - lastAnim) / 1000f);
                lastAnim = now;
                boolean animating = false;
                for (int dir = 0; dir < 4; dir++) {
                    boolean down = dpadDown[TOUCH][dir] || dpadDown[PAD][dir];
                    float target = down ? 1f : 0f;
                    float step = dt / (down ? 0.06f : 0.11f);
                    if (d.depth[dir] < target) d.depth[dir] = Math.min(target, d.depth[dir] + step);
                    else if (d.depth[dir] > target) d.depth[dir] = Math.max(target, d.depth[dir] - step);
                    if (d.depth[dir] != target) animating = true;
                    if (d.depth[dir] > 0.01f && d.arm[dir] != null) {
                        armPaint.setAlpha(Math.round(255 * d.depth[dir]));
                        canvas.drawBitmap(d.arm[dir], null, toScreen(d.armRect[dir], frameStyle), armPaint);
                    }
                }
                if (animating) postInvalidateOnAnimation();
                else lastAnim = 0;
            }
            for (Stick st : layout.sticks) {
                if (st.base != null) canvas.drawBitmap(st.base, null, toScreen(st.baseRect, frameStyle), paint);
                float ax = st.cx + st.valueX * st.travel, ay = st.cy + st.valueY * st.travel;
                float hw = st.cap.getWidth() / 2f, hh = st.cap.getHeight() / 2f;
                canvas.drawBitmap(st.cap, null, toScreen(new RectF(ax - hw, ay - hh, ax + hw, ay + hh), frameStyle), paint);
            }
        }

        // ------------------------------------------------------------ touch

        private Layout activeLayout() {
            return effectiveStyle() == HUD_FRAME ? frameLayout : standardLayout;
        }

        private boolean pointersEmpty() {
            return pointers.size() == 0;
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (!skinActive()) return false;
            boolean frameStyle = effectiveStyle() == HUD_FRAME;
            Layout layout = activeLayout();
            int action = event.getActionMasked();
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN: {
                    if (action == MotionEvent.ACTION_DOWN) releaseAll(); // a fresh gesture: nothing is held
                    int index = event.getActionIndex();
                    int id = event.getPointerId(index);
                    float[] a = toArt(event.getX(index), event.getY(index), frameStyle);
                    Object target = hitTest(layout, a[0], a[1]);
                    if (target == null) return true; // touches off the buttons do nothing: no mouse
                    pointers.put(id, target);
                    press(target, id, a[0], a[1]);
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    invalidate();
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    for (int i = 0; i < event.getPointerCount(); i++) {
                        int id = event.getPointerId(i);
                        Object target = pointers.get(id);
                        if (target == null) continue;
                        float[] a = toArt(event.getX(i), event.getY(i), frameStyle);
                        if (target instanceof Stick) moveStick((Stick) target, a[0], a[1]);
                        else if (target instanceof DPad) moveDPad((DPad) target, a[0], a[1]);
                        else if (target instanceof Button) {
                            Object over = hitTest(layout, a[0], a[1]);
                            if (over instanceof Button && over != target) { // slide between face buttons
                                release(target);
                                pointers.put(id, over);
                                press(over, id, a[0], a[1]);
                                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                            }
                        }
                    }
                    invalidate();
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_POINTER_UP: {
                    int id = event.getPointerId(event.getActionIndex());
                    Object target = pointers.get(id);
                    if (target != null) {
                        release(target);
                        pointers.remove(id);
                    }
                    invalidate();
                    return true;
                }
                case MotionEvent.ACTION_CANCEL:
                    releaseAll();
                    invalidate();
                    return true;
            }
            return true;
        }

        /** How far outside a button or the D-pad a touch still counts (art pixels, about a fingertip). */
        private static final float NEAR_MISS = 40f;

        /**
         * Buttons and the D-pad come before the sticks: the sticks' wide touch circles used to
         * reach over the bottom of A and of the D-pad and take those presses. Where two buttons'
         * areas overlap (the face buttons), the nearer button wins; a touch just outside every
         * button goes to the nearest one, and only then to a stick.
         */
        private Object hitTest(Layout layout, float ax, float ay) {
            Button best = null;
            float bestDist = Float.MAX_VALUE;
            for (Button b : layout.buttons) {
                if (!b.hit.contains(ax, ay)) continue;
                float dx = ax - b.hit.centerX(), dy = ay - b.hit.centerY();
                float dist = dx * dx + dy * dy;
                if (dist < bestDist) {
                    bestDist = dist;
                    best = b;
                }
            }
            if (best != null) return best;
            DPad d = layout.dpad;
            if (d != null) {
                float dx = ax - d.cx, dy = ay - d.cy;
                float r = d.hitRadius * 1.1f;
                if (dx * dx + dy * dy <= r * r) return d;
            }
            Object near = null;
            float nearDist = NEAR_MISS;
            for (Button b : layout.buttons) {
                float dx = Math.max(Math.max(b.hit.left - ax, 0f), ax - b.hit.right);
                float dy = Math.max(Math.max(b.hit.top - ay, 0f), ay - b.hit.bottom);
                float dist = (float) Math.hypot(dx, dy);
                if (dist < nearDist) {
                    nearDist = dist;
                    near = b;
                }
            }
            if (d != null) {
                float dist = (float) Math.hypot(ax - d.cx, ay - d.cy) - d.hitRadius * 1.1f;
                if (dist < nearDist) {
                    nearDist = dist;
                    near = d;
                }
            }
            if (near != null) return near;
            for (Stick st : layout.sticks) {
                float dx = ax - st.cx, dy = ay - st.cy;
                if (dx * dx + dy * dy <= st.touchRadius * st.touchRadius) return st;
            }
            return null;
        }

        // ---------------------------------------------------------- keys sent to the game

        /** Presses or releases a key; a key held by two controls stays down until both let go. */
        private void key(Binding binding, boolean down) {
            Integer n = held.get(binding);
            int count = n == null ? 0 : n;
            if (down) {
                if (count == 0) icv.handleInputEvent(binding, true, 0);
                held.put(binding, count + 1);
            }
            else if (count > 0) {
                if (count == 1) {
                    icv.handleInputEvent(binding, false, 0);
                    held.remove(binding);
                }
                else held.put(binding, count - 1);
            }
        }

        private void keys(Binding[] bindings, boolean down) {
            if (bindings != null) for (Binding b : bindings) key(b, down);
        }

        /** Left stick: 8-way W A S D. */
        private void moveKeys(int source, float vx, float vy) {
            final float t = 0.35f;
            boolean[] want = {vy < -t, vx > t, vy > t, vx < -t};
            for (int i = 0; i < 4; i++) {
                if (want[i] != moveDown[source][i]) {
                    moveDown[source][i] = want[i];
                    key(MOVE_KEYS[i], want[i]);
                }
            }
        }

        /** Right stick: camera keys I J K L, pulsed so a small push turns the camera slowly. */
        private void cameraInput(int source, float vx, float vy) {
            camX[source] = vx;
            camY[source] = vy;
            if (!camRunning && (vx != 0 || vy != 0)) {
                camRunning = true;
                handler.post(cameraLoop);
            }
        }

        private static boolean pulse(float magnitude, int tick) {
            if (magnitude < 0.15f) return false;
            float duty = Math.min(1f, (magnitude - 0.15f) / 0.6f);
            return Math.round(duty * 5) > tick % 5; // 5 x 20 ms slots per cycle
        }

        private final Runnable cameraLoop = new Runnable() {
            @Override
            public void run() {
                float x = Math.abs(camX[TOUCH]) >= Math.abs(camX[PAD]) ? camX[TOUCH] : camX[PAD];
                float y = Math.abs(camY[TOUCH]) >= Math.abs(camY[PAD]) ? camY[TOUCH] : camY[PAD];
                camTick++;
                boolean onX = pulse(Math.abs(x), camTick), onY = pulse(Math.abs(y), camTick + 2);
                boolean[] want = {y < 0 && onY, x > 0 && onX, y > 0 && onY, x < 0 && onX};
                for (int i = 0; i < 4; i++) {
                    if (want[i] != camHeld[i]) {
                        camHeld[i] = want[i];
                        key(CAMERA_KEYS[i], want[i]);
                    }
                }
                if (x == 0 && y == 0) camRunning = false;
                else handler.postDelayed(this, 20);
            }
        };

        /** D-pad: arrow keys (menus); up and down also turn the mouse wheel (camera zoom), repeating. */
        private void dpad(int source, int dir, boolean down) {
            if (dpadDown[source][dir] == down) return;
            dpadDown[source][dir] = down;
            key(DPAD_KEYS[dir], down);
            if (down && (dir == 0 || dir == 2)) {
                wheelNotch(dir);
                if (!wheelRunning) {
                    wheelRunning = true;
                    handler.postDelayed(wheelLoop, 260);
                }
            }
            invalidate();
        }

        private void wheelNotch(int dir) {
            Binding wheel = dir == 0 ? Binding.MOUSE_SCROLL_UP : Binding.MOUSE_SCROLL_DOWN;
            icv.handleInputEvent(wheel, true, 0);
            icv.handleInputEvent(wheel, false, 0);
        }

        private final Runnable wheelLoop = new Runnable() {
            @Override
            public void run() {
                boolean up = dpadDown[TOUCH][0] || dpadDown[PAD][0];
                boolean down = dpadDown[TOUCH][2] || dpadDown[PAD][2];
                if (up) wheelNotch(0);
                if (down) wheelNotch(2);
                if (up || down) handler.postDelayed(this, 140);
                else wheelRunning = false;
            }
        };

        /** Lets go of everything: touches, a real controller's held buttons, and every key. */
        void releaseEverything() {
            try {
                releaseEverythingUnsafe();
            }
            catch (Exception e) {
                Log.e(TAG, "release", e);
            }
        }

        private void releaseEverythingUnsafe() {
            releaseAll();
            for (String id : padButtons) keys(BUTTON_KEYS.get(id), false);
            padButtons.clear();
            for (int src = 0; src < 2; src++) {
                for (int i = 0; i < 4; i++) {
                    dpadDown[src][i] = false;
                    moveDown[src][i] = false;
                }
                camX[src] = 0;
                camY[src] = 0;
            }
            for (int i = 0; i < 4; i++) camHeld[i] = false;
            for (Binding b : new ArrayList<>(held.keySet())) icv.handleInputEvent(b, false, 0);
            held.clear();
        }

        // ---------------------------------------------------------- a real controller

        boolean physicalKey(KeyEvent event) {
            if (!isGamepadDevice(event.getDevice())) return false;
            String id = null;
            int dir = -1;
            switch (event.getKeyCode()) {
                case KeyEvent.KEYCODE_BUTTON_A: id = "a"; break;
                case KeyEvent.KEYCODE_BUTTON_B: id = "b"; break;
                case KeyEvent.KEYCODE_BUTTON_X: id = "x"; break;
                case KeyEvent.KEYCODE_BUTTON_Y: id = "y"; break;
                case KeyEvent.KEYCODE_BUTTON_L1: id = "lb"; break;
                case KeyEvent.KEYCODE_BUTTON_R1: id = "rb"; break;
                case KeyEvent.KEYCODE_BUTTON_L2: id = "lt"; break;
                case KeyEvent.KEYCODE_BUTTON_R2: id = "rt"; break;
                case KeyEvent.KEYCODE_BUTTON_SELECT: id = "view"; break;
                case KeyEvent.KEYCODE_BUTTON_START: id = "menu"; break;
                case KeyEvent.KEYCODE_DPAD_UP: dir = 0; break;
                case KeyEvent.KEYCODE_DPAD_RIGHT: dir = 1; break;
                case KeyEvent.KEYCODE_DPAD_DOWN: dir = 2; break;
                case KeyEvent.KEYCODE_DPAD_LEFT: dir = 3; break;
                case KeyEvent.KEYCODE_BUTTON_THUMBL:
                case KeyEvent.KEYCODE_BUTTON_THUMBR:
                    return true; // the game has nothing on the stick clicks
                default:
                    return false; // Home / Guide still opens the menu
            }
            if (event.getAction() != KeyEvent.ACTION_DOWN && event.getAction() != KeyEvent.ACTION_UP) return true;
            boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
            if (id != null) padButton(id, down);
            else dpad(PAD, dir, down);
            return true;
        }

        private void padButton(String id, boolean down) {
            boolean was = padButtons.contains(id);
            if (down == was) return;
            if (down) padButtons.add(id);
            else padButtons.remove(id);
            keys(BUTTON_KEYS.get(id), down);
        }

        boolean physicalMotion(MotionEvent event) {
            if ((event.getSource() & InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK) return false;
            if (event.getActionMasked() != MotionEvent.ACTION_MOVE) return false;
            InputDevice device = event.getDevice();
            if (!isGamepadDevice(device)) return false;
            boolean rxry = device.getMotionRange(MotionEvent.AXIS_Z) == null && device.getMotionRange(MotionEvent.AXIS_RX) != null;
            float lx = deadzone(event.getAxisValue(MotionEvent.AXIS_X));
            float ly = deadzone(event.getAxisValue(MotionEvent.AXIS_Y));
            float rx = deadzone(event.getAxisValue(rxry ? MotionEvent.AXIS_RX : MotionEvent.AXIS_Z));
            float ry = deadzone(event.getAxisValue(rxry ? MotionEvent.AXIS_RY : MotionEvent.AXIS_RZ));
            float hx = event.getAxisValue(MotionEvent.AXIS_HAT_X), hy = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
            float lt = Math.max(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE));
            float rt = Math.max(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS));
            moveKeys(PAD, lx, ly);
            cameraInput(PAD, rx, ry);
            if (device.getMotionRange(MotionEvent.AXIS_HAT_X) != null) {
                dpad(PAD, 0, hy < -0.5f);
                dpad(PAD, 1, hx > 0.5f);
                dpad(PAD, 2, hy > 0.5f);
                dpad(PAD, 3, hx < -0.5f);
            }
            if (device.getMotionRange(MotionEvent.AXIS_LTRIGGER) != null || device.getMotionRange(MotionEvent.AXIS_BRAKE) != null) {
                padButton("lt", lt > 0.5f);
            }
            if (device.getMotionRange(MotionEvent.AXIS_RTRIGGER) != null || device.getMotionRange(MotionEvent.AXIS_GAS) != null) {
                padButton("rt", rt > 0.5f);
            }
            return true;
        }

        private static float deadzone(float v) {
            return Math.abs(v) < 0.12f ? 0 : v;
        }

        // ---------------------------------------------------------- touch

        private void press(Object target, int pointerId, float ax, float ay) {
            if (target instanceof Button) {
                Button b = (Button) target;
                if (b.downCount++ == 0) keys(BUTTON_KEYS.get(b.id), true);
            }
            else if (target instanceof Stick) {
                Stick st = (Stick) target;
                st.pointer = pointerId;
                moveStick(st, ax, ay);
            }
            else if (target instanceof DPad) {
                DPad d = (DPad) target;
                d.pointer = pointerId;
                moveDPad(d, ax, ay);
            }
        }

        private void release(Object target) {
            if (target instanceof Button) {
                Button b = (Button) target;
                if (b.downCount > 0 && --b.downCount == 0) keys(BUTTON_KEYS.get(b.id), false);
            }
            else if (target instanceof Stick) {
                Stick st = (Stick) target;
                st.valueX = 0;
                st.valueY = 0;
                st.pointer = -1;
                if (st.left) moveKeys(TOUCH, 0, 0);
                else cameraInput(TOUCH, 0, 0);
            }
            else if (target instanceof DPad) {
                DPad d = (DPad) target;
                d.pointer = -1;
                for (int i = 0; i < 4; i++) dpad(TOUCH, i, false);
            }
        }

        void releaseAll() {
            for (int i = 0; i < pointers.size(); i++) {
                Object target = pointers.valueAt(i);
                if (target instanceof Button) ((Button) target).downCount = Math.min(((Button) target).downCount, 1);
                release(target);
            }
            pointers.clear();
            invalidate();
        }

        private void moveStick(Stick st, float ax, float ay) {
            float dx = ax - st.cx, dy = ay - st.cy;
            float dist = (float) Math.sqrt(dx * dx + dy * dy);
            if (dist > st.fullTilt) {
                dx = dx / dist * st.fullTilt;
                dy = dy / dist * st.fullTilt;
                dist = st.fullTilt;
            }
            float vx = dx / st.fullTilt, vy = dy / st.fullTilt;
            if (dist / st.fullTilt < 0.06f) {
                vx = 0;
                vy = 0;
            }
            st.valueX = vx;
            st.valueY = vy;
            if (st.left) moveKeys(TOUCH, vx, vy); // screen down is positive Y
            else cameraInput(TOUCH, vx, vy);
        }

        private void moveDPad(DPad d, float ax, float ay) {
            float dx = ax - d.cx, dy = ay - d.cy;
            boolean[] want = new boolean[4];
            if (dx * dx + dy * dy > (d.hitRadius * 0.2f) * (d.hitRadius * 0.2f)) {
                double angle = Math.toDegrees(Math.atan2(dy, dx)); // 0 = right, 90 = down
                want[0] = angle > -157.5 && angle < -22.5;   // up
                want[1] = angle > -67.5 && angle < 67.5;     // right
                want[2] = angle > 22.5 && angle < 157.5;     // down
                want[3] = angle > 112.5 || angle < -112.5;   // left
            }
            for (int i = 0; i < 4; i++) {
                if (want[i] != dpadDown[TOUCH][i]) {
                    dpad(TOUCH, i, want[i]);
                    if (want[i]) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                }
            }
        }

        // ------------------------------------------------------------ assets

        private Bitmap bitmap(AssetManager assets, String name) throws IOException {
            Bitmap b = bitmaps.get(name);
            if (b != null) return b;
            try (InputStream in = assets.open("tugboat_skin/" + name)) {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inPreferredConfig = Bitmap.Config.ARGB_8888;
                o.inScaled = false;
                b = BitmapFactory.decodeStream(in, null, o);
            }
            if (b == null) throw new IOException("can't decode " + name);
            bitmaps.put(name, b);
            return b;
        }

        private static RectF rect(JSONArray a) throws Exception {
            return new RectF((float) a.getDouble(0), (float) a.getDouble(1), (float) a.getDouble(2), (float) a.getDouble(3));
        }

        private void loadSkin(AssetManager assets) throws IOException {
            String text;
            try (InputStream in = assets.open("tugboat_skin/skin.json")) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                text = new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
            try {
                JSONObject json = new JSONObject(text);
                frame = bitmap(assets, "frame.webp");
                gameWindow = rect(json.getJSONArray("game"));
                frameLayout = readLayout(assets, json.getJSONObject("frame"), true);
                standardLayout = readLayout(assets, json.getJSONObject("standard"), false);
            }
            catch (IOException e) {
                throw e;
            }
            catch (Exception e) {
                throw new IOException("bad skin.json", e);
            }
        }

        private Layout readLayout(AssetManager assets, JSONObject o, boolean frameStyle) throws Exception {
            Layout layout = new Layout();
            JSONArray sprites = o.optJSONArray("sprites");
            if (sprites != null) {
                for (int i = 0; i < sprites.length(); i++) {
                    JSONObject s = sprites.getJSONObject(i);
                    layout.sprites.add(bitmap(assets, s.getString("file")));
                    layout.spriteRects.add(rect(s.getJSONArray("rect")));
                }
            }
            JSONArray buttons = o.getJSONArray("buttons");
            for (int i = 0; i < buttons.length(); i++) {
                JSONObject j = buttons.getJSONObject(i);
                Button b = new Button();
                b.id = j.getString("id");
                b.hit = rect(j.getJSONArray("hit"));
                b.pressed = bitmap(assets, j.getString("pressed"));
                b.pressedAt = rect(j.getJSONArray("pressedAt"));
                layout.buttons.add(b);
            }
            JSONArray sticks = o.getJSONArray("sticks");
            for (int i = 0; i < sticks.length(); i++) {
                JSONObject j = sticks.getJSONObject(i);
                Stick st = new Stick();
                JSONArray c = j.getJSONArray("center");
                st.cx = (float) c.getDouble(0);
                st.cy = (float) c.getDouble(1);
                st.travel = (float) j.getDouble("travel");
                st.touchRadius = (float) j.getDouble("touchRadius");
                st.fullTilt = (float) j.getDouble("fullTilt");
                st.left = j.getString("bindingX").startsWith("GAMEPAD_LEFT");
                st.cap = bitmap(assets, frameStyle ? j.getString("sprite") : j.getString("cap"));
                if (!frameStyle) {
                    st.base = bitmap(assets, j.getString("base"));
                    st.baseRect = rect(j.getJSONArray("baseRect"));
                }
                layout.sticks.add(st);
            }
            JSONObject dj = o.optJSONObject("dpad");
            if (dj != null) {
                DPad d = new DPad();
                JSONArray c = dj.getJSONArray("center");
                d.cx = (float) c.getDouble(0);
                d.cy = (float) c.getDouble(1);
                d.hitRadius = (float) dj.getDouble("hitRadius");
                JSONArray arms = dj.optJSONArray("pressedArms");
                if (arms != null) {
                    for (int i = 0; i < 4 && i < arms.length(); i++) {
                        JSONObject arm = arms.getJSONObject(i);
                        d.arm[i] = bitmap(assets, arm.getString("file"));
                        d.armRect[i] = rect(arm.getJSONArray("rect"));
                    }
                }
                layout.dpad = d;
            }
            return layout;
        }
    }
}
