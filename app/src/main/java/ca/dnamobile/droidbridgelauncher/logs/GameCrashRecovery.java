package ca.dnamobile.droidbridgelauncher.logs;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

public final class GameCrashRecovery {
    private static final String PREFS = "game_crash_recovery";
    private static final String KEY_STARTED_AT = "started_at";
    private static final String KEY_VERSION = "version";

    private GameCrashRecovery() {
    }

    public static void markLaunchStarted(
            @NonNull Context context,
            @Nullable String versionId,
            @Nullable String instanceKey
    ) {
        preferences(context).edit()
                .putLong(KEY_STARTED_AT, System.currentTimeMillis())
                .putString(KEY_VERSION, versionId == null ? "" : versionId)
                .putString("instance", instanceKey == null ? "" : instanceKey)
                .apply();
    }

    public static void markLaunchCompleted(@NonNull Context context) {
        preferences(context).edit()
                .remove(KEY_STARTED_AT)
                .remove(KEY_VERSION)
                .remove("instance")
                .apply();
    }

    public static void showPendingCrashIfAny(@NonNull Activity activity) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        SharedPreferences preferences = preferences(activity);
        long startedAt = preferences.getLong(KEY_STARTED_AT, 0L);
        if (startedAt == 0L) return;
        long age = System.currentTimeMillis() - startedAt;
        if (age < 0L || age > 7L * 24L * 60L * 60L * 1000L) {
            markLaunchCompleted(activity);
            return;
        }
        String version = preferences.getString(KEY_VERSION, "");
        markLaunchCompleted(activity);
        String message = "DroidBridge did not record a normal game shutdown"
                + (version == null || version.trim().isEmpty() ? "." : " while running " + version + ".");
        new AlertDialog.Builder(activity)
                .setTitle("Previous game session stopped")
                .setMessage(message + " You can share the latest log to help diagnose the problem.")
                .setPositiveButton("Share log", (dialog, which) ->
                        LauncherLogManager.shareLatestLog(activity))
                .setNegativeButton(android.R.string.ok, null)
                .show();
    }

    @NonNull
    private static SharedPreferences preferences(@NonNull Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
