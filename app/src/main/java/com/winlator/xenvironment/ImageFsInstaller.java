package com.winlator.xenvironment;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import app.gamenative.BuildConfig;
import app.gamenative.R;
import app.gamenative.enums.Marker;
import app.gamenative.service.SteamService;
import app.gamenative.utils.ContainerUtils;
import app.gamenative.utils.MarkerUtils;
import app.gamenative.utils.downloader.ContainerFilesDownloaderKt;
import app.gamenative.utils.downloader.ProgressCallback;

// import com.winlator.MainActivity;
// import com.winlator.R;
// import com.winlator.SettingsFragment;
import com.winlator.PrefManager;
import com.winlator.container.Container;
import com.winlator.container.ContainerManager;
// import com.winlator.core.DownloadProgressDialog;
import com.winlator.contents.ContentProfile;
import com.winlator.contents.ContentsManager;
import com.winlator.core.Callback;
import com.winlator.core.FileUtils;
// import com.winlator.core.PreloaderDialog;
import com.winlator.core.TarCompressorUtils;
import com.winlator.core.WineInfo;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

public abstract class ImageFsInstaller {
    public static final byte LATEST_VERSION = 31;

    private static void resetContainerImgVersions(Context context) {
        ContainerManager manager = new ContainerManager(context);
        for (Container container : manager.getContainers()) {
            String imgVersion = container.getExtra("imgVersion");
            String wineVersion = container.getWineVersion();
            if (!imgVersion.isEmpty() && WineInfo.isMainWineVersion(wineVersion) && Short.parseShort(imgVersion) <= 5) {
                container.putExtra("wineprefixNeedsUpdate", "t");
            }

            container.putExtra("imgVersion", null);
            container.putExtra("dxwrapper", null);
            container.putExtra("appVersion", null);
            container.saveData();
        }
    }

    public static void installWineFromAssets(final Context context, AssetManager assetManager) {
        String[] versions = context.getResources().getStringArray(R.array.bionic_wine_entries);
        File rootDir = ImageFs.find(context).getRootDir();
        for (String version : versions) {
            File outFile = new File(rootDir, "/opt/" + version);
            outFile.mkdirs();
            TarCompressorUtils.extract(TarCompressorUtils.Type.XZ, assetManager, version + ".txz", outFile);
        }
    }

    public static void installWineFromDownloads(final Context context) {
        String[] versions = context.getResources().getStringArray(R.array.bionic_wine_entries);
        File rootDir = ImageFs.find(context).getRootDir();
        ImageFs imageFs = ImageFs.find(context);
        for (String version : versions) {
            File downloaded = new File(imageFs.getFilesDir(), version + ".txz");
            File outFile = new File(rootDir, "/opt/" + version);
            outFile.mkdirs();
            TarCompressorUtils.extract(
                TarCompressorUtils.Type.XZ,
                downloaded,
                outFile
            );
        }
    }

    private static final String LOOKUP_SHIM_VERSION = "1";

    // Modern flavor ships an additional bionic preload shipped as a flat asset
    // (src/modern/assets/) until it's folded into redirect.tzst. Copy it next to
    // the tarball-extracted variant so BionicProgramLauncherComponent can find it.
    // The stamp replaces an existing wx shim once: #2289's deadlocks on jemalloc libcs,
    // and the exists check alone would keep it on installed images.
    private static void ensureBionicLib(Context context, File imagefs) {
        String lookupName = BuildConfig.MODERN_ANDROID ? "libredirect-bionic-wx-lookup.so" : "libredirect-bionic-lookup.so";
        File lookupDest = new File(imagefs, "usr/lib/" + lookupName);
        File lookupStamp = new File(imagefs, ".lookup_shim_version");
        String lookupStamped = lookupStamp.isFile() ? FileUtils.readFirstLine(lookupStamp) : null;
        if (!lookupDest.exists() || lookupStamped == null || !LOOKUP_SHIM_VERSION.equals(lookupStamped.trim())) {
            FileUtils.copy(context, lookupName, lookupDest);
            chmod(lookupDest);
            FileUtils.writeString(lookupStamp, LOOKUP_SHIM_VERSION);
        }
        if (BuildConfig.MODERN_ANDROID) {
            File wxDest = new File(imagefs, "usr/lib/libredirect-bionic-wx.so");
            File wxStamp = new File(imagefs, ".wx_shim_restored");
            if (!wxDest.exists() || !wxStamp.exists()) {
                FileUtils.copy(context, "libredirect-bionic-wx.so", wxDest);
                chmod(wxDest);
                FileUtils.writeString(wxStamp, "1");
            }
            File wxMinimalDest = new File(imagefs, "usr/lib/libredirect-bionic-wx-minimal.so");
            if (!wxMinimalDest.exists()) {
                FileUtils.copy(context, "libredirect-bionic-wx-minimal.so", wxMinimalDest);
                chmod(wxMinimalDest);
            }
        }
    }

    private static Future<Boolean> installFromAssetsFuture(
            final Context context,
            AssetManager assetManager,
            String containerVariant,
            String wineVersion,
            Callback<Integer> onProgress
    ) {
        // AppUtils.keepScreenOn(context);
        ImageFs imageFs = ImageFs.find(context);
        final File rootDir = imageFs.getRootDir();

        PrefManager.init(context);
        PrefManager.putString("current_box64_version", "");

        // final DownloadProgressDialog dialog = new DownloadProgressDialog(context);
        // dialog.show(R.string.installing_system_files);
        return Executors.newSingleThreadExecutor().submit(() -> {
            clearRootDir(context, rootDir);
            ensureSharedHomeRoot(context, rootDir);
            ensureProtonVersionSymlink(context, rootDir, wineVersion);
            ensureBionicLib(context, rootDir);

            final byte compressionRatio = 22;
            String imagefsFile = containerVariant.equals(Container.GLIBC) ? "imagefs_gamenative.txz" : "imagefs_bionic.txz";
            File downloaded = new File(imageFs.getFilesDir(), imagefsFile);


            boolean success = false;

            if (Arrays.asList(context.getAssets().list("")).contains(imagefsFile) == true){
                final long contentLength = (long) (FileUtils.getSize(assetManager, imagefsFile) * (100.0f / compressionRatio));
                AtomicLong totalSizeRef = new AtomicLong();
                Log.d("Extraction", "extracting " + imagefsFile);

                success = TarCompressorUtils.extract(TarCompressorUtils.Type.XZ, assetManager, imagefsFile, rootDir, (file, size) -> {
                    if (size > 0) {
                        long totalSize = totalSizeRef.addAndGet(size);
                        if (onProgress != null) {
                            final int progress = (int) (((float) totalSize / contentLength) * 100);
                            onProgress.call(progress);
                        }
                    }
                    return file;
                });
            }

            else if (downloaded.exists()){
                final long contentLength = (long) (FileUtils.getSize(downloaded) * (100.0f / compressionRatio));
                AtomicLong totalSizeRef = new AtomicLong();
                Log.d("Extraction", "extracting " + imagefsFile);
                success = TarCompressorUtils.extract(TarCompressorUtils.Type.XZ, downloaded, rootDir, (file, size) -> {
                    if (size > 0) {
                        long totalSize = totalSizeRef.addAndGet(size);
                        if (onProgress != null) {
                            final int progress = (int) (((float) totalSize / contentLength) * 100);
                            onProgress.call(progress);
                        }
                    }
                    return file;
                });
            }

            if (success) {
                Log.d("ImageFsInstaller", "Successfully installed system files");
                ContainerManager containerManager = new ContainerManager(context);

                installWineFromDownloads(context);
                installGuestLibs(context);
                imageFs.createImgVersionFile(LATEST_VERSION);
                resetContainerImgVersions(context);

                // Clear Steam DLL markers for all games
                clearSteamDllMarkers(context, containerManager);
            }
            else {
                Log.e("ImageFsInstaller", "Failed to install system files");
                if (downloaded.exists()) {
                    Log.w("ImageFsInstaller", "Deleting corrupt archive so next attempt re-downloads: " + downloaded.getPath());
                    downloaded.delete();
                }
            }
            return success;
            // dialog.closeOnUiThread();
        });
    }

    // Called at every launch by XServerScreen.refreshComponentsFiles (#2322).
    public static boolean installRedirectLibs(Context ctx, File imagefs) {
        final String ASSET_TAR = "redirect.tzst";          // ➊  add this to assets/
        // ➋  Unpack straight into imagefs, preserving relative paths.
        try (InputStream in  = ctx.getAssets().open(ASSET_TAR)) {
            TarCompressorUtils.extract(
                    TarCompressorUtils.Type.ZSTD,      // you said .tzst
                    in, imagefs);                      // helper already exists in the project
        } catch (IOException e) {
            Log.e("ImageFsInstaller", "redirect deploy failed", e);
            return false;
        }

        // ➌  Make sure the new libs are world-readable / executable
        chmod(new File(imagefs, "usr/lib/libredirect.so"));
        chmod(new File(imagefs, "usr/lib/libredirect-bionic.so"));

        ensureBionicLib(ctx, imagefs);
        return true;
    }

    private static void installGuestLibs(Context ctx) {
        File imagefs = new File(ctx.getFilesDir(), "imagefs");
        if (!installRedirectLibs(ctx, imagefs)) return;

        // Extract extras.tzst - download from server for modern variant, use bundled assets for legacy
        if (app.gamenative.BuildConfig.MODERN_ANDROID) {
            try {
                // Modern variant: download and extract
                java.io.File extrasFile = ContainerFilesDownloaderKt.ensureContainerFileAvailableBlocking(
                    ctx,
                    "extras",
                    new ProgressCallback() {
                        @Override
                        public void onProgress(float progress) {
                            Log.d("ImageFsInstaller", "Downloading extras.tzst: " + (int)(progress * 100) + "%");
                        }
                    }
                );

                if (extrasFile != null && extrasFile.exists()) {
                    TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, extrasFile, imagefs);
                } else {
                    Log.e("ImageFsInstaller", "Failed to download extras.tzst");
                    return;
                }
            } catch (Exception e) {
                Log.e("ImageFsInstaller", "extras download/extract failed", e);
                return;
            }
        } else {
            // Legacy variant: use bundled assets
            final String EXTRAS_TAR = "extras.tzst";
            try (InputStream in = ctx.getAssets().open(EXTRAS_TAR)) {
                TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, in, imagefs);
            } catch (IOException e) {
                Log.e("ImageFsInstaller", "extras deploy failed", e);
                return;
            }
        }

        // ➌  Make sure the new libs are world-readable / executable
        chmod(new File(imagefs, "generate_interfaces_file.exe"));
        chmod(new File(imagefs, "Steamless/Steamless.CLI.exe"));
        chmod(new File(imagefs, "opt/mono-gecko-offline/wine-mono-11.0.0-x86.msi"));
    }

    private static void chmod(File f) { if (f.exists()) FileUtils.chmod(f, 0755);}

    public static Future<Boolean> installIfNeededFuture(final Context context, AssetManager assetManager, Container container, Callback<Integer> onProgress) {
        ImageFs imageFs = ImageFs.find(context);
        String wineVersion = container.getWineVersion();
        if (!ImageFSLegacyMigrator.migrateLegacyDirsIfNeeded(context, imageFs.getRootDir(), wineVersion)) {
            Log.w("ImageFsInstaller", "Failed to migrate legacy directories before installation.");
            return Executors.newSingleThreadExecutor().submit(() -> false);
        }
        if (!imageFs.isValid() || imageFs.getVersion() < LATEST_VERSION || !imageFs.getVariant().equals(container.getContainerVariant())) {
            Log.d("ImageFsInstaller", "Installing image from assets");
            return installFromAssetsFuture(
                    context,
                    assetManager,
                    container.getContainerVariant(),
                    wineVersion,
                    onProgress
            );
        } else {
            Log.d("ImageFsInstaller", "Image FS already valid and at latest version");
            return Executors.newSingleThreadExecutor().submit(() -> {
                ensureBionicLib(context, imageFs.getRootDir());
                return true;
            });
        }
    }

    private static boolean isImportedWineProton(Context context, String fileName) {
        String lowerName = fileName.toLowerCase();

        // Not a Wine/Proton directory
        if (!lowerName.startsWith("wine-") && !lowerName.startsWith("proton-")) {
            return false;
        }

        // Get bundled versions from resource arrays
        String[] bionicWineEntries = context.getResources().getStringArray(R.array.bionic_wine_entries);
        String[] glibcWineEntries = context.getResources().getStringArray(R.array.glibc_wine_entries);

        // Check if it's a bundled version
        for (String version : bionicWineEntries) {
            if (lowerName.equals(version.toLowerCase())) return false;
        }
        for (String version : glibcWineEntries) {
            if (lowerName.equals(version.toLowerCase())) return false;
        }

        // It's Wine/Proton but not bundled, so it's imported
        return true;
    }

    private static void clearOptDir(Context context, File optDir) {
        File[] files = optDir.listFiles();
        if (files == null) return;

        for (File file : files) {
            String fileName = file.getName();

            if (fileName.equals("installed-wine")) continue;

            // Keep imported Wine/Proton installations
            if (isImportedWineProton(context, fileName)) {
                Log.d("ImageFsInstaller", "Preserving imported installation: " + fileName);
                continue;
            }

            // Delete everything else
            FileUtils.delete(file);
        }
    }

    private static void clearRootDir(Context context, File rootDir) {
        if (rootDir.isDirectory()) {
            File[] files = rootDir.listFiles();
            if (files != null) {
                for (File file : files) {
                    if (file.isDirectory()) {
                        String name = file.getName();
                        if (name.equals("home")) {
                            continue;
                        }
                        // Preserve imported Wine/Proton installations in opt/
                        if (name.equals("opt")) {
                            Log.d("ImageFsInstaller", "Clearing opt directory while preserving imported Wine/Proton installations");
                            clearOptDir(context, file);
                            continue;
                        }
                    }
                    FileUtils.delete(file);
                }
            }
        }
        else rootDir.mkdirs();
    }

    public static void generateCompactContainerPattern(final Context context, AssetManager assetManager) {
        // AppUtils.keepScreenOn(context);
        // PreloaderDialog preloaderDialog = new PreloaderDialog(context);
        // preloaderDialog.show(R.string.loading);
        Executors.newSingleThreadExecutor().execute(() -> {
            File[] srcFiles, dstFiles;
            File rootDir = ImageFs.find(context).getRootDir();
            File wineSystem32Dir = new File(rootDir, "/opt/wine/lib/wine/x86_64-windows");
            File wineSysWoW64Dir = new File(rootDir, "/opt/wine/lib/wine/i386-windows");

            File containerPatternDir = new File(context.getCacheDir(), "container_pattern_gamenative");
            FileUtils.delete(containerPatternDir);
            TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, assetManager, "container_pattern_gamenative.tzst", containerPatternDir);

            File containerSystem32Dir = new File(containerPatternDir, ".wine/drive_c/windows/system32");
            File containerSysWoW64Dir = new File(containerPatternDir, ".wine/drive_c/windows/syswow64");

            dstFiles = containerSystem32Dir.listFiles();
            srcFiles = wineSystem32Dir.listFiles();

            ArrayList<String> system32Files = new ArrayList<>();
            ArrayList<String> syswow64Files = new ArrayList<>();

            for (File dstFile : dstFiles) {
                for (File srcFile : srcFiles) {
                    if (dstFile.getName().equals(srcFile.getName())) {
                        if (FileUtils.contentEquals(srcFile, dstFile)) system32Files.add(srcFile.getName());
                        break;
                    }
                }
            }

            dstFiles = containerSysWoW64Dir.listFiles();
            srcFiles = wineSysWoW64Dir.listFiles();

            for (File dstFile : dstFiles) {
                for (File srcFile : srcFiles) {
                    if (dstFile.getName().equals(srcFile.getName())) {
                        if (FileUtils.contentEquals(srcFile, dstFile)) syswow64Files.add(srcFile.getName());
                        break;
                    }
                }
            }

            try {
                JSONObject data = new JSONObject();

                JSONArray system32JSONArray = new JSONArray();
                for (String name : system32Files) {
                    FileUtils.delete(new File(containerSystem32Dir, name));
                    system32JSONArray.put(name);
                }
                data.put("system32", system32JSONArray);

                JSONArray syswow64JSONArray = new JSONArray();
                for (String name : syswow64Files) {
                    FileUtils.delete(new File(containerSysWoW64Dir, name));
                    syswow64JSONArray.put(name);
                }
                data.put("syswow64", syswow64JSONArray);

                FileUtils.writeString(new File(context.getCacheDir(), "common_dlls.json"), data.toString());

                File outputFile = new File(context.getCacheDir(), "container_pattern_gamenative.tzst");
                FileUtils.delete(outputFile);
                TarCompressorUtils.compress(TarCompressorUtils.Type.ZSTD, new File(containerPatternDir, ".wine"), outputFile, 22);

                FileUtils.delete(containerPatternDir);
                // preloaderDialog.closeOnUiThread();
            }
            catch (JSONException e) {
                Log.e("ImageFsInstaller", "Failed to read JSON data: " + e);
            }
        });
    }

    /**
     * Clears Steam DLL markers for all containers by scanning each mapped drive path.
     * Relies only on container drive mappings; does not call into SteamService.
     */
    private static void clearSteamDllMarkers(Context context, ContainerManager containerManager) {
        try {
            for (Container container : containerManager.getContainers()) {
                try {
                    int gameId = ContainerUtils.INSTANCE.extractGameIdFromContainerId(container.id);
                    String mappedPath = SteamService.Companion.getAppDirPath(gameId);
                    MarkerUtils.INSTANCE.removeMarker(mappedPath, Marker.STEAM_DLL_REPLACED);
                    MarkerUtils.INSTANCE.removeMarker(mappedPath, Marker.STEAM_DLL_RESTORED);
                    MarkerUtils.INSTANCE.removeMarker(mappedPath, Marker.STEAM_COLDCLIENT_USED);
                    Log.i("ImageFsInstaller", "Cleared markers for container: " + container.getName() + " (ID: " + container.id + ")");
                } catch (Exception e) {
                    Log.w("ImageFsInstaller", "Failed to clear markers for container ID " + container.id + ": " + e.getMessage());
                }
            }
            Log.i("ImageFsInstaller", "Finished clearing Steam DLL markers for all containers");
        } catch (Exception e) {
            Log.e("ImageFsInstaller", "Error clearing Steam DLL markers: " + e.getMessage());
        }
    }

    /**
     * Ensures that:
     * - A shared home backing directory exists at imagefs_shared/home (containing xuser, etc.)
     * - The given imagefs rootDir exposes /home as a symlink to that shared root.
     *
     * This allows the same user home (e.g. .wine, .cache) to be shared across variants.
     */
    public static void ensureSharedHomeRoot(Context context, File rootDir) {
        File sharedHomeRoot = new File(ImageFs.getImageFsSharedDir(context), "home");
        if (!sharedHomeRoot.exists()) {
            sharedHomeRoot.mkdirs();
        }

        File homePathInImageFs = new File(rootDir, "home");
        if (FileUtils.isSymlink(homePathInImageFs)) {
            // Already symlinked: /imagefs/home is a symlink to imagefs_shared/home.
            return;
        }

        FileUtils.symlink(sharedHomeRoot.getPath(), homePathInImageFs.getPath());
    }

    /**
     * For Bionic: ensures rootDir/opt/<protonVersion> points to imagefs_shared/proton/<protonVersion>.
     * This keeps only the active Proton version linked in opt, matching pre-branch layout.
     */
    public static void ensureProtonVersionSymlink(Context context, File rootDir, String protonVersion) {
        if (protonVersion == null || protonVersion.isEmpty() || !protonVersion.startsWith("proton-")) return;
        File optDir = new File(rootDir, "opt");
        if (!optDir.exists() && !optDir.mkdirs()) {
            Log.e("ImageFsInstaller", "Failed to create opt directory: " + optDir.getAbsolutePath());
            return;
        }
        removeCurrentProtonSymlink(optDir, protonVersion);

        File targetVersionDir = resolveInstalledProtonDir(context, protonVersion);
        if (!targetVersionDir.isDirectory()) {
            Log.w("ImageFsInstaller", "Skipping Proton symlink; shared dir missing for " + protonVersion);
            return;
        }
        File optVersionLink = new File(optDir, protonVersion);
        try {
            File desiredTarget = targetVersionDir.getCanonicalFile();
            if (isLinkAlreadyCorrect(optVersionLink, desiredTarget)) return;
            if (!deleteExistingPathIfPresent(optVersionLink)) return;

            FileUtils.symlink(targetVersionDir.getAbsolutePath(), optVersionLink.getAbsolutePath());
            if (!Files.isSymbolicLink(optVersionLink.toPath())) {
                Log.e("ImageFsInstaller", "Failed to create Proton symlink at: " + optVersionLink.getAbsolutePath());
                return;
            }
            File linkedTarget = optVersionLink.getCanonicalFile();
            if (!linkedTarget.equals(desiredTarget)) {
                Log.e("ImageFsInstaller", "Proton symlink points to unexpected target: " + linkedTarget);
                return;
            }
            Log.d("ImageFsInstaller", "Created opt/" + protonVersion + " -> " + targetVersionDir.getAbsolutePath());
        } catch (Exception e) {
            Log.e("ImageFsInstaller", "ensureProtonVersionSymlink failed for " + protonVersion, e);
        }
    }

    private static boolean isLinkAlreadyCorrect(File optVersionLink, File desiredTarget) {
        if (!Files.isSymbolicLink(optVersionLink.toPath())) return false;
        try {
            return optVersionLink.getCanonicalFile().equals(desiredTarget);
        } catch (IOException ignored) {
            // Dangling symlink (or inaccessible target): treat as incorrect and replace.
            return false;
        }
    }

    private static boolean deleteExistingPathIfPresent(File path) {
        if (!Files.isSymbolicLink(path.toPath()) && !path.exists()) return true;
        if (FileUtils.delete(path)) return true;
        Log.e("ImageFsInstaller", "Failed to delete existing Proton path: " + path.getAbsolutePath());
        return false;
    }

    private static File resolveInstalledProtonDir(Context context, String protonVersion) {
        ContentsManager contentsManager = new ContentsManager(context);
        contentsManager.syncContents();
        ContentProfile profile = contentsManager.getProfileByEntryName(protonVersion);
        if (profile != null && (profile.type == ContentProfile.ContentType.CONTENT_TYPE_WINE
                || profile.type == ContentProfile.ContentType.CONTENT_TYPE_PROTON)) {
            return ContentsManager.getInstallDir(context, profile);
        }
        return new File(ImageFs.getSharedProtonDir(context), protonVersion);
    }

    /**
     * Removes the current Proton symlink(s) from opt/ so it can be replaced with the current proton
     * version symlink.
     */
    private static void removeCurrentProtonSymlink(File optDir, String activeProtonVersion) {
        File[] optEntries = optDir.listFiles();
        if (optEntries == null) {
            return;
        }

        for (File entry : optEntries) {
            if (!entry.getName().startsWith("proton-")) {
                continue;
            }
            if (entry.getName().equals(activeProtonVersion)) {
                continue;
            }
            if (FileUtils.isSymlink(entry)) {
                FileUtils.delete(entry);
            }
        }
    }
}
