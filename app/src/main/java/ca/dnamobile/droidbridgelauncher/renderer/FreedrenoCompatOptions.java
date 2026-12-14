package ca.dnamobile.droidbridgelauncher.renderer;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Map;

import ca.dnamobile.droidbridgelauncher.settings.LauncherPreferences;

public final class FreedrenoCompatOptions {
    public static final String ENV_DEV_FEATURES = "FD_DEV_FEATURES";
    public static final String ENV_FREEDRENO_DEBUG = "FD_MESA_DEBUG";
    public static final String ENV_TURNIP_DEBUG = "TU_DEBUG";
    private static final String UBWC_FLAG_HINT = "enable_tp_ubwc_flag_hint=1";

    private FreedrenoCompatOptions() {
    }

    @NonNull
    public static String apply(
            @NonNull Context context,
            @Nullable RendererInterface renderer,
            boolean systemVulkan,
            @NonNull Map<String, String> environment
    ) {
        boolean freedreno = DroidBridgeMesaSupport.isLegacyFreedrenoRenderer(renderer);
        boolean turnip = DroidBridgeMesaSupport.isMesaZinkTurnipRenderer(renderer);
        if (!freedreno && !turnip) {
            return "Freedreno compatibility options skipped: renderer is not DroidBridge Mesa";
        }

        boolean ubwcHint = LauncherPreferences.isFreedrenoUbwcFlagHintEnabled(context);
        boolean sysmem = LauncherPreferences.isFreedrenoSysmemRenderingEnabled(context);
        if (ubwcHint) {
            appendFlag(environment, ENV_DEV_FEATURES, UBWC_FLAG_HINT, ';');
        }
        if (sysmem) {
            appendFlag(environment, freedreno ? ENV_FREEDRENO_DEBUG : ENV_TURNIP_DEBUG, "sysmem", ',');
        }

        String path = freedreno ? "Freedreno" : "Turnip";
        return path + " compatibility options applied"
                + " ubwcHint=" + ubwcHint
                + " sysmem=" + sysmem
                + " systemVulkan=" + systemVulkan;
    }

    private static void appendFlag(
            @NonNull Map<String, String> environment,
            @NonNull String key,
            @NonNull String flag,
            char separator
    ) {
        String current = environment.get(key);
        if (current == null || current.trim().isEmpty()) {
            environment.put(key, flag);
            return;
        }
        for (String existing : current.split(java.util.regex.Pattern.quote(String.valueOf(separator)))) {
            if (flag.equalsIgnoreCase(existing.trim())) return;
        }
        environment.put(key, current + separator + flag);
    }
}
