package ca.dnamobile.droidbridgelauncher.logs;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import ca.dnamobile.droidbridgelauncher.R;
import ca.dnamobile.droidbridgelauncher.settings.LauncherPreferences;
import ca.dnamobile.droidbridgelauncher.utils.path.PathManager;

public final class LauncherLogManager {
    private static final String PREFS = "launcher_log_manager";
    private static final String KEY_KEEP_HISTORY = "keep_log_history";
    private static final Object LOCK = new Object();
    private static volatile Context appContext;

    private LauncherLogManager() {
    }

    public static void append(@NonNull String message) {
        String line = LatestLogTextFilter.cleanRealtimeLine(message);
        if (line == null) return;
        synchronized (LOCK) {
            String logDirectory = PathManager.DIR_LAUNCHER_LOG;
            if (logDirectory == null || logDirectory.trim().isEmpty()) {
                Context context = appContext;
                if (context == null) {
                    Log.w("LauncherLogManager", "PathManager is not initialized; dropping launcher log line");
                    return;
                }
                logDirectory = new File(context.getFilesDir(), "launcher_log").getAbsolutePath();
            }
            File file = new File(logDirectory, "latestlog.txt");
            File parent = file.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
                Log.e("LauncherLogManager", "Cannot create log directory " + parent);
                return;
            }
            try (FileOutputStream output = new FileOutputStream(file, true)) {
                output.write((line + '\n').getBytes(StandardCharsets.UTF_8));
            } catch (IOException exception) {
                Log.e("LauncherLogManager", "Could not append launcher log", exception);
            }
        }
    }

    public static void beginLatestLog(@NonNull Context context, @NonNull String versionId) {
        init(context);
        synchronized (LOCK) {
            File latest = getLatestLogFile(context);
            File parent = latest.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
                Log.e("LauncherLogManager", "Cannot create log directory " + parent);
                return;
            }
            preserveFileIfEnabled(context, latest, versionId);
            try (FileOutputStream output = new FileOutputStream(latest, false)) {
                output.write(("DroidBridge launch log: " + versionId + "\n"
                        + "Started: " + new Date() + "\n\n").getBytes(StandardCharsets.UTF_8));
            } catch (IOException exception) {
                Log.e("LauncherLogManager", "Could not start latest log", exception);
            }
        }
    }

    public static void preserveLatestLogIfEnabled(@NonNull Context context, @NonNull String label) {
        init(context);
        synchronized (LOCK) {
            preserveFileIfEnabled(context, getLatestLogFile(context), label);
        }
    }

    public static boolean isKeepLogHistoryEnabled(@NonNull Context context) {
        return preferences(context).getBoolean(KEY_KEEP_HISTORY, false);
    }

    public static void setKeepLogHistoryEnabled(@NonNull Context context, boolean enabled) {
        preferences(context).edit().putBoolean(KEY_KEEP_HISTORY, enabled).apply();
        init(context);
    }

    @NonNull
    public static File getLatestLogFile(@NonNull Context context) {
        init(context);
        String directory = PathManager.DIR_LAUNCHER_LOG;
        if (directory == null || directory.trim().isEmpty()) {
            directory = new File(context.getFilesDir(), "launcher_log").getAbsolutePath();
        }
        return new File(directory, "latestlog.txt");
    }

    @NonNull
    public static File resolveLatestLogFile(@NonNull Context context) {
        File launcherLog = getLatestLogFile(context);
        if (launcherLog.isFile()) return launcherLog;

        String minecraftHome = PathManager.DIR_MINECRAFT_HOME;
        if (minecraftHome != null && !minecraftHome.trim().isEmpty()) {
            File latest = new File(new File(minecraftHome, "logs"), "latestlog.txt");
            if (latest.isFile()) return latest;
            File standard = new File(new File(minecraftHome, "logs"), "latest.log");
            if (standard.isFile()) return standard;
        }
        return launcherLog;
    }

    public static void shareLogs(@NonNull Context context) {
        if (!LauncherPreferences.isShareLogChooserEnabled(context)) {
            shareLatestLog(context);
            return;
        }
        new AlertDialog.Builder(context)
                .setTitle(R.string.button_share_logs)
                .setItems(new String[]{"Minecraft latest log", "DroidBridge diagnostics"},
                        (dialog, which) -> {
                            if (which == 0) shareLatestLog(context);
                            else LauncherDiagnosticLog.share(context);
                        })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    public static void shareLatestLog(@NonNull Context context) {
        shareFile(context, resolveLatestLogFile(context), "Share Minecraft latest log");
    }

    public static void shareLatestHorizonCrashReport(@NonNull Context context) {
        File source = resolveLatestLogFile(context);
        File engineError = new File(
                ca.dnamobile.droidbridgelauncher.engine.horizon.HorizonEngine.engineHome(context),
                "android-error.txt"
        );
        if (!engineError.isFile()) {
            shareFile(context, source, "Share Horizon crash report");
            return;
        }
        File report = new File(context.getCacheDir(), "horizon-crash-report.txt");
        try (FileOutputStream output = new FileOutputStream(report, false)) {
            output.write(("Horizon engine error:\n").getBytes(StandardCharsets.UTF_8));
            copy(engineError, output);
            output.write("\n\nMinecraft log:\n".getBytes(StandardCharsets.UTF_8));
            if (source.isFile()) copy(source, output);
        } catch (IOException exception) {
            Log.e("LauncherLogManager", "Could not prepare Horizon crash report", exception);
            shareFile(context, source, "Share Horizon crash report");
            return;
        }
        shareFile(context, report, "Share Horizon crash report");
    }

    private static void shareFile(@NonNull Context context, @Nullable File file, @NonNull String title) {
        if (file == null || !file.isFile()) {
            Toast.makeText(context, "No log file is available to share.", Toast.LENGTH_SHORT).show();
            return;
        }
        File shareCopy = new File(context.getCacheDir(), "droidbridge-log-share.txt");
        try (FileInputStream input = new FileInputStream(file);
             FileOutputStream output = new FileOutputStream(shareCopy, false)) {
            byte[] buffer = new byte[32 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        } catch (IOException exception) {
            Log.e("LauncherLogManager", "Could not prepare log for sharing", exception);
            Toast.makeText(context, "Could not prepare the log for sharing.", Toast.LENGTH_LONG).show();
            return;
        }
        Uri uri = FileProvider.getUriForFile(
                context,
                context.getPackageName() + ".fileprovider",
                shareCopy
        );
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_STREAM, uri);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        context.startActivity(Intent.createChooser(intent, title));
    }

    @NonNull
    private static SharedPreferences preferences(@NonNull Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static void init(@NonNull Context context) {
        appContext = context.getApplicationContext();
    }

    private static void preserveFileIfEnabled(
            @NonNull Context context,
            @NonNull File source,
            @NonNull String label
    ) {
        if (!isKeepLogHistoryEnabled(context) || !source.isFile() || source.length() == 0L) return;
        File history = new File(source.getParentFile(), "history");
        if (!history.exists() && !history.mkdirs() && !history.isDirectory()) {
            Log.e("LauncherLogManager", "Cannot create log history directory " + history);
            return;
        }
        String safeLabel = label.replaceAll("[^A-Za-z0-9._-]", "_");
        if (safeLabel.length() > 80) safeLabel = safeLabel.substring(0, 80);
        String timestamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        File archived = new File(history, timestamp + "-" + safeLabel + ".log");
        try (FileInputStream input = new FileInputStream(source);
             FileOutputStream output = new FileOutputStream(archived, false)) {
            byte[] buffer = new byte[32 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        } catch (IOException exception) {
            Log.e("LauncherLogManager", "Could not preserve launcher log", exception);
            return;
        }

        File[] files = history.listFiles((directory, name) -> name.endsWith(".log"));
        if (files == null || files.length <= 20) return;
        java.util.Arrays.sort(files, (left, right) -> Long.compare(left.lastModified(), right.lastModified()));
        for (int i = 0; i < files.length - 20; i++) {
            if (!files[i].delete()) Log.w("LauncherLogManager", "Could not remove old log " + files[i]);
        }
    }

    private static void copy(@NonNull File source, @NonNull FileOutputStream output) throws IOException {
        try (FileInputStream input = new FileInputStream(source)) {
            byte[] buffer = new byte[32 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        }
    }
}
