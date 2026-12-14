package ca.dnamobile.droidbridgelauncher.logs;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import ca.dnamobile.droidbridgelauncher.utils.path.PathManager;

public final class LauncherDiagnosticLog {
    private static final String PREFS = "launcher_diagnostic_log";
    private static final String KEY_ENABLED = "enabled";
    private static final Object LOCK = new Object();
    private static volatile Context appContext;

    private LauncherDiagnosticLog() {
    }

    public static void init(@NonNull Context context) {
        appContext = context.getApplicationContext();
    }

    public static boolean isEnabled(@NonNull Context context) {
        return preferences(context).getBoolean(KEY_ENABLED, false);
    }

    public static void setEnabled(@NonNull Context context, boolean enabled) {
        preferences(context).edit().putBoolean(KEY_ENABLED, enabled).apply();
        init(context);
        if (enabled) {
            i("LauncherDiagnosticLog", "Diagnostic logging enabled");
        } else {
            i("LauncherDiagnosticLog", "Diagnostic logging disabled");
        }
    }

    public static void i(@NonNull String tag, @NonNull String message) {
        write(tag, "I", message, null);
    }

    public static void e(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
        write(tag, "E", message, throwable);
    }

    public static void share(@NonNull Context context) {
        File logFile = getLogFile(context);
        if (!logFile.isFile() || logFile.length() == 0L) {
            Toast.makeText(context, "No launcher diagnostics are available.", Toast.LENGTH_SHORT).show();
            return;
        }
        File shareFile = new File(context.getCacheDir(), "launcher-diagnostics-share.log");
        try {
            copy(logFile, shareFile);
        } catch (IOException exception) {
            Log.e("LauncherDiagnosticLog", "Could not prepare diagnostics for sharing", exception);
            Toast.makeText(context, "Could not prepare launcher diagnostics for sharing.", Toast.LENGTH_LONG).show();
            return;
        }
        Uri uri = FileProvider.getUriForFile(
                context,
                context.getPackageName() + ".fileprovider",
                shareFile
        );
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_STREAM, uri);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        context.startActivity(Intent.createChooser(intent, "Share DroidBridge diagnostics"));
    }

    @NonNull
    private static File getLogFile(@NonNull Context context) {
        String path = PathManager.DIR_LAUNCHER_LOG;
        File directory = path == null || path.trim().isEmpty()
                ? new File(context.getFilesDir(), "launcher_log")
                : new File(path);
        return new File(directory, "launcher-diagnostics.log");
    }

    @NonNull
    private static SharedPreferences preferences(@NonNull Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static void write(
            @NonNull String tag,
            @NonNull String level,
            @NonNull String message,
            @Nullable Throwable throwable
    ) {
        Context context = appContext;
        if (context == null || !isEnabled(context)) return;
        String safeMessage = LatestLogTextFilter.cleanRealtimeLine(message);
        StringBuilder record = new StringBuilder();
        record.append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT).format(new Date()))
                .append(' ').append(level).append('/').append(tag).append(": ")
                .append(safeMessage == null ? "" : safeMessage).append('\n');
        if (throwable != null) {
            StringWriter stack = new StringWriter();
            throwable.printStackTrace(new PrintWriter(stack));
            for (String line : stack.toString().split("\\r?\\n")) {
                String safeLine = LatestLogTextFilter.cleanRealtimeLine(line);
                record.append(safeLine == null ? "" : safeLine).append('\n');
            }
        }

        synchronized (LOCK) {
            File file = getLogFile(context);
            File parent = file.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
                Log.e("LauncherDiagnosticLog", "Cannot create diagnostics directory " + parent);
                return;
            }
            if (file.length() > 2L * 1024L * 1024L) {
                File previous = new File(file.getParentFile(), "launcher-diagnostics.previous.log");
                if (previous.exists() && !previous.delete()) {
                    Log.w("LauncherDiagnosticLog", "Cannot rotate diagnostics file " + previous);
                }
                if (!file.renameTo(previous)) {
                    Log.w("LauncherDiagnosticLog", "Cannot rotate diagnostics file " + file);
                }
            }
            try (FileOutputStream output = new FileOutputStream(file, true)) {
                output.write(record.toString().getBytes(StandardCharsets.UTF_8));
            } catch (IOException exception) {
                Log.e("LauncherDiagnosticLog", "Could not append diagnostics", exception);
            }
        }

        private static void copy(@NonNull File source, @NonNull File target) throws IOException {
            try (java.io.FileInputStream input = new java.io.FileInputStream(source);
                 FileOutputStream output = new FileOutputStream(target, false)) {
                byte[] buffer = new byte[32 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            }
        }
    }
}
