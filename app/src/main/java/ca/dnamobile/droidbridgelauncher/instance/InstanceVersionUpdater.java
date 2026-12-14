package ca.dnamobile.droidbridgelauncher.instance;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;

import ca.dnamobile.droidbridgelauncher.data.model.MinecraftVersion;
import ca.dnamobile.droidbridgelauncher.ui.version.FabricInstaller;
import ca.dnamobile.droidbridgelauncher.ui.version.ForgeInstaller;
import ca.dnamobile.droidbridgelauncher.ui.version.MinecraftVersionInstaller;
import ca.dnamobile.droidbridgelauncher.ui.version.NeoForgeInstaller;
import ca.dnamobile.droidbridgelauncher.ui.version.CleanroomInstaller;
import ca.dnamobile.droidbridgelauncher.utils.path.PathManager;

public final class InstanceVersionUpdater {
    private static final String VERSION_MANIFEST =
            "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
    private static final String FABRIC_META = "https://meta.fabricmc.net/v2/versions/loader/";
    private static final String FORGE_METADATA =
            "https://maven.minecraftforge.net/net/minecraftforge/forge/maven-metadata.xml";
    private static final String NEOFORGE_METADATA =
            "https://maven.neoforged.net/releases/net/neoforged/neoforge/maven-metadata.xml";
    private static final Pattern MAVEN_VERSION =
            Pattern.compile("<version>\\s*([^<\\s]+)\\s*</version>");
    private static final int MAX_RESPONSE_BYTES = 8 * 1024 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 30_000;

    private InstanceVersionUpdater() {
    }

    @NonNull
    public static LoaderKind resolveLoaderKind(@Nullable String loader) {
        String normalized = loader == null ? "" : loader.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty() || normalized.equals("vanilla")) return LoaderKind.VANILLA;
        if (normalized.contains("fabric")) return LoaderKind.FABRIC;
        if (normalized.contains("neoforge")) return LoaderKind.NEOFORGE;
        if (normalized.contains("cleanroom")) return LoaderKind.CLEANROOM;
        if (normalized.contains("forge")) return LoaderKind.FORGE;
        return LoaderKind.UNKNOWN;
    }

    @NonNull
    public static String resolveCurrentLoaderVersion(
            @NonNull LoaderKind kind,
            @Nullable String baseVersionId,
            @Nullable String minecraftVersionId
    ) {
        String value = baseVersionId == null ? "" : baseVersionId.trim();
        if (value.isEmpty() || kind == LoaderKind.VANILLA || kind == LoaderKind.UNKNOWN) return "";
        String lower = value.toLowerCase(Locale.ROOT);
        switch (kind) {
            case FABRIC: {
                Matcher matcher = Pattern.compile("fabric-loader-([^-]+)-").matcher(lower);
                return matcher.find() ? value.substring(matcher.start(1), matcher.end(1)) : "";
            }
            case FORGE: {
                String prefix = minecraftVersionId == null ? "" : minecraftVersionId.trim() + "-forge-";
                if (!prefix.equals("-forge-") && lower.startsWith(prefix.toLowerCase(Locale.ROOT))) {
                    return value.substring(prefix.length());
                }
                Matcher matcher = Pattern.compile("(?:^|-)forge-([0-9][0-9a-z.-]*)").matcher(lower);
                if (!matcher.find()) return "";
                String found = value.substring(matcher.start(1), matcher.end(1));
                String suffix = forgeVersionAfterMinecraft(found, minecraftVersionId);
                return suffix.isEmpty() ? found : suffix;
            }
            case NEOFORGE: {
                Matcher matcher = Pattern.compile("(?:^|-)neoforge-([0-9][0-9a-z.-]*)").matcher(lower);
                return matcher.find() ? value.substring(matcher.start(1), matcher.end(1)) : "";
            }
            case CLEANROOM: {
                Matcher matcher = Pattern.compile("(?:^|-)cleanroom-([0-9][0-9a-z.-]*)").matcher(lower);
                return matcher.find() ? value.substring(matcher.start(1), matcher.end(1)) : "";
            }
            default:
                return "";
        }
    }

    @NonNull
    public static ArrayList<MinecraftRelease> fetchMinecraftReleases() throws IOException {
        JSONObject manifest = parseObject(readHttps(VERSION_MANIFEST), "Minecraft version manifest");
        JSONArray versions = manifest.optJSONArray("versions");
        if (versions == null) throw new IOException("Minecraft version manifest has no versions list.");
        ArrayList<MinecraftRelease> releases = new ArrayList<>();
        for (int i = 0; i < versions.length(); i++) {
            JSONObject item = versions.optJSONObject(i);
            if (item == null || !"release".equalsIgnoreCase(item.optString("type", ""))) continue;
            String id = item.optString("id", "").trim();
            String url = item.optString("url", "").trim();
            if (!id.isEmpty() && isHttpsUrl(url)) {
                releases.add(new MinecraftRelease(
                        id,
                        item.optString("type", "release"),
                        item.optString("releaseTime", ""),
                        url
                ));
            }
        }
        return releases;
    }

    @NonNull
    public static ArrayList<LoaderVersion> fetchLoaderVersions(
            @NonNull LoaderKind kind,
            @NonNull String minecraftVersion
    ) throws IOException {
        String mc = validateVersionId(minecraftVersion);
        ArrayList<LoaderVersion> versions = new ArrayList<>();
        switch (kind) {
            case FABRIC:
                fetchFabricVersions(mc, versions);
                break;
            case FORGE:
                fetchMavenVersions(FORGE_METADATA, mc + "-", mc + "-", kind, versions);
                break;
            case NEOFORGE:
                String prefix = neoForgeVersionPrefix(mc);
                if (prefix.isEmpty()) return versions;
                fetchMavenVersions(NEOFORGE_METADATA, prefix, "", kind, versions);
                break;
            default:
                throw new IOException(kind.displayName + " loader version lookup is not supported.");
        }
        versions.sort((left, right) -> compareVersions(right.displayVersion, left.displayVersion));
        return versions;
    }

    public static boolean isSameLoaderVersion(
            @Nullable String first,
            @Nullable String second
    ) {
        String left = normalizedLoaderVersion(first);
        String right = normalizedLoaderVersion(second);
        return !left.isEmpty() && left.equalsIgnoreCase(right);
    }

    @NonNull
    public static UpdateResult updateInstanceVersion(
            @NonNull Context context,
            @NonNull java.io.File rootDirectory,
            @NonNull java.io.File gameDirectory,
            @NonNull String instanceName,
            @NonNull String loader,
            @NonNull String targetMinecraftVersion,
            @NonNull Listener listener
    ) throws Exception {
        String target = validateVersionId(targetMinecraftVersion);
        LoaderKind kind = resolveLoaderKind(loader);
        if (kind == LoaderKind.UNKNOWN) {
            throw new IOException("Unsupported loader: " + loader);
        }
        MinecraftVersion version = fetchMinecraftVersion(target);
        MinecraftVersionInstaller.InstallProgressListener progress = progressAdapter(listener);
        listener.onStatus("Installing Minecraft " + target + "...");
        MinecraftVersionInstaller.installVanillaVersion(context, version, progress);

        String cleanLoader = kind == LoaderKind.VANILLA ? "Vanilla" : kind.displayName;
        String baseVersionId = target;
        String loaderVersion = null;
        if (kind != LoaderKind.VANILLA) {
            ArrayList<LoaderVersion> available = fetchLoaderVersions(kind, target);
            if (available.isEmpty()) {
                throw new IOException("No " + kind.displayName + " versions are available for Minecraft " + target + ".");
            }
            LoaderVersion selected = available.get(0);
            listener.onStatus("Installing " + kind.displayName + " " + selected.displayVersion + "...");
            baseVersionId = installLoader(context, version, instanceName, selected, progress);
            loaderVersion = selected.displayVersion;
        }

        PathManager.initContextConstants(context);
        LauncherInstanceManager.updateInstanceLoaderProfile(
                context, rootDirectory, cleanLoader, baseVersionId, target
        );
        return new UpdateResult(cleanLoader, baseVersionId, target, version.getType(), loaderVersion);
    }

    @NonNull
    public static UpdateResult updateInstanceLoader(
            @NonNull Context context,
            @NonNull java.io.File rootDirectory,
            @NonNull java.io.File gameDirectory,
            @NonNull String instanceName,
            @NonNull LoaderVersion selectedLoader,
            @NonNull Listener listener
    ) throws Exception {
        LoaderKind kind = selectedLoader.kind;
        if (kind == LoaderKind.VANILLA || kind == LoaderKind.UNKNOWN) {
            throw new IOException("A supported mod loader must be selected.");
        }
        String mc = validateVersionId(selectedLoader.minecraftVersionId);
        MinecraftVersion version = fetchMinecraftVersion(mc);
        MinecraftVersionInstaller.InstallProgressListener progress = progressAdapter(listener);
        MinecraftVersionInstaller.installVanillaVersion(context, version, progress);
        listener.onStatus("Installing " + kind.displayName + " " + selectedLoader.displayVersion + "...");
        String baseVersionId = installLoader(context, version, instanceName, selectedLoader, progress);

        String cleanLoader = kind.displayName;
        PathManager.initContextConstants(context);
        LauncherInstanceManager.updateInstanceLoaderProfile(
                context, rootDirectory, cleanLoader, baseVersionId, mc
        );
        return new UpdateResult(cleanLoader, baseVersionId, mc, version.getType(), selectedLoader.displayVersion);
    }

    private static void fetchFabricVersions(@NonNull String minecraftVersion, @NonNull ArrayList<LoaderVersion> output)
            throws IOException {
        JSONArray versions = parseArray(readHttps(FABRIC_META + minecraftVersion), "Fabric version metadata");
        for (int i = 0; i < versions.length(); i++) {
            JSONObject item = versions.optJSONObject(i);
            JSONObject loader = item == null ? null : item.optJSONObject("loader");
            String version = loader == null ? "" : loader.optString("version", "").trim();
            if (version.isEmpty()) continue;
            output.add(new LoaderVersion(LoaderKind.FABRIC, minecraftVersion, version, version));
        }
    }

    private static void fetchMavenVersions(
            @NonNull String metadataUrl,
            @NonNull String filterPrefix,
            @NonNull String displayPrefix,
            @NonNull LoaderKind kind,
            @NonNull ArrayList<LoaderVersion> output
    ) throws IOException {
        String xml = readHttps(metadataUrl);
        Matcher matcher = MAVEN_VERSION.matcher(xml);
        while (matcher.find()) {
            String version = matcher.group(1).trim();
            if (!version.startsWith(filterPrefix)) continue;
            String display = displayPrefix.isEmpty() ? version : version.substring(displayPrefix.length());
            if (display.isEmpty()) continue;
            String minecraftVersion = kind == LoaderKind.FORGE
                    ? filterPrefix.substring(0, filterPrefix.length() - 1)
                    : minecraftVersionFromNeoForge(display);
            if (!minecraftVersion.isEmpty()) {
                output.add(new LoaderVersion(kind, minecraftVersion, display, version));
            }
        }
    }

    @NonNull
    private static MinecraftVersion fetchMinecraftVersion(@NonNull String versionId) throws IOException {
        for (MinecraftRelease release : fetchMinecraftReleases()) {
            if (release.id.equals(versionId)) {
                return new MinecraftVersion(release.id, release.type, release.releaseTime, release.metadataUrl);
            }
        }
        throw new IOException("Minecraft release " + versionId + " was not found in the official manifest.");
    }

    @NonNull
    private static String installLoader(
            @NonNull Context context,
            @NonNull MinecraftVersion minecraftVersion,
            @NonNull String instanceName,
            @NonNull LoaderVersion loader,
            @NonNull MinecraftVersionInstaller.InstallProgressListener progress
    ) throws Exception {
        switch (loader.kind) {
            case FABRIC:
                return FabricInstaller.installFabricVersion(
                        context, minecraftVersion, loader.installVersion, progress
                ).getFabricVersionId();
            case FORGE:
                return ForgeInstaller.installForgeVersion(
                        context, minecraftVersion, instanceName, loader.installVersion, progress
                ).getForgeVersionId();
            case NEOFORGE:
                return NeoForgeInstaller.installNeoForgeVersion(
                        context, minecraftVersion, instanceName, loader.installVersion, progress
                ).getNeoForgeVersionId();
            case CLEANROOM:
                return CleanroomInstaller.installCleanroomVersion(
                        context, minecraftVersion, loader.installVersion, progress
                ).getCleanroomVersionId();
            default:
                throw new IOException("Unsupported loader: " + loader.kind.displayName);
        }
    }

    @NonNull
    private static MinecraftVersionInstaller.InstallProgressListener progressAdapter(
            @NonNull Listener listener
    ) {
        return (current, status) -> {
            listener.onStatus(status);
            listener.onProgress(current, 100);
        };
    }

    @NonNull
    private static String readHttps(@NonNull String address) throws IOException {
        URL url = new URL(address);
        URLConnection raw = url.openConnection();
        if (!(raw instanceof HttpsURLConnection)) {
            throw new IOException("Refusing non-HTTPS version metadata URL.");
        }
        HttpsURLConnection connection = (HttpsURLConnection) raw;
        connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
        connection.setReadTimeout(READ_TIMEOUT_MS);
        connection.setRequestProperty("Accept", "application/json, application/xml, text/xml");
        connection.setRequestProperty("User-Agent", "DroidBridgeLauncher/1.0");
        connection.setInstanceFollowRedirects(false);
        try {
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                throw new IOException("Metadata request failed with HTTP " + status + ".");
            }
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[16 * 1024];
                int count;
                int total = 0;
                while ((count = input.read(buffer)) != -1) {
                    total += count;
                    if (total > MAX_RESPONSE_BYTES) throw new IOException("Metadata response is too large.");
                    output.write(buffer, 0, count);
                }
                return output.toString(StandardCharsets.UTF_8.name());
            }
        } finally {
            connection.disconnect();
        }
    }

    @NonNull
    private static String validateVersionId(@NonNull String value) throws IOException {
        String version = value.trim();
        if (version.isEmpty() || !version.matches("[A-Za-z0-9._+-]{1,80}")) {
            throw new IOException("Invalid Minecraft version identifier.");
        }
        return version;
    }

    private static boolean isHttpsUrl(@NonNull String value) {
        return value.startsWith("https://");
    }

    @NonNull
    private static String forgeVersionAfterMinecraft(
            @NonNull String versionId,
            @Nullable String minecraftVersionId
    ) {
        String prefix = minecraftVersionId == null ? "" : minecraftVersionId + "-";
        if (!prefix.isEmpty() && versionId.startsWith(prefix)) return versionId.substring(prefix.length());
        return "";
    }

    @NonNull
    private static String neoForgeVersionPrefix(@NonNull String minecraftVersion) {
        Matcher matcher = Pattern.compile("^1\\.(\\d+)\\.(\\d+)$").matcher(minecraftVersion);
        if (!matcher.matches()) return "";
        int minor = Integer.parseInt(matcher.group(1));
        int patch = Integer.parseInt(matcher.group(2));
        if (minor == 20 && patch >= 2) return "20." + patch + ".";
        if (minor == 21) return "21." + patch + ".";
        if (minor > 21) return minor + "." + patch + ".";
        return "";
    }

    @NonNull
    private static String minecraftVersionFromNeoForge(@NonNull String version) {
        Matcher matcher = Pattern.compile("^(\\d+)\\.(\\d+)\\..*$").matcher(version);
        if (!matcher.matches()) return "";
        int minor = Integer.parseInt(matcher.group(1));
        int patch = Integer.parseInt(matcher.group(2));
        return minor >= 21 ? "1." + minor + "." + patch : "1.20." + patch;
    }

    @NonNull
    private static String normalizedLoaderVersion(@Nullable String value) {
        if (value == null) return "";
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        normalized = normalized.replaceFirst("^fabric-loader-", "");
        normalized = normalized.replaceFirst("^1\\.\\d+\\.\\d+-", "");
        normalized = normalized.replaceFirst("^(?:forge-|neoforge-|cleanroom-)", "");
        normalized = normalized.replaceFirst("-1\\.\\d+\\.\\d+$", "");
        return normalized;
    }

    @NonNull
    private static JSONObject parseObject(@NonNull String text, @NonNull String description)
            throws IOException {
        try {
            return new JSONObject(text);
        } catch (JSONException exception) {
            throw new IOException("Unable to parse " + description + ".", exception);
        }
    }

    @NonNull
    private static JSONArray parseArray(@NonNull String text, @NonNull String description)
            throws IOException {
        try {
            return new JSONArray(text);
        } catch (JSONException exception) {
            throw new IOException("Unable to parse " + description + ".", exception);
        }
    }

    private static int compareVersions(@NonNull String first, @NonNull String second) {
        String[] left = first.split("[.-]");
        String[] right = second.split("[.-]");
        int length = Math.max(left.length, right.length);
        for (int i = 0; i < length; i++) {
            String a = i < left.length ? left[i] : "0";
            String b = i < right.length ? right[i] : "0";
            boolean numericA = a.matches("\\d+");
            boolean numericB = b.matches("\\d+");
            int comparison;
            if (numericA && numericB) {
                comparison = compareNumeric(a, b);
            } else {
                comparison = a.compareToIgnoreCase(b);
            }
            if (comparison != 0) return comparison;
        }
        return 0;
    }

    private static int compareNumeric(@NonNull String first, @NonNull String second) {
        String left = first.replaceFirst("^0+(?!$)", "");
        String right = second.replaceFirst("^0+(?!$)", "");
        if (left.length() != right.length()) return Integer.compare(left.length(), right.length());
        return left.compareTo(right);
    }

    public enum LoaderKind {
        VANILLA("Vanilla"),
        FABRIC("Fabric"),
        FORGE("Forge"),
        NEOFORGE("NeoForge"),
        CLEANROOM("Cleanroom"),
        UNKNOWN("Unknown");

        @NonNull public final String displayName;

        LoaderKind(@NonNull String displayName) {
            this.displayName = displayName;
        }
    }

    public static final class MinecraftRelease {
        @NonNull public final String id;
        @NonNull public final String type;
        @NonNull public final String releaseTime;
        @NonNull public final String metadataUrl;

        private MinecraftRelease(
                @NonNull String id,
                @NonNull String type,
                @NonNull String releaseTime,
                @NonNull String metadataUrl
        ) {
            this.id = id;
            this.type = type;
            this.releaseTime = releaseTime;
            this.metadataUrl = metadataUrl;
        }
    }

    public static final class LoaderVersion {
        @NonNull public final LoaderKind kind;
        @NonNull public final String minecraftVersionId;
        @NonNull public final String displayVersion;
        @NonNull public final String installVersion;

        private LoaderVersion(
                @NonNull LoaderKind kind,
                @NonNull String minecraftVersionId,
                @NonNull String displayVersion,
                @NonNull String installVersion
        ) {
            this.kind = kind;
            this.minecraftVersionId = minecraftVersionId;
            this.displayVersion = displayVersion;
            this.installVersion = installVersion;
        }

        @NonNull
        public String getDisplayLabel(@Nullable String currentVersion) {
            return displayVersion + (isSameLoaderVersion(displayVersion, currentVersion) ? " (current)" : "");
        }
    }

    public static final class UpdateResult {
        @NonNull public final String loader;
        @NonNull public final String baseVersionId;
        @NonNull public final String minecraftVersionId;
        @NonNull public final String versionType;
        @Nullable public final String loaderVersion;

        private UpdateResult(
                @NonNull String loader,
                @NonNull String baseVersionId,
                @NonNull String minecraftVersionId,
                @NonNull String versionType,
                @Nullable String loaderVersion
        ) {
            this.loader = loader;
            this.baseVersionId = baseVersionId;
            this.minecraftVersionId = minecraftVersionId;
            this.versionType = versionType;
            this.loaderVersion = loaderVersion;
        }
    }

    public interface Listener {
        void onStatus(@NonNull String message);

        void onProgress(int current, int total);
    }
}
