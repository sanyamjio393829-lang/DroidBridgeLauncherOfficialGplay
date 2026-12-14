package ca.dnamobile.droidbridgelauncher.logs;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class ForgeNeoForgeModList {
    private static final long MAX_METADATA_BYTES = 1024L * 1024L;
    private static final Pattern TOML_PROPERTY = Pattern.compile(
            "^\\s*(modId|displayName|version)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^#\\s]+))",
            Pattern.CASE_INSENSITIVE
    );

    private ForgeNeoForgeModList() {
    }

    @Nullable
    public static Summary scan(
            @NonNull File gameDirectory,
            @NonNull String launchVersionId,
            @NonNull JSONObject versionJson
    ) {
        Loader loader = detectLoader(launchVersionId, versionJson);
        if (loader == null) return null;

        File modsDirectory = new File(gameDirectory, "mods");
        File[] files = modsDirectory.listFiles(file ->
                file.isFile() && file.getName().toLowerCase(Locale.ROOT).endsWith(".jar"));
        if (files == null) files = new File[0];
        java.util.Arrays.sort(files, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));

        ArrayList<Entry> entries = new ArrayList<>();
        int unreadable = 0;
        for (File jar : files) {
            List<Entry> jarEntries = readModEntries(jar);
            if (jarEntries.isEmpty()) {
                unreadable++;
                String fallback = stripJarExtension(jar.getName());
                entries.add(new Entry(fallback, fallback, "unknown", jar.getName()));
            } else {
                entries.addAll(jarEntries);
            }
        }
        entries.sort(Comparator.comparing((Entry entry) -> entry.modId, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(entry -> entry.fileName, String.CASE_INSENSITIVE_ORDER));
        return new Summary(loader, files.length, unreadable, entries);
    }

    @Nullable
    private static Loader detectLoader(@NonNull String launchVersionId, @NonNull JSONObject versionJson) {
        String identity = (launchVersionId + " " + versionJson.optString("id", "") + " "
                + versionJson.optString("mainClass", "")).toLowerCase(Locale.ROOT);
        JSONArray libraries = versionJson.optJSONArray("libraries");
        if (libraries != null) {
            for (int i = 0; i < libraries.length(); i++) {
                JSONObject library = libraries.optJSONObject(i);
                String name = library == null ? "" : library.optString("name", "").toLowerCase(Locale.ROOT);
                identity += " " + name;
            }
        }
        if (identity.contains("neoforge")) return Loader.NEOFORGE;
        if (identity.contains("net.minecraftforge") || identity.contains("forge")) return Loader.FORGE;
        return null;
    }

    @NonNull
    private static List<Entry> readModEntries(@NonNull File jarFile) {
        try (ZipFile zip = new ZipFile(jarFile)) {
            String toml = readZipText(zip, "META-INF/neoforge.mods.toml");
            if (toml == null) toml = readZipText(zip, "META-INF/mods.toml");
            List<Entry> entries = parseModsToml(toml, jarFile.getName());
            if (!entries.isEmpty()) return entries;

            String legacy = readZipText(zip, "mcmod.info");
            entries = parseLegacyMetadata(legacy, jarFile.getName());
            if (!entries.isEmpty()) return entries;

            Manifest manifest = readManifest(zip);
            if (manifest != null) {
                Attributes attributes = manifest.getMainAttributes();
                String title = firstNonEmpty(
                        attributes.getValue("Implementation-Title"),
                        attributes.getValue("Bundle-Name"),
                        stripJarExtension(jarFile.getName())
                );
                String version = firstNonEmpty(
                        attributes.getValue("Implementation-Version"),
                        attributes.getValue("Bundle-Version"),
                        "unknown"
                );
                return Collections.singletonList(new Entry(title, title, version, jarFile.getName()));
            }
        } catch (IOException ignored) {
            return Collections.emptyList();
        }
        return Collections.emptyList();
    }

    @NonNull
    private static List<Entry> parseModsToml(@Nullable String text, @NonNull String fileName) {
        if (text == null || text.trim().isEmpty()) return Collections.emptyList();
        ArrayList<Entry> entries = new ArrayList<>();
        StringBuilder block = null;
        for (String line : text.split("\\r?\\n")) {
            if (line.trim().equalsIgnoreCase("[[mods]]")) {
                addTomlEntry(entries, block, fileName);
                block = new StringBuilder();
            } else if (block != null) {
                block.append(line).append('\n');
            }
        }
        addTomlEntry(entries, block, fileName);
        return entries;
    }

    private static void addTomlEntry(
            @NonNull List<Entry> output,
            @Nullable StringBuilder block,
            @NonNull String fileName
    ) {
        if (block == null) return;
        String modId = "";
        String displayName = "";
        String version = "";
        for (String line : block.toString().split("\\r?\\n")) {
            Matcher matcher = TOML_PROPERTY.matcher(line);
            if (!matcher.find()) continue;
            String key = matcher.group(1).toLowerCase(Locale.ROOT);
            String value = firstNonEmpty(matcher.group(2), matcher.group(3), matcher.group(4));
            if ("modid".equals(key)) modId = value;
            else if ("displayname".equals(key)) displayName = value;
            else if ("version".equals(key)) version = value;
        }
        if (modId.isEmpty() && displayName.isEmpty()) return;
        if (displayName.isEmpty()) displayName = modId;
        if (version.isEmpty() || version.contains("${")) version = "unknown";
        output.add(new Entry(modId.isEmpty() ? displayName : modId, displayName, version, fileName));
    }

    @NonNull
    private static List<Entry> parseLegacyMetadata(@Nullable String text, @NonNull String fileName) {
        if (text == null || text.trim().isEmpty()) return Collections.emptyList();
        try {
            JSONArray mods;
            String trimmed = text.trim();
            if (trimmed.startsWith("[")) {
                mods = new JSONArray(trimmed);
            } else {
                JSONObject root = new JSONObject(trimmed);
                mods = root.optJSONArray("modList");
            }
            if (mods == null) return Collections.emptyList();
            ArrayList<Entry> result = new ArrayList<>();
            for (int i = 0; i < mods.length(); i++) {
                JSONObject item = mods.optJSONObject(i);
                if (item == null) continue;
                String modId = item.optString("modid", "").trim();
                String name = item.optString("name", modId).trim();
                if (modId.isEmpty() && name.isEmpty()) continue;
                String version = item.optString("version", "unknown").trim();
                if (version.isEmpty() || version.contains("${")) version = "unknown";
                result.add(new Entry(modId.isEmpty() ? name : modId,
                        name.isEmpty() ? modId : name, version, fileName));
            }
            return result;
        } catch (JSONException ignored) {
            return Collections.emptyList();
        }
    }

    @Nullable
    private static Manifest readManifest(@NonNull ZipFile zip) throws IOException {
        ZipEntry entry = zip.getEntry("META-INF/MANIFEST.MF");
        if (entry == null || entry.getSize() > MAX_METADATA_BYTES) return null;
        try (InputStream input = zip.getInputStream(entry)) {
            return new Manifest(input);
        }
    }

    @Nullable
    private static String readZipText(@NonNull ZipFile zip, @NonNull String name) throws IOException {
        ZipEntry entry = zip.getEntry(name);
        if (entry == null || entry.getSize() > MAX_METADATA_BYTES) return null;
        try (InputStream input = zip.getInputStream(entry);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            long total = 0L;
            int count;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > MAX_METADATA_BYTES) return null;
                output.write(buffer, 0, count);
            }
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }

    @NonNull
    private static String firstNonEmpty(@Nullable String... values) {
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) return value.trim();
        }
        return "";
    }

    @NonNull
    private static String stripJarExtension(@NonNull String name) {
        return name.toLowerCase(Locale.ROOT).endsWith(".jar")
                ? name.substring(0, name.length() - 4)
                : name;
    }

    public enum Loader {
        FORGE("Forge"),
        NEOFORGE("NeoForge");

        @NonNull public final String label;

        Loader(@NonNull String label) {
            this.label = label;
        }
    }

    public static final class Summary {
        @NonNull public final Loader loader;
        public final int jarCount;
        public final int jarsWithoutReadableMetadata;
        @NonNull public final List<Entry> entries;

        private Summary(
                @NonNull Loader loader,
                int jarCount,
                int jarsWithoutReadableMetadata,
                @NonNull List<Entry> entries
        ) {
            this.loader = loader;
            this.jarCount = jarCount;
            this.jarsWithoutReadableMetadata = jarsWithoutReadableMetadata;
            this.entries = Collections.unmodifiableList(new ArrayList<>(entries));
        }
    }

    public static final class Entry {
        @NonNull public final String modId;
        @NonNull public final String displayName;
        @NonNull public final String version;
        @NonNull public final String fileName;

        private Entry(
                @NonNull String modId,
                @NonNull String displayName,
                @NonNull String version,
                @NonNull String fileName
        ) {
            this.modId = modId;
            this.displayName = displayName;
            this.version = version;
            this.fileName = fileName;
        }

        @NonNull
        public String toLogLine() {
            return modId + " (" + displayName + ") " + version + " [" + fileName + "]";
        }
    }
}
