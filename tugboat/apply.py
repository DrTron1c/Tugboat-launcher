#!/usr/bin/env python3
"""Turn a Winlator Cmod source tree into the Tugboat launcher.

Usage: apply.py <cmod-source-dir> <build-number>
Every change fails loudly if the upstream file no longer looks as expected.
"""
import os
import re
import shutil
import sys

ROOT = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(ROOT)
cmod = os.path.abspath(sys.argv[1])
build = int(sys.argv[2]) if len(sys.argv) > 2 else 1
app = os.path.join(cmod, "app")
main = os.path.join(app, "src", "main")


def read(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


def write(path, text):
    with open(path, "w", encoding="utf-8") as f:
        f.write(text)


def must_sub(pattern, repl, text, what, count=0, flags=0):
    new, n = re.subn(pattern, repl, text, count=count, flags=flags)
    if n == 0:
        sys.exit(f"apply.py: couldn't patch {what}")
    return new


def copy_tree(src, dst):
    for base, _, files in os.walk(src):
        rel = os.path.relpath(base, src)
        os.makedirs(os.path.join(dst, rel), exist_ok=True)
        for name in files:
            shutil.copy2(os.path.join(base, name), os.path.join(dst, rel, name))


# 0. Cmod ships a copied build profile in assets/dexopt; release builds generate their own
shutil.rmtree(os.path.join(main, "assets", "dexopt"), ignore_errors=True)

# 1. Our code, assets and resources
copy_tree(os.path.join(ROOT, "java"), os.path.join(main, "java"))
copy_tree(os.path.join(ROOT, "assets"), os.path.join(main, "assets"))
copy_tree(os.path.join(ROOT, "res"), os.path.join(main, "res"))

# 2. Manifest: Tugboat home screen is the launcher entry, app is called Tugboat
manifest_path = os.path.join(main, "AndroidManifest.xml")
manifest = read(manifest_path)
manifest = must_sub(r'android:label="[^"]*"', 'android:label="Tugboat"', manifest, "app label", count=1)
# in-app updates install the new APK over this one
if "android.permission.REQUEST_INSTALL_PACKAGES" not in manifest:
    manifest = must_sub(r"(\s*<application)", r'\n    <uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" />\1', manifest, "install permission", count=1)
manifest = must_sub(
    r'(android:name="com\.winlator\.cmod\.MainActivity".*?)<intent-filter>\s*<action android:name="android\.intent\.action\.MAIN"\s*/>\s*'
    r'<category android:name="android\.intent\.category\.LAUNCHER"\s*/>\s*</intent-filter>',
    r"\1", manifest, "MainActivity launcher filter", count=1, flags=re.S)
tugboat_activity = """
        <activity
            android:name="com.winlator.cmod.tugboat.TugboatActivity"
            android:theme="@style/AppTheme.Dark"
            android:screenOrientation="sensorLandscape"
            android:exported="true"
            android:configChanges="keyboard|keyboardHidden|orientation|screenSize|screenLayout|smallestScreenSize|density|navigation|uiMode|fontScale|locale|layoutDirection|touchscreen|colorMode|mcc|mnc">
            <intent-filter>
                <action android:name="android.intent.action.MAIN"/>
                <category android:name="android.intent.category.LAUNCHER"/>
            </intent-filter>
        </activity>
"""
manifest = must_sub(r"(<application[^>]*>)", lambda m: m.group(1) + "\n" + tugboat_activity, manifest, "application tag", count=1)
# Leaving the game and coming back: a foreground service keeps the app (and the game) alive while
# another app is open; the game screen no longer restarts on settings changes such as dark mode.
if "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" not in manifest:
    manifest = must_sub(r"(\s*<application)", r'\n    <uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" />\1', manifest, "battery permission", count=1)
manifest = must_sub(r"(<application[^>]*>)", lambda m: m.group(1) + """
        <service
            android:name="com.winlator.cmod.tugboat.TugboatKeepAlive"
            android:exported="false" />
""", manifest, "keep-alive service", count=1)
manifest = must_sub(r'(android:name="com\.winlator\.cmod\.XServerDisplayActivity"[^>]*?android:configChanges="[^"]*?navigation)(")',
                    r"\1|uiMode|fontScale|locale|layoutDirection|touchscreen|colorMode|mcc|mnc\2", manifest, "game screen configChanges", count=1, flags=re.S)
write(manifest_path, manifest)

# 3. App name string
strings_path = os.path.join(main, "res", "values", "strings.xml")
strings = read(strings_path)
strings = must_sub(r'<string name="app_name">[^<]*</string>', '<string name="app_name">Tugboat</string>', strings, "app_name", count=1)
write(strings_path, strings)

# 4. Let the Tugboat screen run the system-file installer (it was tied to MainActivity)
installer_path = os.path.join(main, "java", "com", "winlator", "cmod", "xenvironment", "ImageFsInstaller.java")
installer = read(installer_path)
installer = must_sub(r"final MainActivity activity", "final androidx.appcompat.app.AppCompatActivity activity", installer, "ImageFsInstaller signatures")
write(installer_path, installer)

# 5. Fix flicker while touch overlays are shown. The X server copies each new game frame straight
#    into the window's GPU buffer (PresentExtension.presentPixmap -> copyArea) under renderLock,
#    but GLRenderer only holds that lock while *issuing* its draw; the GPU reads the buffer later.
#    Extra redraws (touch overlay, pointer moves) make the copy land mid-read -> torn/flickering frames.
#    Finishing the draw before releasing the lock serialises GPU reads and frame copies.
renderer_path = os.path.join(main, "java", "com", "winlator", "cmod", "renderer", "GLRenderer.java")
renderer = read(renderer_path)
renderer = must_sub(
    r"(GLES20\.glDrawArrays\(GLES20\.GL_TRIANGLE_STRIP, 0, quadVertices\.count\(\)\);\s*GLES20\.glBindTexture\(GLES20\.GL_TEXTURE_2D, 0\);)(\s*\}\s*\}\s*private void renderWindows)",
    r"\1\n            if (texture instanceof GPUImage) GLES20.glFinish(); // Tugboat: no flicker under overlays\2",
    renderer, "GLRenderer.renderDrawable flicker fix", count=1)
write(renderer_path, renderer)

# 6. Touch HUD skin (TugboatSkin): hook it into the game screen, let it show/hide the virtual
#    gamepad, keep Winlator's own overlay out of the way while it is up, and add "HUD style"
#    to the in-game pull-out menu.
xsd_path = os.path.join(main, "java", "com", "winlator", "cmod", "XServerDisplayActivity.java")
xsd = read(xsd_path)
# no mouse cursor: Winlator turns it on when the game's window first appears
xsd = must_sub(r"xServerView\.getRenderer\(\)\.setCursorVisible\(true\);",
               "xServerView.getRenderer().setCursorVisible(false); // Tugboat: no mouse cursor",
               xsd, "hide mouse cursor", count=1)
# Winlator hides the on-screen controls 5 s after a touch unless the setting was ever saved as off
xsd = must_sub(r'preferences\.getBoolean\("touchscreen_timeout_enabled", true\)',
               'preferences.getBoolean("touchscreen_timeout_enabled", false)',
               xsd, "controls timeout off by default", count=1)
xsd = must_sub(r"private void showInputControls\(ControlsProfile profile\)", "public void showInputControls(ControlsProfile profile)",
               xsd, "showInputControls public", count=1)
xsd = must_sub(r"private void hideInputControls\(\)", "public void hideInputControls()", xsd, "hideInputControls public", count=1)
xsd = must_sub(r"(\n(\s*)rootView\.addView\(inputControlsView\);\n)",
               r"\1\2com.winlator.cmod.tugboat.TugboatSkin.install(this, rootView, xServerView, touchpadView, inputControlsView);\n",
               xsd, "TugboatSkin.install hook", count=1)
xsd = must_sub(r"(\n(\s*)case R\.id\.main_menu_input_controls:)",
               r"\n\2case R.id.main_menu_tugboat_hud:\n\2    com.winlator.cmod.tugboat.TugboatSkin.showHudPicker(this);\n"
               r"\2    drawerLayout.closeDrawers();\n\2    return true;\n\1",
               xsd, "HUD style menu handler", count=1)
write(xsd_path, xsd)

# a real controller's buttons and sticks become the game's keys (the HUD's mapping) before Winlator sees them
xsd = must_sub(r"(\n[ \t]*public boolean dispatchKeyEvent\(KeyEvent event\) \{)",
               r"\1\n        if (com.winlator.cmod.tugboat.TugboatSkin.onPhysicalKey(event)) return true;",
               xsd, "controller keys hook", count=1)
xsd = must_sub(r"(\n[ \t]*public boolean dispatchGenericMotionEvent\(MotionEvent event\) \{)",
               r"\1\n        if (com.winlator.cmod.tugboat.TugboatSkin.onPhysicalMotion(event)) return true;",
               xsd, "controller sticks hook", count=1)
write(xsd_path, xsd)

icv_path = os.path.join(main, "java", "com", "winlator", "cmod", "widget", "InputControlsView.java")
icv = read(icv_path)
icv = must_sub(r"(protected synchronized void onDraw\(Canvas canvas\) \{)",
               r"\1\n        if (com.winlator.cmod.tugboat.TugboatSkin.hidesClassic(this)) return;",
               icv, "InputControlsView.onDraw skip", count=1)
icv = must_sub(r"(public boolean onTouchEvent\(MotionEvent event\) \{)",
               r"\1\n        if (!editMode && com.winlator.cmod.tugboat.TugboatSkin.hidesClassic(this)) return false;",
               icv, "InputControlsView.onTouchEvent skip", count=1)
write(icv_path, icv)

menu_path = os.path.join(main, "res", "menu", "xserver_menu.xml")
menu = read(menu_path)
# top level (next to Keyboard), so it is always on show, not folded away in a section
menu = must_sub(r"(\n([ \t]*)<!-- ===== INPUT ===== -->)",
                r'\n\2<item\n\2    android:id="@+id/main_menu_tugboat_hud"\n\2    android:title="HUD style"\n'
                r'\2    android:icon="@drawable/icon_gamepad" />\n\1',
                menu, "HUD style menu item", count=1)
write(menu_path, menu)

# 7. Screen effects (the CRT filter): Winlator sizes their buffers once, for the view size at that
#    moment, and never again. The Frame HUD shrinks the game view to the frame's window right after
#    turning CRT on, so the picture came out small in the bottom-left corner. Resize them with the view.
ec_path = os.path.join(main, "java", "com", "winlator", "cmod", "renderer", "EffectComposer.java")
ec = read(ec_path)
ec = must_sub(r"(\n[ \t]*)private void initBuffers\(\) \{",
              r"\1private int tugboatBufferWidth, tugboatBufferHeight;\n"
              r"\1private static void tugboatFree(RenderTarget t) {\n"
              r"\1    if (t == null) return;\n"
              r"\1    if (t.getFramebuffer() != 0) GLES20.glDeleteFramebuffers(1, new int[]{t.getFramebuffer()}, 0);\n"
              r"\1    t.destroy();\n"
              r"\1}\n"
              r"\1private void initBuffers() {\n"
              r"\1    int w = renderer.getSurfaceWidth(), h = renderer.getSurfaceHeight();\n"
              r"\1    if (readBuffer != null && (w != tugboatBufferWidth || h != tugboatBufferHeight)) { // Tugboat: view resized\n"
              r"\1        tugboatFree(readBuffer);\n"
              r"\1        tugboatFree(writeBuffer);\n"
              r"\1        readBuffer = null;\n"
              r"\1        writeBuffer = null;\n"
              r"\1    }\n"
              r"\1    tugboatBufferWidth = w;\n"
              r"\1    tugboatBufferHeight = h;",
              ec, "EffectComposer resize", count=1)
write(ec_path, ec)

# 7b. Coming back to the app: if Android dropped the game view's GL context while the app was in
#     the background, GLSurfaceView makes a new one and calls onSurfaceCreated again, but Winlator
#     kept using its old textures, shaders and buffers (ids from the dead context), so the picture
#     stayed black. Forget them all then, so each is made again on its next use. Also re-hide the
#     system bars, let go of held HUD keys on leaving, and redraw on return.
rdir = os.path.join(main, "java", "com", "winlator", "cmod", "renderer")

tex_path = os.path.join(rdir, "Texture.java")
tex = read(tex_path)
tex = must_sub(r"(\n([ \t]*)public boolean isAllocated\(\) \{)",
               r"\n\2/** Tugboat: the GL context was lost, this texture's id with it; make it again on next use. */\n"
               r"\2public void tugboatForget() {\n\2    textureId = 0;\n\2    needsUpdate = true;\n\2}\n\1",
               tex, "Texture.tugboatForget", count=1)
write(tex_path, tex)

gpu_path = os.path.join(rdir, "GPUImage.java")
gpu = read(gpu_path)
gpu = must_sub(r"(\n([ \t]*)public static boolean isSupported\(\) \{)",
               r"\n\2@Override\n\2public void tugboatForget() {\n\2    imageKHRPtr = 0; // the hardware buffer stays; a new EGL image is made for the new context\n"
               r"\2    super.tugboatForget();\n\2}\n\1",
               gpu, "GPUImage.tugboatForget", count=1)
write(gpu_path, gpu)

va_path = os.path.join(rdir, "VertexAttribute.java")
va = read(va_path)
va = must_sub(r"(\n([ \t]*)public void disable\(\) \{)",
              r"\n\2public void tugboatForget() {\n\2    bufferId = 0;\n\2    location = -1;\n\2    needsUpdate = true;\n\2}\n\1",
              va, "VertexAttribute.tugboatForget", count=1)
write(va_path, va)

sm_path = os.path.join(rdir, "material", "ShaderMaterial.java")
sm = read(sm_path)
sm = must_sub(r"(\n([ \t]*)public void use\(\) \{)",
              r"\n\2public void tugboatForget() {\n\2    programId = 0;\n"
              r"\2    for (int i = 0; i < uniforms.size(); i++) uniforms.setValueAt(i, -1);\n\2}\n\1",
              sm, "ShaderMaterial.tugboatForget", count=1)
write(sm_path, sm)

dm_path = os.path.join(main, "java", "com", "winlator", "cmod", "xserver", "DrawableManager.java")
dm = read(dm_path)
dm = must_sub(r"(\n([ \t]*)public Drawable getDrawable\(int id\) \{)",
              r"\n\2public void tugboatForgetTextures() {\n"
              r"\2    for (int i = 0; i < drawables.size(); i++) {\n"
              r"\2        Drawable d = drawables.valueAt(i);\n"
              r"\2        if (d != null && d.getTexture() != null) d.getTexture().tugboatForget();\n"
              r"\2    }\n\2}\n\1",
              dm, "DrawableManager.tugboatForgetTextures", count=1)
write(dm_path, dm)

ec = read(ec_path)
ec = must_sub(r"(\n([ \t]*)public synchronized void addEffect\(Effect effect\) \{)",
              r"\n\2/** Tugboat: new GL context. Old buffers and shaders are gone; never delete their ids, just drop them. */\n"
              r"\2public synchronized void tugboatForget() {\n"
              r"\2    readBuffer = null;\n\2    writeBuffer = null;\n"
              r"\2    tugboatBufferWidth = 0;\n\2    tugboatBufferHeight = 0;\n"
              r"\2    for (Effect effect : effects) {\n"
              r"\2        com.winlator.cmod.renderer.material.ShaderMaterial m = effect.getMaterial();\n"
              r"\2        if (m != null) m.tugboatForget();\n"
              r"\2    }\n\2}\n\1",
              ec, "EffectComposer.tugboatForget", count=1)
write(ec_path, ec)

renderer = read(renderer_path)
renderer = must_sub(r"(\n([ \t]*)@Override\s*\n[ \t]*public void onSurfaceCreated\(GL10 gl, EGLConfig config\) \{)",
                    r"\n\2private int tugboatContexts = 0;\n\n"
                    r"\2private void tugboatRebuildGl() {\n"
                    r'\2    com.winlator.cmod.tugboat.TugboatKeepAlive.TugboatEvents.log("new GL context after returning: rebuilding textures, shaders and buffers");\n'
                    r"\2    windowMaterial.tugboatForget();\n"
                    r"\2    cursorMaterial.tugboatForget();\n"
                    r"\2    quadVertices.tugboatForget();\n"
                    r"\2    if (rootCursorDrawable != null && rootCursorDrawable.getTexture() != null) rootCursorDrawable.getTexture().tugboatForget();\n"
                    r"\2    try {\n\2        xServer.drawableManager.tugboatForgetTextures();\n\2    }\n"
                    r'\2    catch (Exception e) {\n\2        android.util.Log.e("Tugboat", "rebuild textures", e);\n\2    }\n'
                    r"\2    effectComposer.tugboatForget();\n"
                    r"\2    viewportNeedsUpdate = true;\n"
                    r"\2}\n\1"
                    r"\n\2    if (tugboatContexts++ > 0) tugboatRebuildGl();",
                    renderer, "GLRenderer context rebuild", count=1)
write(renderer_path, renderer)

xsd = read(xsd_path)
xsd = must_sub(r"(\n[ \t]*public void onCreate\(Bundle savedInstanceState\) \{\n[ \t]*super\.onCreate\(savedInstanceState\);)",
               r"\1\n        com.winlator.cmod.tugboat.TugboatKeepAlive.onGameScreenCreated(this, savedInstanceState != null); // Tugboat",
               xsd, "keep-alive on create", count=1)
xsd = must_sub(r"(\n[ \t]*protected void onDestroy\(\) \{\n[ \t]*super\.onDestroy\(\);)",
               r"\1\n        if (isFinishing()) com.winlator.cmod.tugboat.TugboatKeepAlive.onGameScreenFinished(this); // Tugboat",
               xsd, "keep-alive off on finish", count=1)
xsd = must_sub(r"(\n[ \t]*public void onResume\(\) \{\n[ \t]*super\.onResume\(\);)",
               r"\1\n        AppUtils.hideSystemUI(this); // Tugboat: full screen again after another app\n"
               r"        com.winlator.cmod.tugboat.TugboatSkin.onAppResume();",
               xsd, "onResume hooks", count=1)
xsd = must_sub(r"(\n([ \t]*)ProcessHelper\.resumeAllWineProcesses\(\);\n(\s*)\}\n(\s*)@Override\n\s*public void onPause\(\) \{\n[ \t]*super\.onPause\(\);)",
               r"\n\2ProcessHelper.resumeAllWineProcesses();\n"
               r"\2if (xServerView != null) xServerView.postDelayed(() -> xServerView.requestRender(), 300); // Tugboat: redraw on return\n"
               r"\3}\n\4@Override\n    public void onPause() {\n        super.onPause();\n"
               r"        com.winlator.cmod.tugboat.TugboatSkin.onAppPause(); // Tugboat: no key stays held",
               xsd, "onPause hook / resume redraw", count=1)
write(xsd_path, xsd)

# 8. Version and signing
gradle_path = os.path.join(app, "build.gradle")
gradle = read(gradle_path)
gradle = must_sub(r"versionCode\s+\d+", f"versionCode {100 + build}", gradle, "versionCode", count=1)
gradle = must_sub(r'versionName\s+"[^"]*"', f'versionName "Tugboat-1.0.{build}"', gradle, "versionName", count=1)
keystore = os.environ.get("TUGBOAT_KEYSTORE", os.path.join(REPO, "signing", "tugboat.jks"))
store_pass = os.environ.get("TUGBOAT_KEYSTORE_PASSWORD", "tugboat-launcher")
gradle += f"""

// --- Tugboat launcher signing ---
android {{
    // upstream Cmod has lint errors (duplicate ids, old targetSdk); they don't affect the app
    lint {{
        checkReleaseBuilds false
        abortOnError false
    }}
    signingConfigs {{
        tugboat {{
            storeFile file("{keystore}")
            storePassword "{store_pass}"
            keyAlias "tugboat"
            keyPassword "{store_pass}"
        }}
    }}
    buildTypes {{
        release {{
            minifyEnabled false
            // some Cmod drawables are GIFs named .png; release PNG crunching rejects them
            crunchPngs false
            signingConfig signingConfigs.tugboat
        }}
    }}
}}
"""
write(gradle_path, gradle)

print("Tugboat changes applied, build", build)
