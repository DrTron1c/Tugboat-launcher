package com.winlator.cmod.tugboat;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.PreferenceManager;

import com.winlator.cmod.MainActivity;
import com.winlator.cmod.XServerDisplayActivity;
import com.winlator.cmod.container.Container;
import com.winlator.cmod.container.ContainerManager;
import com.winlator.cmod.contents.ContentsManager;
import com.winlator.cmod.core.FileUtils;
import com.winlator.cmod.winhandler.WinHandler;
import com.winlator.cmod.xenvironment.ImageFs;
import com.winlator.cmod.xenvironment.ImageFsInstaller;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Home screen of the Tugboat app. First launch: installs the Windows system files, creates a
 * container tuned for the game, then asks for the user's own copy of the game (folder or zip).
 * After that, opening the app starts the game straight away with the touch gamepad showing.
 */
public class TugboatActivity extends AppCompatActivity {
    private static final String TAG = "Tugboat";
    private static final String PREF_CONTAINER_ID = "tugboat_container_id";
    private static final String PREF_STABLE_MODE = "tugboat_stable_mode";
    private static final String PREF_ENGINE_ARM = "tugboat_engine_arm64ec";
    private static final String PREF_ARM_CONTAINER_ID = "tugboat_arm_container_id";
    private static final String PREF_SHOW_FPS = "tugboat_show_fps";
    private static final String PREF_PERF_RESET = "tugboat_perf_reset_22";
    private static final String PREF_FLICKER_FIX = "tugboat_flicker_fix";
    private static final int REQ_PICK_FOLDER = 7101;
    private static final int REQ_PICK_ZIP = 7102;
    private static final int REQ_BACKGROUND = 7103;
    private static final String PREF_BACKGROUND_ASKED = "tugboat_background_asked";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    private TextView statusView;
    private ProgressBar progressBar;
    private Button playButton;
    private Button folderButton;
    private Button zipButton;
    private Button driverButton;
    private Button modeButton;
    private Button engineButton;
    private Button resolutionButton;
    private Button fpsButton;
    private Button backgroundButton;
    private boolean playAfterBackground;
    private Container armContainer;
    private Button updateButton;
    private Button flickerButton;
    private Button hudButton;
    private Button testButton;
    private Button logsButton;
    private static final String TEST_SHORTCUT_NAME = "ControllerTest";
    private TextView subtitleView;
    private TugboatUpdater.Release releaseAwaitingPermission;
    private Runnable afterReleaseAwaitingPermission;

    private final BroadcastReceiver installReceiver = new BroadcastReceiver() {
        @Override
        @SuppressWarnings("deprecation")
        public void onReceive(Context context, Intent intent) {
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(confirm);
                }
            }
            else if (status != PackageInstaller.STATUS_SUCCESS) {
                String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                busy = false;
                if (container != null) refreshState();
                else showButtons(false, false, true);
                setStatus(status == PackageInstaller.STATUS_FAILURE_ABORTED
                        ? "Update cancelled."
                        : "Update failed" + (message != null ? ": " + message : "."), false);
            }
        }
    };
    private Button advancedButton;

    private Container container;
    private boolean autoLaunch;
    private boolean busy;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        autoLaunch = savedInstanceState == null;
        IntentFilter filter = new IntentFilter(TugboatUpdater.ACTION_INSTALL_STATUS);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(installReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(installReceiver, filter);
        buildUi();
        ensureSystemFiles();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (releaseAwaitingPermission != null && TugboatUpdater.canInstall(this)) {
            TugboatUpdater.Release release = releaseAwaitingPermission;
            releaseAwaitingPermission = null;
            afterReleaseAwaitingPermission = null;
            startUpdate(release, null);
            return;
        }
        if (container != null && !busy) refreshState();
    }

    // ---------------------------------------------------------------- setup steps

    private void ensureSystemFiles() {
        ImageFs imageFs = ImageFs.find(this);
        if (!imageFs.isValid() || imageFs.getVersion() < ImageFsInstaller.LATEST_VERSION) {
            busy = true;
            setStatus("Installing the Windows system files. This only happens once and takes a minute or two.", true);
            ImageFsInstaller.installFromAssets(this, () -> {
                busy = false;
                ensureContainer();
            });
        }
        else ensureContainer();
    }

    private void ensureContainer() {
        busy = true;
        setStatus("Preparing the game container…", true);
        worker.execute(() -> {
            try {
                ContainerManager manager = new ContainerManager(this);
                Container existing = findContainer(manager);
                if (existing != null) {
                    ui.post(() -> {
                        busy = false;
                        onContainerReady(existing);
                    });
                    return;
                }
                ContentsManager contents = new ContentsManager(this);
                contents.syncContents();
                JSONObject data = TugboatConfig.containerData(this);
                ui.post(() -> manager.createContainerAsync(data, contents, created -> {
                    busy = false;
                    if (created == null) {
                        setStatus("Couldn't create the game container. Open Advanced settings → Containers and try creating one, then reopen the app.", false);
                        showButtons(false, false, true);
                        return;
                    }
                    prefs().edit().putInt(PREF_CONTAINER_ID, created.id).apply();
                    onContainerReady(created);
                }));
            }
            catch (Exception e) {
                Log.e(TAG, "Container setup failed", e);
                ui.post(() -> {
                    busy = false;
                    setStatus("Setup failed: " + e.getMessage(), false);
                    showButtons(false, false, true);
                });
            }
        });
    }

    private Container findContainer(ContainerManager manager) {
        int savedId = prefs().getInt(PREF_CONTAINER_ID, 0);
        if (savedId > 0) {
            Container byId = manager.getContainerById(savedId);
            if (byId != null) return byId;
        }
        for (Container c : manager.getContainers()) {
            if (TugboatConfig.CONTAINER_NAME.equals(c.getName())) {
                prefs().edit().putInt(PREF_CONTAINER_ID, c.id).apply();
                return c;
            }
        }
        return null;
    }

    private void onContainerReady(Container c) {
        container = c;
        if (!prefs().getBoolean(PREF_PERF_RESET, false)) {
            // Stable mode was only a guess for the black screen (the cause was Steam saves), and it is slow
            prefs().edit().putBoolean(PREF_STABLE_MODE, false).putBoolean(PREF_PERF_RESET, true).apply();
            // move from the older bundled Turnip to the newer one
            String config = c.getGraphicsDriverConfig();
            if (TugboatConfig.hasNewTurnip(this) && config != null && config.contains("version=" + TugboatConfig.DRIVER_TURNIP)) {
                c.setGraphicsDriverConfig(config.replace("version=" + TugboatConfig.DRIVER_TURNIP, "version=" + TugboatConfig.DRIVER_TURNIP_NEW));
                c.saveData();
            }
        }
        int armId = prefs().getInt(PREF_ARM_CONTAINER_ID, 0);
        if (armId > 0) {
            Container arm = new ContainerManager(this).getContainerById(armId);
            if (arm != null) armContainer = arm;
        }
        refreshState();
        if (isGameInstalled() && autoLaunch) {
            autoLaunch = false;
            checkForUpdate(true, this::launchGame);
        }
    }

    private void refreshState() {
        updateDriverButton();
        updateModeButton();
        updateFlickerButton();
        updateEngineButton();
        updateFpsButton();
        updateResolutionButton();
        updateBackgroundButton();
        if (isGameInstalled()) {
            writeShortcut();
            setStatus("Ready. Tap Play to start. In game, tap the gamepad icon in the menu (Back button) to hide or edit the touch controls.", false);
            showButtons(true, true, true);
        }
        else {
            setStatus("Import your own copy of Tugboat's Boneventure (the Windows Steam version).\n\n"
                    + "Pick the game folder (the one containing Tugboat64.exe), or a .zip of that folder.", false);
            showButtons(false, true, true);
        }
    }

    // ---------------------------------------------------------------- game files

    private File gamesDir() {
        return new File(container.getRootDir(), ".wine/drive_c/Games");
    }

    private File gameDir() {
        return new File(gamesDir(), TugboatConfig.GAME_FOLDER);
    }

    private boolean isGameInstalled() {
        return container != null && new File(gameDir(), TugboatConfig.GAME_EXE).isFile();
    }

    private File shortcutFile() {
        return new File(launchContainer().getDesktopDir(), TugboatConfig.SHORTCUT_NAME + ".desktop");
    }

    /** The container the game starts in: the ARM64EC one when that engine is chosen and ready. */
    private Container launchContainer() {
        return armEngine() && armContainer != null ? armContainer : container;
    }

    private void writeShortcut() {
        int[] size = TugboatSkin.launchRenderSize(this);
        writeShortcut(launchContainer(), shortcutFile(), TugboatConfig.SHORTCUT_NAME,
                "C:\\Games\\" + TugboatConfig.GAME_FOLDER + "\\" + TugboatConfig.GAME_EXE,
                "c:/Games/" + TugboatConfig.GAME_FOLDER,
                TugboatConfig.execArgs(size) + (stableMode() ? " -force-gfx-direct" : ""),
                TugboatConfig.GAME_EXE.toLowerCase(), size);
    }

    private File testShortcutFile() {
        return new File(container.getDesktopDir(), TEST_SHORTCUT_NAME + ".desktop");
    }

    /** Wine's Game Controllers panel, with the touch HUD: shows whether Windows programs see the controller. */
    private void launchControllerTest() {
        if (container == null || busy) return;
        TugboatSkin.prepare(this);
        writeShortcut(container, testShortcutFile(), TEST_SHORTCUT_NAME, "C:\\windows\\system32\\control.exe",
                "c:/windows/system32", "joy.cpl", "control.exe", new int[]{960, 720});
        Intent intent = new Intent(this, XServerDisplayActivity.class);
        intent.putExtra("container_id", container.id);
        intent.putExtra("shortcut_path", testShortcutFile().getPath());
        intent.putExtra("shortcut_name", TEST_SHORTCUT_NAME);
        intent.putExtra("disableXinput", "0");
        startActivity(intent);
    }

    private void writeShortcut(Container target, File file, String name, String windowsPath, String driveCDir, String execArgs, String wmClass, int[] size) {
        File desktop = target.getDesktopDir();
        boolean arm = target == armContainer && armContainer != null;
        String cores = TugboatConfig.fastCores();
        if (!desktop.isDirectory()) desktop.mkdirs();

        String home = getFilesDir().getAbsolutePath() + "/imagefs/home/xuser";
        String winePrefix = home + "/.wine/dosdevices/z:" + home + "/.wine";
        String escapedPath = windowsPath.replace("\\", "\\\\\\\\");
        String workingDir = home + "/.wine/dosdevices/" + driveCDir;

        String content = "[Desktop Entry]\n"
                + "Name=" + name + "\n"
                + "Exec=env WINEPREFIX=\"" + winePrefix + "\" wine " + escapedPath + "\n"
                + "Type=Application\n"
                + "StartupNotify=true\n"
                + "Path=" + workingDir + "\n"
                + "Icon=\n"
                + "StartupWMClass=" + wmClass + "\n\n"
                + "[Extra Data]\n"
                + "controlsProfile=" + TugboatConfig.CONTROLS_PROFILE_ID + "\n"
                + "screenSize=" + size[0] + "x" + size[1] + "\n"
                + "execArgs=" + execArgs + "\n"
                // speed: Box64's fast preset (x86-64 engine), the ARM64EC engine's native DXVK, a steady 30 fps
                + (arm ? "emulator=FEXCore\nfexcoreVersion=" + com.winlator.cmod.core.DefaultVersion.FEXCORE + "\n"
                       : "box64Preset=" + (stableMode() ? "STABILITY" : "PERFORMANCE") + "\n")
                + "dxwrapper=dxvk\n"
                + "dxwrapperConfig=" + TugboatConfig.dxvkConfig(arm ? TugboatConfig.DXVK_ARM64EC : TugboatConfig.DXVK_X64) + "\n"
                + "graphicsDriverConfig=" + launchDriverConfig() + "\n"
                + (cores.isEmpty() ? "" : "cpuList=" + cores + "\n")
                // DXVK writes warnings and errors into the game folder for "Save game logs"
                + "envVars=" + TugboatConfig.turnipDebug(flickerFix()) + " DXVK_LOG_LEVEL=warn DXVK_LOG_PATH=C:/Games/" + TugboatConfig.GAME_FOLDER
                + (showFps() ? " DXVK_HUD=fps" : "") + "\n"
                + "disableXinput=0\n"
                // Wine's controller services on, so the game sees the touch HUD / real controller
                + "startupSelection=" + Container.STARTUP_SELECTION_NORMAL + "\n"
                // XInput: the touch HUD and any real controller reach the game as an Xbox controller
                + "inputType=" + WinHandler.FLAG_INPUT_TYPE_XINPUT + "\n";
        FileUtils.writeString(file, content);
    }

    /**
     * Saves the game's logs to Downloads as one zip: Unity's Player.log (errors, crashes, resolution
     * changes), Unity crash reports, DXVK's logs and the launch settings, so a black screen or crash
     * can be diagnosed.
     */
    private void exportLogs() {
        if (container == null) return;
        Toast.makeText(this, "Collecting logs...", Toast.LENGTH_SHORT).show();
        worker.execute(() -> {
            String message;
            try {
                java.util.List<File> files = new java.util.ArrayList<>();
                findLogs(new File(container.getRootDir(), ".wine/drive_c/users"), 0, files);
                if (armContainer != null) findLogs(new File(armContainer.getRootDir(), ".wine/drive_c/users"), 0, files);
                File[] inGame = gameDir().listFiles((dir, name) -> name.toLowerCase().endsWith(".log"));
                if (inGame != null) java.util.Collections.addAll(files, inGame);
                if (shortcutFile().isFile()) files.add(shortcutFile());
                File display = new File(getFilesDir(), "tugboat-display.log");
                if (display.isFile()) files.add(display);
                for (String n : new String[]{"tugboat-events.log.old", "tugboat-events.log"}) {
                    File ev = new File(getFilesDir(), n);
                    if (ev.isFile()) files.add(ev);
                }
                // the app's own Android log: leaving and returning, GL context, driver and Winlator messages
                File logcat = new File(getFilesDir(), "tugboat-logcat.txt");
                try {
                    Process p = new ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", "30000")
                            .redirectErrorStream(true).redirectOutput(logcat).start();
                    p.waitFor(15, java.util.concurrent.TimeUnit.SECONDS);
                    p.destroy();
                    if (logcat.isFile() && logcat.length() > 0) files.add(logcat);
                }
                catch (Exception e) {
                    Log.e(TAG, "logcat", e);
                }
                if (files.isEmpty()) {
                    message = "No logs yet: play the game first";
                }
                else {
                    String name = "Tugboat-logs-build" + TugboatUpdater.installedBuild(this) + "-" + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.UK)
                            .format(new java.util.Date()) + ".zip";
                    android.content.ContentValues values = new android.content.ContentValues();
                    values.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name);
                    values.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/zip");
                    Uri uri = getContentResolver().insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri == null) throw new IOException("Downloads not writable");
                    try (OutputStream os = getContentResolver().openOutputStream(uri);
                         java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(os)) {
                        java.util.Set<String> used = new java.util.HashSet<>();
                        String root = container.getRootDir().getAbsolutePath();
                        for (File f : files) {
                            String entry = f.getAbsolutePath().startsWith(root) ? f.getAbsolutePath().substring(root.length() + 1) : f.getName();
                            if (!used.add(entry)) continue;
                            zip.putNextEntry(new ZipEntry(entry));
                            try (InputStream in = new java.io.FileInputStream(f)) {
                                byte[] buf = new byte[65536];
                                long left = 20L * 1024 * 1024; // a runaway log is cut at 20 MB
                                int n;
                                while (left > 0 && (n = in.read(buf, 0, (int) Math.min(buf.length, left))) > 0) {
                                    zip.write(buf, 0, n);
                                    left -= n;
                                }
                            }
                            zip.closeEntry();
                        }
                    }
                    message = "Saved " + name + " to Downloads (" + files.size() + " files)";
                }
            }
            catch (Exception e) {
                Log.e("Tugboat", "export logs", e);
                message = "Couldn't save the logs: " + e.getMessage();
            }
            final String text = message;
            runOnUiThread(() -> Toast.makeText(this, text, Toast.LENGTH_LONG).show());
        });
    }

    private static void findLogs(File dir, int depth, java.util.List<File> out) {
        File[] list = dir.listFiles();
        if (list == null || depth > 10) return;
        for (File f : list) {
            if (f.isDirectory()) {
                if (!java.nio.file.Files.isSymbolicLink(f.toPath())) findLogs(f, depth + 1, out);
            }
            else {
                String n = f.getName();
                if (n.equals("Player.log") || n.equals("Player-prev.log") || n.equals("error.log") || n.equals("crash.dmp")) out.add(f);
            }
        }
    }

    /**
     * The game keeps its saves in Steam Cloud and stops loading levels when Steam isn't there (it
     * can't run on Android). The offline Steam layer (steamshim/ in the repo) stands in for the
     * game's steam_api64.dll and keeps those saves as files in AppData\Roaming\TugboatSaves.
     * The game's own DLL is kept next to it as steam_api64.dll.steam-original.
     */
    private void installSteamLayer() {
        File dll = new File(gameDir(), "Tugboat64_Data/Plugins/x86_64/steam_api64.dll");
        if (!dll.getParentFile().isDirectory()) return;
        try {
            byte[] ours;
            try (InputStream in = getAssets().open("tugboat_steam/steam_api64.dll")) {
                java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
                byte[] b = new byte[65536];
                int n;
                while ((n = in.read(b)) > 0) buf.write(b, 0, n);
                ours = buf.toByteArray();
            }
            if (dll.isFile() && dll.length() == ours.length
                    && java.util.Arrays.equals(java.nio.file.Files.readAllBytes(dll.toPath()), ours)) return;
            File original = new File(dll.getParentFile(), "steam_api64.dll.steam-original");
            if (dll.isFile() && !original.exists() && !dll.renameTo(original)) Log.w("Tugboat", "couldn't keep the original Steam DLL");
            try (OutputStream out = new FileOutputStream(dll)) {
                out.write(ours);
            }
        }
        catch (IOException e) {
            Log.e("Tugboat", "offline Steam layer", e);
        }
    }

    /**
     * Small code patches for the player's own copy of the game (gamepatch/ in the repo). The game is
     * recognised by its SHA-256, so a different version is left alone; the untouched file is kept
     * next to it as *.original. glyph_patch: Xbox button icons for the keys the HUD sends.
     */
    private void applyGamePatches() {
        for (String name : new String[]{"glyph_patch.json"}) {
            try {
                JSONObject p = new JSONObject(readAsset("tugboat_patches/" + name));
                File f = new File(gameDir(), p.getString("file"));
                if (!f.isFile() || f.length() != p.getLong("size")) continue;
                byte[] data = java.nio.file.Files.readAllBytes(f.toPath());
                String sha = sha256(data);
                if (sha.equals(p.getString("patchedSha256"))) continue; // already done
                if (!sha.equals(p.getString("sha256"))) {
                    Log.w("Tugboat", name + ": game file differs from the expected version, not patched");
                    continue;
                }
                org.json.JSONArray patches = p.getJSONArray("patches");
                for (int i = 0; i < patches.length(); i++) {
                    JSONObject one = patches.getJSONObject(i);
                    int offset = one.getInt("offset");
                    String hex = one.getString("new");
                    for (int k = 0; k < hex.length() / 2; k++) {
                        data[offset + k] = (byte) Integer.parseInt(hex.substring(2 * k, 2 * k + 2), 16);
                    }
                }
                if (!sha256(data).equals(p.getString("patchedSha256"))) {
                    Log.w("Tugboat", name + ": patch result unexpected, not written");
                    continue;
                }
                File original = new File(f.getPath() + ".original");
                if (!original.exists()) java.nio.file.Files.copy(f.toPath(), original.toPath());
                File tmp = new File(f.getPath() + ".tmp");
                try (OutputStream out = new FileOutputStream(tmp)) {
                    out.write(data);
                }
                if (!tmp.renameTo(f)) {
                    java.nio.file.Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
            catch (Exception e) {
                Log.e("Tugboat", "game patch " + name, e);
            }
        }
    }

    private String readAsset(String path) throws IOException {
        try (InputStream in = getAssets().open(path)) {
            java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) buf.write(b, 0, n);
            return new String(buf.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private static String sha256(byte[] data) throws java.security.NoSuchAlgorithmException {
        byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte x : h) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }

    private void launchGame() {
        if (!isGameInstalled() || busy) return;
        if (askBackgroundOnce()) return; // the game starts once that's answered
        if (armEngine() && armContainer == null) {
            ensureArmContainer(this::startGame);
            return;
        }
        startGame();
    }

    private void startGame() {
        if (!isGameInstalled() || busy) return;
        TugboatSkin.prepare(this);
        installSteamLayer();
        applyGamePatches();
        writeShortcut();
        if (launchContainer() == armContainer && armContainer != null) writeFexConfig(armContainer);
        Intent intent = new Intent(this, XServerDisplayActivity.class);
        intent.putExtra("container_id", launchContainer().id);
        intent.putExtra("shortcut_path", shortcutFile().getPath());
        intent.putExtra("shortcut_name", TugboatConfig.SHORTCUT_NAME);
        intent.putExtra("disableXinput", "0");
        startActivity(intent);
    }

    private void pickFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        startActivityForResult(intent, REQ_PICK_FOLDER);
    }

    private void pickZip() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/zip", "application/x-zip-compressed", "application/octet-stream"});
        startActivityForResult(intent, REQ_PICK_ZIP);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_BACKGROUND) {
            updateBackgroundButton();
            if (playAfterBackground) {
                playAfterBackground = false;
                if (container != null && isGameInstalled()) launchGame();
            }
            return;
        }
        if (resultCode != RESULT_OK || data == null || data.getData() == null || container == null) return;
        final Uri uri = data.getData();
        final boolean isZip = requestCode == REQ_PICK_ZIP;
        if (requestCode != REQ_PICK_FOLDER && !isZip) return;

        busy = true;
        showButtons(false, false, false);
        setStatus("Copying game files…", true);
        worker.execute(() -> {
            File staging = new File(gamesDir(), "_import");
            try {
                FileUtils.delete(staging);
                if (!staging.mkdirs() && !staging.isDirectory()) throw new IOException("Can't write to the container");
                long[] copied = {0, 0};
                if (isZip) extractZip(uri, staging, copied);
                else copyTree(uri, DocumentsContract.getTreeDocumentId(uri), staging, copied);

                File found = findGameRoot(staging, 0);
                if (found == null) throw new IOException(TugboatConfig.GAME_EXE + " wasn't found in what you picked");

                File target = gameDir();
                FileUtils.delete(target);
                if (!found.renameTo(target)) throw new IOException("Couldn't move the game into place");
                FileUtils.delete(staging);

                ui.post(() -> {
                    busy = false;
                    Toast.makeText(this, "Game imported", Toast.LENGTH_SHORT).show();
                    refreshState();
                    launchGame();
                });
            }
            catch (Exception e) {
                Log.e(TAG, "Import failed", e);
                FileUtils.delete(staging);
                ui.post(() -> {
                    busy = false;
                    refreshState();
                    setStatus("Import failed: " + e.getMessage() + "\n\nPick the folder that contains " + TugboatConfig.GAME_EXE + ", or a zip of it.", false);
                });
            }
        });
    }

    private File findGameRoot(File dir, int depth) {
        if (new File(dir, TugboatConfig.GAME_EXE).isFile()) return dir;
        if (depth >= 3) return null;
        File[] children = dir.listFiles();
        if (children == null) return null;
        for (File child : children) {
            if (child.isDirectory()) {
                File found = findGameRoot(child, depth + 1);
                if (found != null) return found;
            }
        }
        return null;
    }

    private void copyTree(Uri treeUri, String docId, File dest, long[] copied) throws IOException {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId);
        String[] columns = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
        };
        try (Cursor cursor = getContentResolver().query(children, columns, null, null, null)) {
            if (cursor == null) return;
            while (cursor.moveToNext()) {
                String childId = cursor.getString(0);
                String name = cursor.getString(1);
                String mime = cursor.getString(2);
                if (name == null || name.contains("/") || name.equals("..") || name.equals(".")) continue;
                File out = new File(dest, name);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    out.mkdirs();
                    copyTree(treeUri, childId, out, copied);
                }
                else {
                    Uri childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId);
                    try (InputStream in = getContentResolver().openInputStream(childUri);
                         OutputStream os = new FileOutputStream(out)) {
                        if (in == null) throw new IOException("Can't read " + name);
                        pump(in, os, copied);
                    }
                }
            }
        }
    }

    private void extractZip(Uri uri, File dest, long[] copied) throws IOException {
        String destRoot = dest.getCanonicalPath() + File.separator;
        try (InputStream raw = getContentResolver().openInputStream(uri)) {
            if (raw == null) throw new IOException("Can't open the zip");
            ZipInputStream zip = new ZipInputStream(new BufferedInputStream(raw, 1 << 16));
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName().replace('\\', '/');
                File out = new File(dest, name);
                if (!out.getCanonicalPath().startsWith(destRoot)) continue;
                if (entry.isDirectory()) {
                    out.mkdirs();
                    continue;
                }
                File parent = out.getParentFile();
                if (parent != null) parent.mkdirs();
                try (OutputStream os = new FileOutputStream(out)) {
                    pump(zip, os, copied);
                }
            }
        }
    }

    private void pump(InputStream in, OutputStream out, long[] copied) throws IOException {
        byte[] buffer = new byte[1 << 16];
        int n;
        while ((n = in.read(buffer)) > 0) {
            out.write(buffer, 0, n);
            copied[0] += n;
            if (copied[0] - copied[1] > 8_000_000L) {
                copied[1] = copied[0];
                final long mb = copied[0] / 1_000_000L;
                ui.post(() -> setStatus("Copying game files… " + mb + " MB", true));
            }
        }
    }

    // ---------------------------------------------------------------- in-app updates

    /**
     * Looks for a newer build. At launch (quick) it waits briefly, then plays if there's nothing new
     * or the network is slow; from the button it reports the result either way.
     */
    private void checkForUpdate(boolean atLaunch, @Nullable Runnable otherwise) {
        if (busy) return;
        busy = true;
        showButtons(false, false, false);
        setStatus("Checking for updates…", true);
        worker.execute(() -> {
            TugboatUpdater.Release release = TugboatUpdater.fetchLatest(atLaunch ? 2500 : 10000);
            int installed = TugboatUpdater.installedBuild(this);
            ui.post(() -> {
                busy = false;
                if (container != null) refreshState();
                else showButtons(false, false, true);
                if (release != null && release.build > installed) {
                    showUpdateDialog(release, installed, otherwise);
                }
                else {
                    if (!atLaunch) {
                        Toast.makeText(this, release == null
                                ? "Couldn't reach GitHub. Check your connection."
                                : "You're on the latest build (" + installed + ").", Toast.LENGTH_SHORT).show();
                    }
                    if (otherwise != null) otherwise.run();
                }
            });
        });
    }

    private void showUpdateDialog(TugboatUpdater.Release release, int installed, @Nullable Runnable later) {
        if (isFinishing()) return;
        new AlertDialog.Builder(this)
                .setTitle("Update available")
                .setMessage("Build " + release.build + " is ready (you have build " + installed + ").\n\n"
                        + "Download: " + release.sizeText() + ". Your imported game and settings are kept.")
                .setCancelable(false)
                .setPositiveButton("Update now", (d, w) -> startUpdate(release, later))
                .setNegativeButton(later != null && isGameInstalled() ? "Play now" : "Not now", (d, w) -> {
                    if (later != null) later.run();
                })
                .show();
    }

    private void startUpdate(TugboatUpdater.Release release, @Nullable Runnable later) {
        if (!TugboatUpdater.canInstall(this)) {
            releaseAwaitingPermission = release;
            afterReleaseAwaitingPermission = later;
            new AlertDialog.Builder(this)
                    .setTitle("Allow updates")
                    .setMessage("To install updates, allow Tugboat to install apps. Turn on \"Allow from this source\" on the next screen, then come back.")
                    .setPositiveButton("Open settings", (d, w) -> {
                        Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()));
                        try {
                            startActivity(intent);
                        }
                        catch (Exception e) {
                            startActivity(new Intent(Settings.ACTION_SETTINGS));
                        }
                    })
                    .setNegativeButton("Cancel", (d, w) -> {
                        releaseAwaitingPermission = null;
                        Runnable next = afterReleaseAwaitingPermission;
                        afterReleaseAwaitingPermission = null;
                        if (next != null) next.run();
                    })
                    .show();
            return;
        }

        busy = true;
        showButtons(false, false, false);
        setStatus("Downloading build " + release.build + "…", true);
        worker.execute(() -> {
            try {
                TugboatUpdater.downloadAndInstall(this, release, (done, total) -> {
                    final String text = total > 0
                            ? "Downloading build " + release.build + "… " + (done * 100 / total) + "% (" + done / 1_000_000L + " of " + total / 1_000_000L + " MB)"
                            : "Downloading build " + release.build + "… " + done / 1_000_000L + " MB";
                    ui.post(() -> setStatus(text, true));
                });
                ui.post(() -> setStatus("Installing the update. Confirm on the next screen; Tugboat restarts when it's done.", true));
            }
            catch (Exception e) {
                ui.post(() -> {
                    busy = false;
                    if (container != null) refreshState();
                    else showButtons(false, false, true);
                    setStatus("Update failed: " + e.getMessage() + ". Tap Check for updates to try again.", false);
                });
            }
        });
    }

    // ---------------------------------------------------------------- graphics driver toggle

    /** The driver id in the main container's config ("turnip26", "turnip25.1.0" or "System"). */
    private String currentDriver() {
        String config = container != null ? container.getGraphicsDriverConfig() : null;
        if (config == null) return TugboatConfig.bestTurnip(this);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("version=([^;]*)").matcher(config);
        return m.find() ? m.group(1) : TugboatConfig.bestTurnip(this);
    }

    private boolean usingTurnip() {
        return currentDriver().startsWith("turnip");
    }

    private static String driverLabel(String id) {
        if (TugboatConfig.DRIVER_TURNIP_NEW.equals(id)) return "Turnip 26.2 (newest)";
        if (id.startsWith("turnip")) return "Turnip 25.1";
        return "Qualcomm (phone's own)";
    }

    private void toggleDriver() {
        if (container == null) return;
        java.util.List<String> ids = new java.util.ArrayList<>();
        if (TugboatConfig.hasNewTurnip(this)) ids.add(TugboatConfig.DRIVER_TURNIP_NEW);
        ids.add(TugboatConfig.DRIVER_TURNIP);
        ids.add(TugboatConfig.DRIVER_SYSTEM);
        String[] names = new String[ids.size()];
        for (int i = 0; i < names.length; i++) names[i] = driverLabel(ids.get(i));
        new AlertDialog.Builder(this)
                .setTitle("GPU driver")
                .setSingleChoiceItems(names, Math.max(0, ids.indexOf(currentDriver())), (dialog, which) -> {
                    dialog.dismiss();
                    container.setGraphicsDriverConfig(TugboatConfig.driverConfig(ids.get(which)));
                    container.saveData();
                    if (isGameInstalled()) writeShortcut();
                    updateDriverButton();
                    Toast.makeText(this, "GPU driver: " + names[which], Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** The main container's GPU driver choice, used by both engines; Stable mode adds frame sync. */
    private String launchDriverConfig() {
        String config = container.getGraphicsDriverConfig();
        if (config == null || config.isEmpty()) config = TugboatConfig.driverConfig(TugboatConfig.bestTurnip(this));
        String sync = stableMode() ? "Always" : "Normal";
        if (config.contains("frameSync=")) return config.replaceAll("frameSync=[A-Za-z]+", "frameSync=" + sync);
        return config + ";frameSync=" + sync;
    }

    // ---------------------------------------------------------------- engine (x86-64 Box64 / ARM64EC FEX)

    private boolean armEngine() {
        return prefs().getBoolean(PREF_ENGINE_ARM, true);
    }

    private void toggleEngine() {
        prefs().edit().putBoolean(PREF_ENGINE_ARM, !armEngine()).apply();
        updateEngineButton();
        Toast.makeText(this, armEngine()
                ? "ARM64EC engine: Windows and the graphics layer run natively, only the game's code is translated (faster)"
                : "x86-64 engine: everything translated by Box64 (slower, use it if the ARM64EC engine misbehaves)", Toast.LENGTH_LONG).show();
    }

    private void updateEngineButton() {
        if (engineButton != null) {
            engineButton.setText(armEngine() ? "Engine: ARM64EC + FEX, fast (tap for x86-64)" : "Engine: x86-64 Box64 (tap for ARM64EC, faster)");
        }
    }

    private boolean showFps() {
        return prefs().getBoolean(PREF_SHOW_FPS, false);
    }

    private void toggleFps() {
        prefs().edit().putBoolean(PREF_SHOW_FPS, !showFps()).apply();
        updateFpsButton();
    }

    // ---------------------------------------------------------------- running in the background

    /** Whether Android lets the app keep running in the background (not battery-restricted). */
    private boolean backgroundAllowed() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        }
        catch (Exception e) {
            return false;
        }
    }

    /**
     * Before the first game: ask once to let Tugboat run in the background, so Android (HyperOS
     * above all) doesn't close the game when you switch to another app. Returns true when the
     * question is showing; the game then starts after it is answered.
     */
    private boolean askBackgroundOnce() {
        if (backgroundAllowed() || prefs().getBoolean(PREF_BACKGROUND_ASKED, false)) return false;
        prefs().edit().putBoolean(PREF_BACKGROUND_ASKED, true).apply();
        new AlertDialog.Builder(this)
                .setTitle("Keep the game open when you switch apps")
                .setMessage("Android can close Tugboat while you're in another app, and your game is lost when it does. "
                        + "On the next screen, allow Tugboat to run in the background.")
                .setCancelable(false)
                .setPositiveButton("Allow", (d, w) -> {
                    playAfterBackground = true;
                    requestBackground();
                })
                .setNegativeButton("Not now", (d, w) -> launchGame())
                .show();
        return true;
    }

    private void requestBackground() {
        try {
            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName()));
            startActivityForResult(intent, REQ_BACKGROUND);
        }
        catch (Exception e) {
            openAppSettings();
        }
    }

    private void openAppSettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()));
            startActivityForResult(intent, REQ_BACKGROUND);
            Toast.makeText(this, "Battery saver → No restrictions", Toast.LENGTH_LONG).show();
        }
        catch (Exception e) {
            Toast.makeText(this, "Open Settings → Apps → Tugboat → Battery saver → No restrictions", Toast.LENGTH_LONG).show();
            if (playAfterBackground) {
                playAfterBackground = false;
                launchGame();
            }
        }
    }

    private void openBackgroundSetting() {
        if (backgroundAllowed()) openAppSettings();
        else requestBackground();
    }

    private void updateBackgroundButton() {
        if (backgroundButton != null) {
            backgroundButton.setText(backgroundAllowed()
                    ? "Background running: Allowed"
                    : "Background running: Not allowed (tap to allow)");
        }
    }

    private void updateFpsButton() {
        if (fpsButton != null) fpsButton.setText(showFps() ? "FPS counter: On (tap to hide)" : "FPS counter: Off (tap to show)");
    }

    /** Finds or creates the ARM64EC container, then shares the game folder and saves with the main one. */
    private void ensureArmContainer(Runnable then) {
        if (armContainer != null) {
            try {
                linkSharedFiles(armContainer);
            }
            catch (IOException e) {
                Log.e(TAG, "link", e);
            }
            then.run();
            return;
        }
        busy = true;
        setStatus("Setting up the fast (ARM64EC) engine, one moment…", true);
        worker.execute(() -> {
            try {
                ContainerManager manager = new ContainerManager(this);
                Container found = null;
                int savedId = prefs().getInt(PREF_ARM_CONTAINER_ID, 0);
                if (savedId > 0) found = manager.getContainerById(savedId);
                if (found == null) {
                    for (Container c : manager.getContainers()) {
                        if (TugboatConfig.ARM_CONTAINER_NAME.equals(c.getName())) found = c;
                    }
                }
                if (found != null) {
                    Container ready = found;
                    linkSharedFiles(ready);
                    ui.post(() -> {
                        busy = false;
                        armContainer = ready;
                        prefs().edit().putInt(PREF_ARM_CONTAINER_ID, ready.id).apply();
                        refreshState();
                        then.run();
                    });
                    return;
                }
                ContentsManager contents = new ContentsManager(this);
                contents.syncContents();
                JSONObject data = TugboatConfig.armContainerData(this);
                ui.post(() -> manager.createContainerAsync(data, contents, created -> {
                    if (created == null) {
                        busy = false;
                        prefs().edit().putBoolean(PREF_ENGINE_ARM, false).apply();
                        updateEngineButton();
                        refreshState();
                        Toast.makeText(this, "Couldn't set up the ARM64EC engine, using x86-64", Toast.LENGTH_LONG).show();
                        then.run();
                        return;
                    }
                    worker.execute(() -> {
                        try {
                            linkSharedFiles(created);
                        }
                        catch (IOException e) {
                            Log.e(TAG, "link", e);
                        }
                        ui.post(() -> {
                            busy = false;
                            armContainer = created;
                            prefs().edit().putInt(PREF_ARM_CONTAINER_ID, created.id).apply();
                            refreshState();
                            then.run();
                        });
                    });
                }));
            }
            catch (Exception e) {
                Log.e(TAG, "ARM64EC container", e);
                ui.post(() -> {
                    busy = false;
                    prefs().edit().putBoolean(PREF_ENGINE_ARM, false).apply();
                    updateEngineButton();
                    refreshState();
                    then.run();
                });
            }
        });
    }

    /**
     * FEX settings for the game in the ARM64EC container. Smooth: memory ordering kept only where
     * Unity's threads need it (TSO on, vector/memcpy TSO off), multi-block translation on, fast x87.
     * Stable: FEX's safer half-barrier ordering and single-block translation.
     */
    private void writeFexConfig(Container arm) {
        boolean stable = stableMode();
        try {
            JSONObject opts = new JSONObject()
                    .put("Multiblock", stable ? "0" : "1")
                    .put("TSOEnabled", "1")
                    .put("VectorTSOEnabled", "0")
                    .put("MemcpySetTSOEnabled", "0")
                    .put("HalfBarrierTSOEnabled", stable ? "1" : "0")
                    .put("X87ReducedPrecision", "1");
            String json = new JSONObject().put("Config", opts).toString();
            File dir = new File(arm.getRootDir(), ".fex-emu/AppConfig");
            if (!dir.isDirectory()) dir.mkdirs();
            FileUtils.writeString(new File(dir, TugboatConfig.GAME_EXE + ".json"), json);
            FileUtils.writeString(new File(dir, TugboatConfig.GAME_EXE.toLowerCase() + ".json"), json);
        }
        catch (Exception e) {
            Log.e(TAG, "FEX config", e);
        }
    }

    /** The ARM64EC container uses the main one's game folder and save folder (links, no copies). */
    private void linkSharedFiles(Container arm) throws IOException {
        link(new File(arm.getRootDir(), ".wine/drive_c/Games"), gamesDir());
        File saves = new File(container.getRootDir(), ".wine/drive_c/users/" + ImageFs.USER + "/AppData/Roaming/TugboatSaves");
        if (!saves.isDirectory()) saves.mkdirs();
        link(new File(arm.getRootDir(), ".wine/drive_c/users/" + ImageFs.USER + "/AppData/Roaming/TugboatSaves"), saves);
    }

    private static void link(File at, File target) throws IOException {
        java.nio.file.Path p = at.toPath();
        if (java.nio.file.Files.isSymbolicLink(p)) {
            if (java.nio.file.Files.readSymbolicLink(p).equals(target.toPath())) return;
            java.nio.file.Files.delete(p);
        }
        else if (at.exists()) {
            String[] inside = at.list();
            if (at.isDirectory() && (inside == null || inside.length == 0)) at.delete();
            else if (!at.renameTo(new File(at.getPath() + ".old-" + System.currentTimeMillis()))) throw new IOException("can't move " + at);
        }
        File parent = at.getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        java.nio.file.Files.createSymbolicLink(p, target.toPath());
    }

    private boolean flickerFix() {
        return prefs().getBoolean(PREF_FLICKER_FIX, true);
    }

    private void toggleFlickerFix() {
        prefs().edit().putBoolean(PREF_FLICKER_FIX, !flickerFix()).apply();
        if (container != null && isGameInstalled()) writeShortcut();
        updateFlickerButton();
        Toast.makeText(this, flickerFix()
                ? "Flicker fix on (GPU compression and early depth test off)"
                : "Flicker fix off: a little faster, but may flicker", Toast.LENGTH_SHORT).show();
    }

    private void updateFlickerButton() {
        if (flickerButton != null) {
            flickerButton.setText(flickerFix() ? "Flicker fix: On (tap to turn off)" : "Flicker fix: Off (tap to turn on)");
        }
    }

    private void pickResolution() {
        new AlertDialog.Builder(this)
                .setTitle("Game resolution")
                .setSingleChoiceItems(TugboatConfig.RESOLUTION_NAMES, TugboatConfig.resolutionIndex(this), (dialog, which) -> {
                    dialog.dismiss();
                    prefs().edit().putInt(TugboatConfig.PREF_RESOLUTION, which).apply();
                    if (container != null && isGameInstalled()) writeShortcut();
                    updateResolutionButton();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void updateResolutionButton() {
        if (resolutionButton != null) {
            int[] r = TugboatConfig.RESOLUTIONS[TugboatConfig.resolutionIndex(this)];
            resolutionButton.setText("Resolution: " + r[0] + " x " + r[1] + " (tap to change)");
        }
    }

    private void pickHud() {
        new AlertDialog.Builder(this)
                .setTitle("Touch HUD")
                .setSingleChoiceItems(TugboatSkin.HUD_NAMES, TugboatSkin.hudStyle(this), (dialog, which) -> {
                    dialog.dismiss();
                    TugboatSkin.setHudStyle(this, which);
                    if (container != null && isGameInstalled()) writeShortcut();
                    updateHudButton();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void updateHudButton() {
        if (hudButton != null) {
            String name = TugboatSkin.HUD_NAMES[TugboatSkin.hudStyle(this)];
            int cut = name.indexOf(" (");
            hudButton.setText("Touch HUD: " + (cut > 0 ? name.substring(0, cut) : name) + " (tap to change)");
        }
    }

    private boolean stableMode() {
        return prefs().getBoolean(PREF_STABLE_MODE, false);
    }

    private void toggleMode() {
        prefs().edit().putBoolean(PREF_STABLE_MODE, !stableMode()).apply();
        if (container != null && isGameInstalled()) writeShortcut();
        updateModeButton();
        Toast.makeText(this, stableMode() ? "Stable mode: slower, but safer if the game crashes, freezes or flickers" : "Smooth mode: best performance", Toast.LENGTH_SHORT).show();
    }

    private void updateModeButton() {
        if (modeButton != null) {
            modeButton.setText(stableMode() ? "Mode: Stable (tap for Smooth)" : "Mode: Smooth (tap for Stable)");
        }
    }

    private void updateDriverButton() {
        if (driverButton != null) {
            driverButton.setText("GPU driver: " + driverLabel(currentDriver()) + " (tap to change)");
        }
    }

    // ---------------------------------------------------------------- UI

    private SharedPreferences prefs() {
        return PreferenceManager.getDefaultSharedPreferences(this);
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private void setStatus(String text, boolean working) {
        if (statusView != null) statusView.setText(text);
        if (progressBar != null) progressBar.setVisibility(working ? View.VISIBLE : View.GONE);
    }

    private void showButtons(boolean play, boolean importButtons, boolean advanced) {
        playButton.setVisibility(play ? View.VISIBLE : View.GONE);
        folderButton.setVisibility(importButtons ? View.VISIBLE : View.GONE);
        zipButton.setVisibility(importButtons ? View.VISIBLE : View.GONE);
        folderButton.setText(play ? "Re-import game folder" : "Import game folder");
        zipButton.setText(play ? "Re-import from .zip" : "Import from .zip");
        driverButton.setVisibility(play ? View.VISIBLE : View.GONE);
        modeButton.setVisibility(play ? View.VISIBLE : View.GONE);
        engineButton.setVisibility(play ? View.VISIBLE : View.GONE);
        resolutionButton.setVisibility(play ? View.VISIBLE : View.GONE);
        fpsButton.setVisibility(play ? View.VISIBLE : View.GONE);
        backgroundButton.setVisibility(play ? View.VISIBLE : View.GONE);
        flickerButton.setVisibility(play ? View.VISIBLE : View.GONE);
        hudButton.setVisibility(play ? View.VISIBLE : View.GONE);
        testButton.setVisibility(play ? View.VISIBLE : View.GONE);
        logsButton.setVisibility(play ? View.VISIBLE : View.GONE);
        updateHudButton();
        advancedButton.setVisibility(advanced ? View.VISIBLE : View.GONE);
        updateButton.setVisibility(advanced ? View.VISIBLE : View.GONE);
    }

    private Button makeButton(String text, int color, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(16);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(14));
        b.setBackground(bg);
        b.setOnClickListener(listener);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(320), dp(52));
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.topMargin = dp(10);
        b.setLayoutParams(lp);
        return b;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(dp(24), dp(28), dp(24), dp(28));

        TextView title = new TextView(this);
        title.setText("Tugboat's Boneventure");
        title.setTextColor(Color.WHITE);
        title.setTextSize(30);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitleView = subtitle;
        subtitle.setText("Android launcher · build " + TugboatUpdater.installedBuild(this));
        subtitle.setTextColor(0xFF9FC6E8);
        subtitle.setTextSize(14);
        subtitle.setGravity(Gravity.CENTER);
        root.addView(subtitle);

        progressBar = new ProgressBar(this);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(40), dp(40));
        plp.gravity = Gravity.CENTER_HORIZONTAL;
        plp.topMargin = dp(18);
        progressBar.setLayoutParams(plp);
        root.addView(progressBar);

        statusView = new TextView(this);
        statusView.setTextColor(0xFFE6EEF5);
        statusView.setTextSize(15);
        statusView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(14);
        slp.bottomMargin = dp(8);
        statusView.setLayoutParams(slp);
        root.addView(statusView);

        playButton = makeButton("Play", 0xFFE0662F, v -> launchGame());
        playButton.setTextSize(20);
        playButton.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(playButton);
        folderButton = makeButton("Import game folder", 0xFF2D6A9F, v -> pickFolder());
        root.addView(folderButton);
        zipButton = makeButton("Import from .zip", 0xFF2D6A9F, v -> pickZip());
        root.addView(zipButton);
        driverButton = makeButton("Graphics", 0xFF3B4A5C, v -> toggleDriver());
        root.addView(driverButton);
        resolutionButton = makeButton("Resolution", 0xFF3B4A5C, v -> pickResolution());
        root.addView(resolutionButton);
        engineButton = makeButton("Engine", 0xFF3B4A5C, v -> toggleEngine());
        root.addView(engineButton);
        modeButton = makeButton("Mode", 0xFF3B4A5C, v -> toggleMode());
        root.addView(modeButton);
        fpsButton = makeButton("FPS counter", 0xFF3B4A5C, v -> toggleFps());
        root.addView(fpsButton);
        backgroundButton = makeButton("Background", 0xFF3B4A5C, v -> openBackgroundSetting());
        root.addView(backgroundButton);
        flickerButton = makeButton("Flicker fix", 0xFF3B4A5C, v -> toggleFlickerFix());
        root.addView(flickerButton);
        hudButton = makeButton("Touch HUD", 0xFF3B4A5C, v -> pickHud());
        root.addView(hudButton);
        testButton = makeButton("Controller test (Windows Game Controllers panel)", 0xFF3B4A5C, v -> launchControllerTest());
        root.addView(testButton);
        logsButton = makeButton("Save game logs to Downloads", 0xFF3B4A5C, v -> exportLogs());
        root.addView(logsButton);
        updateButton = makeButton("Check for updates", 0xFF3B4A5C, v -> checkForUpdate(false, null));
        root.addView(updateButton);
        advancedButton = makeButton("Advanced settings", 0xFF3B4A5C, v -> startActivity(new Intent(this, MainActivity.class)));
        root.addView(advancedButton);

        showButtons(false, false, false);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(0xFF0E2233);
        scroll.addView(root);
        setContentView(scroll);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try {
            unregisterReceiver(installReceiver);
        }
        catch (IllegalArgumentException ignored) {}
        worker.shutdown();
    }
}
