package ca.dnamobile.droidbridgelauncher.logs;

import androidx.annotation.Nullable;

import java.util.regex.Pattern;

public final class LatestLogTextFilter {
    private static final int MAX_LINE_LENGTH = 32_768;
    private static final Pattern ANSI_ESCAPE = Pattern.compile("\\u001B\\[[;\\d]*[ -/]*[@-~]");
    private static final Pattern TOKEN = Pattern.compile(
            "(?i)(authorization\\s*[=:]\\s*bearer\\s+|bearer\\s+|"
                    + "(?:access[_-]?token|refresh[_-]?token|client[_-]?secret|authorization)\\s*[=:]\\s*)[^\\s,;]+"
    );

    private LatestLogTextFilter() {
    }

    @Nullable
    public static String cleanRealtimeLine(@Nullable String line) {
        if (line == null) return null;
        String cleaned = ANSI_ESCAPE.matcher(line).replaceAll("");
        cleaned = TOKEN.matcher(cleaned).replaceAll("$1[REDACTED]");

        StringBuilder safe = new StringBuilder(Math.min(cleaned.length(), MAX_LINE_LENGTH));
        for (int i = 0; i < cleaned.length() && safe.length() < MAX_LINE_LENGTH; i++) {
            char character = cleaned.charAt(i);
            if (character == '\t' || character >= 0x20 && character != 0x7f) {
                safe.append(character);
            }
        }
        if (cleaned.length() > MAX_LINE_LENGTH) safe.append(" [line truncated]");
        return safe.toString();
    }
}
