package ca.dnamobile.droidbridgelauncher;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import ca.dnamobile.droidbridgelauncher.feature.log.Logging;

public final class GameFileImportBridge {
    private static final String TAG = "GameFileImport";
    private static final int REQUEST_CODE = 0x4749;
    private static final int MAX_ARCHIVE_ENTRIES = 100_000;
    private static final long MAX_ARCHIVE_BYTES = 2L * 1024 * 1024 * 1024;
    private static final long MAX_ARCHIVE_ENTRY_BYTES = 512L * 1024 * 1024;
    private static final AtomicReference<GameFileImportBridge> ACTIVE_BRIDGE = new AtomicReference<>();
    private static final AtomicReference<FolderRequest> PENDING_FOLDER_REQUEST = new AtomicReference<>();

    @NonNull private final GameActivity activity;
    @NonNull private final File gameDirectory;

    @Nullable private File pendingDestination;
    @Nullable private Kind pendingKind;
    @Nullable private OnFolderRequestListener folderRequestListener;
    private boolean running;

    public GameFileImportBridge(@NonNull GameActivity activity, @NonNull File gameDirectory) {
        this.activity = activity;
        this.gameDirectory = gameDirectory;
    }

    public void start() {
        running = true;
        ACTIVE_BRIDGE.set(this);
        FolderRequest pending = PENDING_FOLDER_REQUEST.getAndSet(null);
        if (pending != null) dispatchFolderRequest(pending);
    }

    public void stop() {
        running = false;
        if (ACTIVE_BRIDGE.compareAndSet(this, null)) {
            PENDING_FOLDER_REQUEST.set(null);
        }
        pendingDestination = null;
        pendingKind = null;
        folderRequestListener = null;
    }

    public void setFolderRequestListener(@Nullable OnFolderRequestListener listener) {
        folderRequestListener = listener;
        FolderRequest pending = PENDING_FOLDER_REQUEST.getAndSet(null);
        if (pending != null) dispatchFolderRequest(pending);
    }

    public static boolean offerFolderImport(@NonNull File folder, @NonNull Runnable browse) {
        GameFileImportBridge bridge = ACTIVE_BRIDGE.get();
        if (bridge == null || !bridge.running) {
            return false;
        }
        FolderRequest request = new FolderRequest(folder, browse);
        if (bridge.folderRequestListener != null) {
            bridge.dispatchFolderRequest(request);
        } else {
            PENDING_FOLDER_REQUEST.set(request);
        }
        return true;
    }

    @NonNull
    public File getGameDirectory() {
        return gameDirectory;
    }

    @NonNull
    public Kind kindForFolder(@NonNull File folder) {
        String path = canonicalPath(folder).toLowerCase(Locale.ROOT).replace('\\', '/');
        if (path.endsWith("/datapacks")) return Kind.DATA_PACKS;
        if (path.endsWith("/schematics") || path.endsWith("/worldedit/schematics")) {
            return Kind.SCHEMATICS;
        }
        if (path.endsWith("/resourcepacks")) return Kind.RESOURCE_PACKS;
        if (path.endsWith("/shaderpacks")) return Kind.SHADER_PACKS;
        if (path.endsWith("/mods")) return Kind.MODS;
        if (path.endsWith("/saves")) return Kind.WORLDS;
        return Kind.FILES;
    }

    @NonNull
    public String describeFolder(@NonNull File folder) {
        String name = folder.getName();
        if (name.isEmpty()) return "Game folder";
        switch (kindForFolder(folder)) {
            case DATA_PACKS:
                return "World data packs";
            case SCHEMATICS:
                return "Litematica schematics";
            case RESOURCE_PACKS:
                return "Resource packs";
            case SHADER_PACKS:
                return "Shader packs";
            case MODS:
                return "Mods";
            case WORLDS:
                return "World saves";
            default:
                return name;
        }
    }

    public void startImport(@NonNull Kind kind, @Nullable File worldDirectory) {
        File destination = gameDirectory;
        if (kind == Kind.DATA_PACKS) {
            if (worldDirectory == null) {
                showMessage("Choose a world before importing data packs.");
                return;
            }
            destination = new File(worldDirectory, "datapacks");
        } else if (kind.folder != null && !kind.folder.isEmpty()) {
            destination = new File(gameDirectory, kind.folder);
        }
        startPicker(kind, destination);
    }

    public void startImportInto(@NonNull File destination) {
        startPicker(kindForFolder(destination), destination);
    }

    @NonNull
    public List<File> listWorlds() {
        File saves = new File(gameDirectory, "saves");
        File[] entries = saves.listFiles(File::isDirectory);
        if (entries == null || entries.length == 0) return Collections.emptyList();
        ArrayList<File> worlds = new ArrayList<>(entries.length);
        Collections.addAll(worlds, entries);
        worlds.sort(Comparator.comparingLong(File::lastModified).reversed());
        return worlds;
    }

    public boolean isLitematicaInstalled() {
        File mods = new File(gameDirectory, "mods");
        File[] entries = mods.listFiles();
        if (entries == null) return false;
        for (File entry : entries) {
            if (entry.isFile() && entry.getName().toLowerCase(Locale.ROOT).contains("litematica")
                    && entry.getName().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                return true;
            }
        }
        return false;
    }

    public boolean onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        if (requestCode != REQUEST_CODE) return false;
        File destination = pendingDestination;
        Kind kind = pendingKind;
        pendingDestination = null;
        pendingKind = null;
        if (destination == null || kind == null) {
            Logging.i(TAG, "Ignoring picker result without a pending import");
            return true;
        }
        if (resultCode != Activity.RESULT_OK || data == null) {
            Logging.i(TAG, "File import cancelled");
            return true;
        }

        ArrayList<Uri> uris = new ArrayList<>();
        ClipData clipData = data.getClipData();
        if (clipData != null) {
            for (int i = 0; i < clipData.getItemCount(); i++) {
                Uri uri = clipData.getItemAt(i).getUri();
                if (uri != null) uris.add(uri);
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) {
            showMessage("No files were selected.");
            return true;
        }

        Thread importThread = new Thread(() -> importDocuments(uris, destination, kind),
                "GameFileImport");
        importThread.setDaemon(true);
        importThread.start();
        return true;
    }

    private void startPicker(@NonNull Kind kind, @NonNull File destination) {
        if (!running || activity.isFinishing() || activity.isDestroyed()) return;
        if (!isInsideGameDirectory(destination)) {
            showMessage("Files can only be imported into this game's folders.");
            Logging.e(TAG, "Rejected import destination outside game directory: " + destination);
            return;
        }
        pendingKind = kind;
        pendingDestination = destination;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(kind == Kind.DATA_PACKS || kind == Kind.WORLDS
                ? "application/zip" : "*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            activity.startActivityForResult(intent, REQUEST_CODE);
        } catch (RuntimeException exception) {
            pendingKind = null;
            pendingDestination = null;
            Logging.e(TAG, "Could not open Android file picker", exception);
            showMessage("Android's file picker could not be opened.");
        }
    }

    private void importDocuments(
            @NonNull List<Uri> uris,
            @NonNull File destination,
            @NonNull Kind kind
    ) {
        int imported = 0;
        ArrayList<String> failures = new ArrayList<>();
        for (Uri uri : uris) {
            String displayName = queryDisplayName(uri);
            if (displayName == null || displayName.trim().isEmpty()) displayName = "imported-file";
            displayName = sanitizeFileName(displayName);
            if (displayName.isEmpty()) displayName = "imported-file";
            if (!kind.accepts(displayName)) {
                failures.add(displayName + " (unsupported file type)");
                continue;
            }
            try {
                if (kind == Kind.WORLDS) {
                    importWorldArchive(uri, destination, displayName);
                } else {
                    copyDocument(uri, destination, displayName);
                }
                imported++;
            } catch (IOException exception) {
                failures.add(displayName + " (" + readableMessage(exception) + ")");
                Logging.e(TAG, "Could not import " + displayName, exception);
            }
        }

        final int count = imported;
        final String failureText = failures.isEmpty()
                ? ""
                : "\nCould not import: " + String.join(", ", failures);
        activity.runOnUiThread(() -> showMessage(
                count + (count == 1 ? " file imported." : " files imported.") + failureText
        ));
    }

    private void importWorldArchive(
            @NonNull Uri uri,
            @NonNull File savesDirectory,
            @NonNull String archiveName
    ) throws IOException {
        if (!savesDirectory.exists() && !savesDirectory.mkdirs()
                && !savesDirectory.isDirectory()) {
            throw new IOException("Could not create " + savesDirectory);
        }
        Path temporaryDirectory = Files.createTempDirectory(
                savesDirectory.toPath(), ".world-import-");
        try {
            extractWorldArchive(uri, temporaryDirectory);
            Path worldRoot = findWorldRoot(temporaryDirectory);
            String worldName = archiveName.toLowerCase(Locale.ROOT).endsWith(".zip")
                    ? archiveName.substring(0, archiveName.length() - 4)
                    : archiveName;
            worldName = sanitizeFileName(worldName);
            if (worldName.isEmpty()) worldName = "Imported World";
            File finalDirectory = uniqueDirectory(savesDirectory, worldName);
            Files.move(worldRoot, finalDirectory.toPath());
            if (!worldRoot.equals(temporaryDirectory)) {
                deleteRecursively(temporaryDirectory);
            }
        } catch (IOException | RuntimeException exception) {
            try {
                if (Files.exists(temporaryDirectory, LinkOption.NOFOLLOW_LINKS)) {
                    deleteRecursively(temporaryDirectory);
                }
            } catch (IOException cleanupException) {
                exception.addSuppressed(cleanupException);
            }
            throw exception;
        }
    }

    private void extractWorldArchive(@NonNull Uri uri, @NonNull Path destination)
            throws IOException {
        int entries = 0;
        long totalBytes = 0;
        byte[] buffer = new byte[128 * 1024];
        try (InputStream input = activity.getContentResolver().openInputStream(uri)) {
            if (input == null) throw new IOException("Document provider returned no data");
            try (ZipInputStream zip = new ZipInputStream(input)) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    if (++entries > MAX_ARCHIVE_ENTRIES) {
                        throw new IOException("World archive contains too many entries");
                    }
                    Path output = resolveArchiveEntry(destination, entry.getName());
                    if (entry.isDirectory()) {
                        Files.createDirectories(output);
                    } else {
                        if (entry.getSize() > MAX_ARCHIVE_ENTRY_BYTES) {
                            throw new IOException("World archive contains an oversized file");
                        }
                        Path parent = output.getParent();
                        if (parent != null) Files.createDirectories(parent);
                        try (OutputStream stream = Files.newOutputStream(output,
                                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                            long entryBytes = 0;
                            int count;
                            while ((count = zip.read(buffer)) != -1) {
                                if (count == 0) continue;
                                entryBytes += count;
                                totalBytes += count;
                                if (entryBytes > MAX_ARCHIVE_ENTRY_BYTES
                                        || totalBytes > MAX_ARCHIVE_BYTES) {
                                    throw new IOException("World archive expands beyond the import limit");
                                }
                                stream.write(buffer, 0, count);
                            }
                        }
                    }
                    zip.closeEntry();
                }
            }
        }
    }

    @NonNull
    private static Path resolveArchiveEntry(@NonNull Path root, @NonNull String name)
            throws IOException {
        if (name.isEmpty() || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0) {
            throw new IOException("World archive contains an invalid path");
        }
        Path relative = Paths.get(name);
        if (relative.isAbsolute()) throw new IOException("World archive contains an absolute path");
        for (Path component : relative) {
            if (".".equals(component.toString()) || "..".equals(component.toString())) {
                throw new IOException("World archive contains a traversing path");
            }
        }
        Path output = root.resolve(relative).normalize();
        if (!output.startsWith(root) || output.equals(root)) {
            throw new IOException("World archive contains an invalid path");
        }
        if (Files.exists(output, LinkOption.NOFOLLOW_LINKS)
                && !Files.isDirectory(output, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("World archive contains duplicate paths");
        }
        return output;
    }

    @NonNull
    private static Path findWorldRoot(@NonNull Path temporaryDirectory) throws IOException {
        Path[] worldRoot = new Path[1];
        try (java.util.stream.Stream<Path> paths = Files.walk(temporaryDirectory)) {
            paths.filter(path -> !path.equals(temporaryDirectory))
                    .filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .filter(path -> "level.dat".equals(path.getFileName().toString()))
                    .forEach(path -> {
                        if (worldRoot[0] != null) {
                            throw new IllegalStateException("World archive contains multiple level.dat files");
                        }
                        worldRoot[0] = path.getParent();
                    });
        } catch (IllegalStateException exception) {
            throw new IOException(exception.getMessage(), exception);
        }
        if (worldRoot[0] == null) {
            throw new IOException("World archive does not contain a level.dat file");
        }
        return worldRoot[0];
    }

    private static void deleteRecursively(@NonNull Path root) throws IOException {
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
                    throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException exception)
                    throws IOException {
                if (exception != null) throw exception;
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private void copyDocument(@NonNull Uri uri, @NonNull File destination, @NonNull String displayName)
            throws IOException {
        if (!destination.exists() && !destination.mkdirs() && !destination.isDirectory()) {
            throw new IOException("Could not create " + destination);
        }
        File output = uniqueFile(destination, displayName);
        File temporary = new File(destination, output.getName() + ".part");
        try (InputStream input = activity.getContentResolver().openInputStream(uri);
             OutputStream stream = new FileOutputStream(temporary, false)) {
            if (input == null) throw new IOException("Document provider returned no data");
            byte[] buffer = new byte[128 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (count > 0) stream.write(buffer, 0, count);
            }
            stream.flush();
        } catch (IOException exception) {
            //noinspection ResultOfMethodCallIgnored
            temporary.delete();
            throw exception;
        }
        if (!temporary.renameTo(output)) {
            try (InputStream input = new java.io.FileInputStream(temporary);
                 OutputStream stream = new FileOutputStream(output, false)) {
                byte[] buffer = new byte[128 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) stream.write(buffer, 0, count);
            } finally {
                //noinspection ResultOfMethodCallIgnored
                temporary.delete();
            }
        }
    }

    @Nullable
    private String queryDisplayName(@NonNull Uri uri) {
        try (Cursor cursor = activity.getContentResolver().query(
                uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) return cursor.getString(index);
            }
        } catch (RuntimeException exception) {
            Logging.e(TAG, "Could not read selected file name", exception);
        }
        return uri.getLastPathSegment();
    }

    private void dispatchFolderRequest(@NonNull FolderRequest request) {
        OnFolderRequestListener listener = folderRequestListener;
        if (!running || listener == null) {
            PENDING_FOLDER_REQUEST.set(request);
            return;
        }
        activity.runOnUiThread(() -> {
            if (running) listener.onFolderRequest(request.folder, request.browse);
            else request.browse.run();
        });
    }

    private boolean isInsideGameDirectory(@NonNull File candidate) {
        String root = canonicalPath(gameDirectory);
        String path = canonicalPath(candidate);
        return path.equals(root) || path.startsWith(root + File.separator);
    }

    @NonNull
    private static String canonicalPath(@NonNull File file) {
        try {
            return file.getCanonicalPath();
        } catch (IOException ignored) {
            return file.getAbsolutePath();
        }
    }

    @NonNull
    private static String sanitizeFileName(@NonNull String name) {
        StringBuilder safe = new StringBuilder(Math.min(name.length(), 180));
        for (int i = 0; i < name.length() && safe.length() < 180; i++) {
            char character = name.charAt(i);
            if (character == '/' || character == '\\' || character == ':' || character < 0x20) {
                safe.append('_');
            } else {
                safe.append(character);
            }
        }
        String result = safe.toString().trim();
        while (result.startsWith(".")) result = result.substring(1);
        return result;
    }

    @NonNull
    private static File uniqueFile(@NonNull File directory, @NonNull String name) {
        File candidate = new File(directory, name);
        if (!candidate.exists()) return candidate;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String extension = dot > 0 ? name.substring(dot) : "";
        for (int suffix = 2; suffix < 10_000; suffix++) {
            candidate = new File(directory, base + "-" + suffix + extension);
            if (!candidate.exists()) return candidate;
        }
        return new File(directory, System.currentTimeMillis() + "-" + name);
    }

    @NonNull
    private static File uniqueDirectory(@NonNull File parent, @NonNull String name) {
        File candidate = new File(parent, name);
        if (!candidate.exists()) return candidate;
        for (int suffix = 2; suffix < 10_000; suffix++) {
            candidate = new File(parent, name + "-" + suffix);
            if (!candidate.exists()) return candidate;
        }
        return new File(parent, System.currentTimeMillis() + "-" + name);
    }

    private void showMessage(@NonNull String message) {
        activity.runOnUiThread(() -> Toast.makeText(activity, message, Toast.LENGTH_LONG).show());
    }

    @NonNull
    private static String readableMessage(@NonNull Throwable throwable) {
        String message = throwable.getMessage();
        return message == null || message.trim().isEmpty()
                ? throwable.getClass().getSimpleName()
                : message;
    }

    public enum Kind {
        FILES("Files", "", "", "Any file can be imported here.", new String[0]),
        SCHEMATICS("Schematics", "schematics", "schematics", "Used by Litematica and WorldEdit.",
                new String[]{".litematic", ".schem", ".schematic", ".nbt"}),
        DATA_PACKS("Data packs", "datapacks", "data packs", "Import a ZIP data pack.",
                new String[]{".zip"}),
        RESOURCE_PACKS("Resource packs", "resourcepacks", "resource packs", "Import a ZIP resource pack.",
                new String[]{".zip"}),
        SHADER_PACKS("Shader packs", "shaderpacks", "shader packs", "Import a shader pack archive.",
                new String[]{".zip"}),
        MODS("Mods", "mods", "mods", "Import a mod JAR.",
                new String[]{".jar"}),
        WORLDS("Worlds", "saves", "world saves", "Import a world archive.",
                new String[]{".zip"});

        @NonNull public final String label;
        @NonNull public final String folder;
        @NonNull public final String hint;
        @NonNull private final String extensionLabel;
        @NonNull private final String[] extensions;

        Kind(
                @NonNull String label,
                @NonNull String folder,
                @NonNull String extensionLabel,
                @NonNull String hint,
                @NonNull String[] extensions
        ) {
            this.label = label;
            this.folder = folder;
            this.extensionLabel = extensionLabel;
            this.hint = hint;
            this.extensions = extensions;
        }

        @NonNull
        public String extensionsText() {
            if (extensions.length == 0) return "Any file";
            ArrayList<String> labels = new ArrayList<>(extensions.length);
            for (String extension : extensions) labels.add("*" + extension);
            return String.join(", ", labels);
        }

        private boolean accepts(@NonNull String name) {
            if (extensions.length == 0) return true;
            String lower = name.toLowerCase(Locale.ROOT);
            for (String extension : extensions) if (lower.endsWith(extension)) return true;
            return false;
        }
    }

    public interface OnFolderRequestListener {
        void onFolderRequest(@NonNull File folder, @NonNull Runnable browse);
    }

    private static final class FolderRequest {
        @NonNull final File folder;
        @NonNull final Runnable browse;

        FolderRequest(@NonNull File folder, @NonNull Runnable browse) {
            this.folder = folder;
            this.browse = browse;
        }
    }
}
