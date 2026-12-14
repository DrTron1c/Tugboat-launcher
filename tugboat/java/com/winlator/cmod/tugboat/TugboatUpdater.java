package com.winlator.cmod.tugboat;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * In-app updates from this app's GitHub releases. The build workflow publishes every build as the
 * "latest" release named "Tugboat launcher (build N)", and sets versionCode = 100 + N.
 * The new APK is streamed straight into a PackageInstaller session (no second 700 MB copy on disk)
 * and installed over the current app, keeping the imported game and settings.
 */
public final class TugboatUpdater {
    public static final String RELEASE_API = "https://api.github.com/repos/DrTron1c/Tugboat-launcher/releases/tags/latest";
    public static final String ACTION_INSTALL_STATUS = "com.winlator.cmod.tugboat.INSTALL_STATUS";
    private static final int VERSION_CODE_OFFSET = 100;

    public interface ProgressListener {
        void onProgress(long done, long total);
    }

    public static final class Release {
        public final int build;
        public final String apkUrl;
        public final long size;

        Release(int build, String apkUrl, long size) {
            this.build = build;
            this.apkUrl = apkUrl;
            this.size = size;
        }

        public String sizeText() {
            return size > 0 ? Math.round(size / 1_000_000.0) + " MB" : "about 700 MB";
        }
    }

    private TugboatUpdater() {}

    @SuppressWarnings("deprecation")
    public static int installedBuild(Context context) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            long code = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? info.getLongVersionCode() : info.versionCode;
            return (int) Math.max(0, code - VERSION_CODE_OFFSET);
        }
        catch (PackageManager.NameNotFoundException e) {
            return 0;
        }
    }

    /** Blocking network call; run it off the main thread. Returns null when there's nothing usable. */
    public static Release fetchLatest(int timeoutMs) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(RELEASE_API).openConnection();
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("User-Agent", "Tugboat-launcher");
            if (conn.getResponseCode() != 200) return null;

            ByteArrayOutputStream body = new ByteArrayOutputStream();
            try (InputStream in = conn.getInputStream()) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) > 0) body.write(buffer, 0, n);
            }
            JSONObject json = new JSONObject(new String(body.toByteArray(), StandardCharsets.UTF_8));

            Matcher m = Pattern.compile("build (\\d+)").matcher(json.optString("name", ""));
            if (!m.find()) return null;
            int build = Integer.parseInt(m.group(1));

            JSONArray assets = json.optJSONArray("assets");
            if (assets == null) return null;
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.getJSONObject(i);
                if (asset.optString("name", "").toLowerCase().endsWith(".apk")) {
                    return new Release(build, asset.getString("browser_download_url"), asset.optLong("size", 0));
                }
            }
            return null;
        }
        catch (Exception e) {
            return null;
        }
        finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static boolean canInstall(Context context) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.getPackageManager().canRequestPackageInstalls();
    }

    /**
     * Blocking: downloads the APK into an install session and commits it. The result arrives as an
     * ACTION_INSTALL_STATUS broadcast (the system asks the user to confirm the update).
     */
    public static void downloadAndInstall(Context context, Release release, ProgressListener listener) throws IOException {
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(context.getPackageName());
        if (release.size > 0) params.setSize(release.size);

        int sessionId = installer.createSession(params);
        PackageInstaller.Session session = installer.openSession(sessionId);
        boolean committed = false;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(release.apkUrl).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(60000);
            conn.setRequestProperty("User-Agent", "Tugboat-launcher");
            int code = conn.getResponseCode();
            if (code != 200) throw new IOException("download failed (HTTP " + code + ")");

            long total = conn.getContentLengthLong();
            if (total <= 0) total = release.size;

            try (InputStream in = new BufferedInputStream(conn.getInputStream(), 1 << 16);
                 OutputStream out = session.openWrite("tugboat.apk", 0, total > 0 ? total : -1)) {
                byte[] buffer = new byte[1 << 16];
                long done = 0, lastReport = 0;
                int n;
                while ((n = in.read(buffer)) > 0) {
                    out.write(buffer, 0, n);
                    done += n;
                    if (done - lastReport > 4_000_000L) {
                        lastReport = done;
                        listener.onProgress(done, total);
                    }
                }
                if (total > 0 && done < total) throw new IOException("download was cut off");
                session.fsync(out);
            }

            Intent status = new Intent(ACTION_INSTALL_STATUS).setPackage(context.getPackageName());
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) flags |= PendingIntent.FLAG_MUTABLE;
            PendingIntent pending = PendingIntent.getBroadcast(context, sessionId, status, flags);
            session.commit(pending.getIntentSender());
            committed = true;
        }
        finally {
            if (conn != null) conn.disconnect();
            try {
                if (!committed) session.abandon();
                session.close();
            }
            catch (RuntimeException ignored) {}
        }
    }
}
