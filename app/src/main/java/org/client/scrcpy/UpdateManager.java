package org.client.scrcpy;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import org.client.scrcpy.utils.Progress;
import org.client.scrcpy.utils.ThreadUtils;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Checks the latest GitHub release on app launch and installs a newer APK.
 */
public final class UpdateManager {

    private static final String TAG = "Scrcpy";
    private static final String RELEASE_API =
            "https://api.github.com/repos/semogaberdampak/screenFA/releases/latest";
    private static final int CONNECT_TIMEOUT_MS = 10000;
    private static final int READ_TIMEOUT_MS = 15000;

    private static volatile boolean checkedThisProcess = false;
    private static volatile boolean waitingForInstallPermission = false;

    private UpdateManager() {
    }

    private static final class ReleaseInfo {
        String versionName;
        String apkUrl;
    }

    /**
     * Run once per app process. Safe to call from Activity.onCreate.
     */
    public static void checkOnLaunch(final Activity activity) {
        if (activity == null || checkedThisProcess) {
            return;
        }
        checkedThisProcess = true;
        ThreadUtils.execute(() -> {
            try {
                final ReleaseInfo info = fetchLatestRelease();
                if (info == null || info.apkUrl == null || info.versionName == null) {
                    return;
                }
                if (!isNewerVersion(info.versionName, BuildConfig.VERSION_NAME)) {
                    return;
                }
                Log.i(TAG, "Update available: " + info.versionName
                        + " (current " + BuildConfig.VERSION_NAME + ")");
                ThreadUtils.post(() -> {
                    if (!activity.isFinishing()) {
                        showUpdateDialog(activity, info);
                    }
                });
            } catch (Exception e) {
                Log.e(TAG, "Update check failed: " + e.getMessage());
            }
        });
    }

    private static void showUpdateDialog(final Activity activity, final ReleaseInfo info) {
        new AlertDialog.Builder(activity)
                .setTitle(R.string.update_available_title)
                .setMessage(activity.getString(R.string.update_available_message,
                        info.versionName, BuildConfig.VERSION_NAME))
                .setPositiveButton(R.string.update_action_install, (dialog, which) ->
                        downloadAndInstall(activity, info.apkUrl))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static void downloadAndInstall(final Activity activity, final String apkUrl) {
        Progress.showDialog(activity, activity.getString(R.string.update_downloading), true);
        ThreadUtils.execute(() -> {
            File apkFile = null;
            try {
                apkFile = downloadApk(activity, apkUrl);
            } catch (Exception e) {
                Log.e(TAG, "Update download failed: " + e.getMessage());
            }
            final boolean ok = apkFile != null && apkFile.exists();
            Progress.closeDialog();
            ThreadUtils.post(() -> {
                if (activity.isFinishing()) {
                    return;
                }
                if (!ok) {
                    new AlertDialog.Builder(activity)
                            .setTitle(R.string.update_available_title)
                            .setMessage(R.string.update_download_failed)
                            .setPositiveButton(android.R.string.ok, null)
                            .show();
                    return;
                }
                installApk(activity);
            });
        });
    }

    /**
     * Install the downloaded APK when the "install unknown apps" permission is
     * granted, for example after the user comes back from system settings.
     */
    public static void installPendingIfAllowed(Activity activity) {
        if (activity == null || !waitingForInstallPermission) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !activity.getPackageManager().canRequestPackageInstalls()) {
            return;
        }
        waitingForInstallPermission = false;
        installApk(activity);
    }

    private static void installApk(Activity activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !activity.getPackageManager().canRequestPackageInstalls()) {
            // Ask the user to allow installs from this app, then come back.
            waitingForInstallPermission = true;
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + activity.getPackageName()));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(intent);
            } catch (ActivityNotFoundException e) {
                Log.e(TAG, "Cannot open unknown sources settings: " + e.getMessage());
            }
            return;
        }
        File apk = UpdateFileProvider.getApkFile(activity);
        if (!apk.exists() || apk.length() == 0) {
            return;
        }
        Uri uri = UpdateFileProvider.getUri(activity);
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(uri, "application/vnd.android.package-archive");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            activity.startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Log.e(TAG, "Cannot start installer: " + e.getMessage());
            // Remove the stale APK so it is downloaded again next time.
            apk.delete();
        }
    }

    private static ReleaseInfo fetchLatestRelease() throws Exception {
        HttpURLConnection connection = null;
        try {
            URL url = new URL(RELEASE_API);
            connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestProperty("User-Agent", "ScrcpyForAndroid");
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            int code = connection.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                Log.i(TAG, "Update check HTTP " + code);
                return null;
            }
            String body = readAll(connection.getInputStream());
            JSONObject json = new JSONObject(body);
            ReleaseInfo info = new ReleaseInfo();
            info.versionName = cleanVersion(json.optString("tag_name", ""));
            JSONArray assets = json.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.optJSONObject(i);
                    if (asset == null) {
                        continue;
                    }
                    String name = asset.optString("name", "");
                    String downloadUrl = asset.optString("browser_download_url", "");
                    if (name.toLowerCase().endsWith(".apk") && !downloadUrl.isEmpty()) {
                        info.apkUrl = downloadUrl;
                        break;
                    }
                }
            }
            return info;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static File downloadApk(Activity activity, String apkUrl) throws Exception {
        File dir = UpdateFileProvider.getUpdateDir(activity);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new Exception("Cannot create update directory");
        }
        File target = UpdateFileProvider.getApkFile(activity);
        File temp = new File(dir, "update.apk.part");
        if (temp.exists() && !temp.delete()) {
            throw new Exception("Cannot delete old partial file");
        }
        HttpURLConnection connection = null;
        InputStream in = null;
        FileOutputStream out = null;
        try {
            URL url = new URL(apkUrl);
            connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestProperty("User-Agent", "ScrcpyForAndroid");
            connection.setInstanceFollowRedirects(true);
            int code = connection.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new Exception("HTTP " + code);
            }
            int total = connection.getContentLength();
            in = connection.getInputStream();
            out = new FileOutputStream(temp);
            byte[] buffer = new byte[16 * 1024];
            long written = 0;
            int lastPercent = -1;
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                written += read;
                if (total > 0) {
                    int percent = (int) (written * 100 / total);
                    if (percent != lastPercent) {
                        lastPercent = percent;
                        Progress.updateDialog(percent);
                    }
                }
            }
            out.flush();
            out.close();
            out = null;
            if (target.exists() && !target.delete()) {
                throw new Exception("Cannot replace old update file");
            }
            if (!temp.renameTo(target)) {
                throw new Exception("Cannot save update file");
            }
            return target;
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Exception ignored) {
                }
            }
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
            if (connection != null) {
                connection.disconnect();
            }
            if (temp.exists()) {
                temp.delete();
            }
        }
    }

    private static String readAll(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        byte[] buffer = new byte[8 * 1024];
        int read;
        while ((read = in.read(buffer)) != -1) {
            sb.append(new String(buffer, 0, read, "UTF-8"));
        }
        in.close();
        return sb.toString();
    }

    static String cleanVersion(String tag) {
        if (tag == null) {
            return "";
        }
        String value = tag.trim();
        if (value.startsWith("v") || value.startsWith("V")) {
            value = value.substring(1);
        }
        return value;
    }

    /**
     * Compare dotted version names. Returns true when remote is newer.
     */
    static boolean isNewerVersion(String remote, String current) {
        int[] r = parseVersion(remote);
        int[] c = parseVersion(current);
        for (int i = 0; i < 3; i++) {
            if (r[i] != c[i]) {
                return r[i] > c[i];
            }
        }
        return false;
    }

    private static int[] parseVersion(String version) {
        int[] parts = new int[]{0, 0, 0};
        if (version == null) {
            return parts;
        }
        String clean = cleanVersion(version);
        // Drop suffixes such as "-debug" or "+build".
        int suffix = clean.indexOf('-');
        if (suffix >= 0) {
            clean = clean.substring(0, suffix);
        }
        suffix = clean.indexOf('+');
        if (suffix >= 0) {
            clean = clean.substring(0, suffix);
        }
        String[] split = clean.split("\\.");
        for (int i = 0; i < 3 && i < split.length; i++) {
            try {
                parts[i] = Integer.parseInt(split[i].trim());
            } catch (NumberFormatException ignored) {
                parts[i] = 0;
            }
        }
        return parts;
    }
}
