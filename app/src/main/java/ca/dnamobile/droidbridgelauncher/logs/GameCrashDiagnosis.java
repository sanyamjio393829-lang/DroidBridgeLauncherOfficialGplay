package ca.dnamobile.droidbridgelauncher.logs;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

public final class GameCrashDiagnosis {
    private static final int MAX_LOG_BYTES = 512 * 1024;

    private GameCrashDiagnosis() {
    }

    @Nullable
    public static Diagnosis analyze(@Nullable File logFile, int exitCode) {
        if (exitCode == 0) return null;
        String log = readTail(logFile).toLowerCase(Locale.ROOT);
        if (log.contains("unsupportedclassversionerror")
                || log.contains("has been compiled by a more recent version of the java runtime")) {
            return new Diagnosis("Java version mismatch",
                    "The selected game or a mod requires a newer Java runtime than this instance uses. "
                            + "Choose a compatible runtime or Minecraft version, then try again.");
        }
        if (log.contains("outofmemoryerror") || log.contains("failed to allocate")
                || log.contains("could not reserve enough space")) {
            return new Diagnosis("Not enough memory",
                    "The game ran out of memory. Close other apps, reduce the instance memory limit, "
                            + "or remove memory-heavy mods.");
        }
        if (log.contains("vk_error") || log.contains("vkcreate") || log.contains("vulkan")
                && (log.contains("failed") || log.contains("error"))) {
            return new Diagnosis("Graphics driver failure",
                    "The Vulkan renderer or device driver failed while starting the game. "
                            + "Try the OpenGL renderer or a different Mesa driver.");
        }
        if (log.contains("egl_bad_alloc") || log.contains("gl_out_of_memory")
                || log.contains("libvulkan") || log.contains("freedreno") || log.contains("turnip")
                || log.contains("zink") || log.contains("signal 11")) {
            return new Diagnosis("Graphics or native library failure",
                    "A graphics driver or native library appears to have failed. Try another renderer "
                            + "or disable recently added rendering mods.");
        }
        if (log.contains("noclassdeffounderror") || log.contains("classnotfoundexception")
                || log.contains("modloading") || log.contains("modloadingfailure")) {
            return new Diagnosis("Mod or game dependency error",
                    "A game or mod dependency could not be loaded. Check that the loader and mods "
                            + "match the selected Minecraft version.");
        }
        return new Diagnosis("Game stopped unexpectedly",
                "The game exited with code " + exitCode + ". Check the shared latest log for the "
                        + "first error above the final shutdown messages.");
    }

    @NonNull
    private static String readTail(@Nullable File file) {
        if (file == null || !file.isFile()) return "";
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            long start = Math.max(0L, input.length() - MAX_LOG_BYTES);
            input.seek(start);
            byte[] bytes = new byte[(int) (input.length() - start)];
            input.readFully(bytes);
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            return "";
        }
    }

    public static final class Diagnosis {
        @NonNull public final String title;
        @NonNull private final String message;

        private Diagnosis(@NonNull String title, @NonNull String message) {
            this.title = title;
            this.message = message;
        }

        @NonNull
        public String buildMessage(int exitCode) {
            return message + "\n\nExit code: " + exitCode;
        }
    }
}
