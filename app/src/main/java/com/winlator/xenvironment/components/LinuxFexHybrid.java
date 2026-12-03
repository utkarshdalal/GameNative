package com.winlator.xenvironment.components;

import com.winlator.container.Container;
import com.winlator.core.FileUtils;
import com.winlator.core.envvars.EnvVars;
import com.winlator.xconnector.UnixSocketConfig;
import com.winlator.xenvironment.ImageFs;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Hybrid mode (the container's {@code enableAnticheat} switch): the container launches normally with its ARM64EC
 * Wine, and only the selected executables run as x86-64 glibc Wine processes under FEX's Linux frontend,
 * as clients of the same wineserver and prefix. The selection is done by the
 * container's Wine when it creates a process, from the {@code WINE_HYBRID_*} variables built here:
 *
 * <ul>
 *   <li>{@code WINE_HYBRID_X64_EXES}: ';'-separated exe names or Windows directory prefixes that run as x86-64.</li>
 *   <li>{@code WINE_HYBRID_X64_LOADER}: space-separated command that starts the x86-64 Wine loader.</li>
 *   <li>{@code WINE_HYBRID_X64_ENV}: ';'-separated {@code NAME=VALUE} changes for that command ({@code NAME=} unsets).</li>
 *   <li>{@code WINE_HYBRID_NATIVE_LOADER} / {@code _ENV}: the same for ARM64EC children of x86-64 processes.</li>
 *   <li>{@code WINE_HYBRID_NATIVE_EXES}: system programs that x86-64 processes hand back to the ARM64EC Wine.</li>
 * </ul>
 *
 * The x86-64 pieces live under {@code <files>/linuxfex-hybrid}: {@code fex-bionic} (FEX and FEXServer built
 * for bionic, started through the system linker), {@code rootfs} (x86-64 root filesystem), {@code native-vk}
 * (the Vulkan bridge), all from {@link #RUNTIME_ARCHIVE}, and {@code wine-<commit>}, the
 * x86-64 Wine built from the same commit as the container's Proton ({@link #WINE_COMMIT_FILE}). FEX runs under the native
 * helper {@link #PARENT_LIBRARY}, which stays the parent of every x86-64 process (child subreaper).
 * x86-64 processes have no Vulkan driver of their own: their win32u opens a small x86-64
 * {@code libvulkan.so.1} from {@code native-vk/guest} that passes every Vulkan call to {@code winevk-host.so},
 * which FEX loads into its host side; that library opens the app's own Vulkan loader and wrapper with
 * the bionic environment the container's Wine gets.
 * A thin container prefix is only complete through the prefix overlay library; the x86-64 side
 * loads an x86-64 build of it from the root filesystem through {@code /etc/ld.so.preload}, so it
 * reaches guest processes only, with the same {@code GN_OVERLAY_*} variables as the ARM64EC side.
 */
public final class LinuxFexHybrid {
    /** Container variables with this prefix reach x86-64 processes with the prefix removed. */
    public static final String ENV_PASSTHROUGH_PREFIX = "LINUXFEX_";
    /** Argument prefix FEX uses when it re-executes itself for a guest execve. */
    public static final String ENV_EXEC_PREFIX = "FEX_EXECPREFIX";
    public static final String DIR_NAME = "linuxfex-hybrid";
    public static final String FEX_DIR = "fex-bionic";
    /** Native helper that stays the parent of every x86-64 process (child subreaper). */
    public static final String PARENT_LIBRARY = "gnparent";
    /** Container variable that replaces the default selection (the game's install directory). */
    public static final String ENV_EXES = ENV_PASSTHROUGH_PREFIX + "HYBRID_EXES";
    public static final String NATIVE_VK_DIR = "native-vk";
    /** Prefix of the variables that winevk-host.so sets in the host side of an x86-64 process only. */
    public static final String HOST_ENV_PREFIX = "WINE_HYBRID_HOST_";
    public static final String NATIVE_EXES = "explorer.exe;services.exe;winedevice.exe;plugplay.exe;rpcss.exe;svchost.exe;wineboot.exe;conhost.exe;steam.exe;steamerrorreporter64.exe";
    /** Present in an ntdll.so that routes processes; a Wine without it ignores the variables. */
    public static final String NTDLL_MARKER = "WINE_HYBRID_X64_LOADER";
    public static final String GAMESCOPE_X11_DISPLAY = "GAMESCOPE_X11_DISPLAY";
    public static final String GAMESCOPE_WAYLAND_DISPLAY = "gamescope-0";
    public static final String STEAM_COMMON_DIR = "C:\\Program Files (x86)\\Steam\\steamapps\\common\\";
    /** Guest path of the x86-64 prefix overlay library inside the root filesystem. */
    public static final String OVERLAY_GUEST_LIB = "/usr/lib/x86_64-linux-gnu/libgnoverlay.so";
    /** Desktop of the session ({@code explorer /desktop=shell,...}); x86-64 processes started without a parent join it. */
    public static final String SESSION_DESKTOP = "shell";
    /** Steam tools "Proton EasyAntiCheat Runtime" and "Proton BattlEye Runtime". */
    public static final int EAC_RUNTIME_APP_ID = 1826330;
    public static final int BATTLEYE_RUNTIME_APP_ID = 1161040;
    public static final int[] AC_RUNTIME_APP_IDS = {EAC_RUNTIME_APP_ID, BATTLEYE_RUNTIME_APP_ID};
    /** Written into a runtime's directory once all of its depots are downloaded. */
    public static final String AC_RUNTIME_COMPLETE = ".complete";
    /** FEX, the root filesystem, the Vulkan bridge and the x86-64 dlls, extracted at the top of {@link #DIR_NAME}. */
    public static final String RUNTIME_ARCHIVE = "x64-guest-runtime-20261201.tzst";
    public static final String RUNTIME_SHA256 = "86c82004e6400ebec3d7f6fad8abf203a0ff6051defbef2bbdd338fdaa8472e0";
    /** Top-level directories of {@link #RUNTIME_ARCHIVE}; nothing else under {@link #DIR_NAME} belongs to it. */
    public static final String[] RUNTIME_DIRS = {FEX_DIR, "rootfs", NATIVE_VK_DIR};
    /** Commit the Proton tree was built from; its first {@link #WINE_COMMIT_LENGTH} characters name the matching x86-64 Wine. */
    public static final String WINE_COMMIT_FILE = "share/wine/build-commit";
    public static final int WINE_COMMIT_LENGTH = 10;
    /**
     * Proton builds that run with an x86-64 Wine of a later commit: {Proton build commit, x86-64 Wine commit}.
     * Only for a later commit that changed nothing on the Proton side.
     */
    static final String[][] X64_WINE_FOR_PROTON = {
        {"efbb3f12cc", "4e69a3f34c"}, // proton-11.0-3-arm64ec-1
    };
    /** Written into an x86-64 Wine directory once its archive is extracted. */
    public static final String WINE_COMPLETE = ".complete";

    private LinuxFexHybrid() {}

    public static boolean isEnabled(Container container) {
        return container != null && container.isAnticheatEnabled();
    }

    /** The x86-64 Wine commit for the Proton tree {@code protonDir}; null when the tree does not name one. */
    public static String wineCommit(File protonDir) {
        File file = new File(protonDir, WINE_COMMIT_FILE);
        String line = file.isFile() ? FileUtils.readFirstLine(file) : null;
        if (line == null) return null;
        String commit = line.trim().toLowerCase(Locale.ROOT);
        if (commit.length() < WINE_COMMIT_LENGTH) return null;
        commit = commit.substring(0, WINE_COMMIT_LENGTH);
        if (!commit.matches("[0-9a-f]+")) return null;
        for (String[] entry : X64_WINE_FOR_PROTON) if (entry[0].equals(commit)) return entry[1];
        return commit;
    }

    public static String wineArchive(String wineCommit) {
        return "x64-guest-wine-" + wineCommit + ".tzst";
    }

    public static File root(File filesDir) {
        return new File(filesDir, DIR_NAME);
    }

    public static File runtimeMarker(File filesDir) {
        return new File(root(filesDir), ".runtime-" + RUNTIME_ARCHIVE);
    }

    public static File wineDir(File filesDir, String wineCommit) {
        return new File(root(filesDir), "wine-" + wineCommit);
    }

    public static boolean isRuntimeInstalled(File filesDir) {
        return runtimeMarker(filesDir).isFile();
    }

    public static boolean isWineInstalled(File filesDir, String wineCommit) {
        return new File(wineDir(filesDir, wineCommit), WINE_COMPLETE).isFile();
    }

    /** Whether {@code protonDir} can run x86-64 processes: it names its x86-64 Wine and its ntdll routes processes. */
    public static boolean isSupportedProton(File protonDir) {
        return wineCommit(protonDir) != null && fileContains(nativeNtdll(protonDir), NTDLL_MARKER);
    }

    public static final class Layout {
        public final File root;
        public final File fexBin;
        public final File fexServer;
        public final File parent;
        public final File rootfs;
        public final File wine;
        public final File home;
        public final File run;
        public final File sidecar;

        /** @param wineCommit see {@link #wineCommit} */
        public Layout(File filesDir, File nativeLibraryDir, String wineCommit) {
            root = LinuxFexHybrid.root(filesDir);
            fexBin = new File(root, FEX_DIR + "/FEX");
            fexServer = new File(root, FEX_DIR + "/FEXServer");
            parent = new File(root, FEX_DIR + "/" + PARENT_LIBRARY);
            rootfs = new File(root, "rootfs");
            wine = wineDir(filesDir, wineCommit);
            home = new File(root, "home");
            run = new File(root, "run");
            sidecar = new File(root, "sidecar");
        }
    }

    public static Layout layout(File filesDir, File nativeLibraryDir, String wineCommit) {
        return new Layout(filesDir, nativeLibraryDir, wineCommit);
    }

    /** Runs the bionic {@code program} through the system linker: the app cannot execute files in its data directory. */
    public static String linkerCommand(File program) {
        return "/system/bin/linker64 " + program.getPath();
    }

    public static File nativeVkDir(Layout layout) {
        return new File(layout.root, NATIVE_VK_DIR);
    }

    /** Launch variables the host side of an x86-64 process needs for Vulkan: the bionic loader, wrapper and driver settings. */
    private static boolean isHostVulkan(String name) {
        return name.equals("LD_LIBRARY_PATH") || name.equals("VK_ICD_FILENAMES") || name.equals("VK_DRIVER_FILES")
                || name.equals("ANDROID_SYSVSHM_SERVER") || name.startsWith("ADRENOTOOLS_") || name.startsWith("WRAPPER_");
    }

    public static File x64Wine(Layout layout) {
        return new File(layout.wine, "lib/wine/x86_64-unix/wine64");
    }

    /**
     * The wineserver's userspace ntsync region as the library names it: {@code NTSYNC_SHM}, else
     * {@code $TMPDIR/ntsync_userspace.shm} of the launch environment. Empty when neither is set.
     */
    static String ntsyncShm(EnvVars env) {
        if (!env.get("NTSYNC_SHM").isEmpty()) return env.get("NTSYNC_SHM");
        return env.get("TMPDIR").isEmpty() ? "" : new File(env.get("TMPDIR"), "ntsync_userspace.shm").getPath();
    }

    public static File nativeNtdll(File protonDir) {
        return new File(protonDir, "lib/wine/aarch64-unix/ntdll.so");
    }

    public static File overlayLib(Layout layout) {
        return new File(layout.rootfs, OVERLAY_GUEST_LIB.substring(1));
    }

    /**
     * What is missing for a hybrid launch with the Proton tree {@code protonDir}; empty when it can run.
     * @param thinPrefix the container's prefix is completed by the overlay
     */
    public static List<String> missing(Layout layout, File protonDir, boolean thinPrefix) {
        List<String> missing = new ArrayList<>();
        for (File f : new File[] {layout.fexBin, layout.fexServer, layout.parent, x64Wine(layout), new File(layout.rootfs, "usr/lib"), new File(protonDir, "bin/wine"),
                new File(nativeVkDir(layout), "winevk-host.so"), new File(nativeVkDir(layout), "guest/libvulkan.so.1")}) {
            if (!f.exists()) missing.add(f.getPath());
            else if (f.getPath().contains(" ")) missing.add(f.getPath() + " (space in path)");
        }
        File ntdll = nativeNtdll(protonDir);
        if (!fileContains(ntdll, NTDLL_MARKER)) missing.add(ntdll.getPath() + " (no hybrid process routing)");
        if (thinPrefix && !overlayLib(layout).isFile()) missing.add(overlayLib(layout).getPath() + " (x86-64 overlay for a thin prefix)");
        return missing;
    }

    static boolean fileContains(File file, String text) {
        byte[] needle = text.getBytes(StandardCharsets.US_ASCII);
        byte[] buf = new byte[1 << 16];
        int keep = needle.length - 1, filled = 0, n;
        try (InputStream in = new FileInputStream(file)) {
            while ((n = in.read(buf, filled, buf.length - filled)) > 0) {
                int end = filled + n;
                outer:
                for (int i = 0; i + needle.length <= end; i++) {
                    for (int j = 0; j < needle.length; j++) if (buf[i + j] != needle[j]) continue outer;
                    return true;
                }
                int tail = Math.min(keep, end);
                System.arraycopy(buf, end - tail, buf, 0, tail);
                filled = tail;
            }
        } catch (IOException e) {
            return false;
        }
        return false;
    }

    /**
     * The game's install directory under each Windows path a launch can use: the mapped drive and,
     * for Steam's own launches, the Steam library path that links to the same directory.
     */
    public static String defaultExes(String driveLetter, String gameDir) {
        if (gameDir == null || gameDir.isEmpty()) return "";
        String name = new File(gameDir).getName();
        String drive = driveLetter + ":\\";
        return name.isEmpty() ? drive : drive + ";" + STEAM_COMMON_DIR + name + "\\";
    }

    public static File acRuntimeDir(File filesDir, int appId) {
        return new File(filesDir, DIR_NAME + "/ac-runtimes/" + appId);
    }

    public static boolean isAcRuntimeComplete(File dir) {
        return new File(dir, AC_RUNTIME_COMPLETE).isFile();
    }

    /** The directory of a downloaded runtime that holds {@code versionDir}, at its top or one level down; null when not complete. */
    static File acRuntimeRoot(File dir, String versionDir) {
        if (!isAcRuntimeComplete(dir)) return null;
        if (new File(dir, versionDir).isDirectory()) return dir;
        File[] children = dir.listFiles(File::isDirectory);
        if (children != null) {
            for (File child : children) if (new File(child, versionDir).isDirectory()) return child;
        }
        return null;
    }

    /**
     * Points Wine at the downloaded anti-cheat runtimes the way Proton's lsteamclient does for the
     * installed Steam tools. A value the container sets is kept.
     */
    public static void putAcRuntimes(EnvVars env, File filesDir) {
        putAcRuntime(env, "PROTON_EAC_RUNTIME", acRuntimeRoot(acRuntimeDir(filesDir, EAC_RUNTIME_APP_ID), "v2"));
        putAcRuntime(env, "PROTON_BATTLEYE_RUNTIME", acRuntimeRoot(acRuntimeDir(filesDir, BATTLEYE_RUNTIME_APP_ID), "v1"));
    }

    private static void putAcRuntime(EnvVars env, String name, File dir) {
        if (dir != null && !env.has(name)) env.put(name, dir.getPath());
    }

    public static String x64Loader(Layout layout) {
        return linkerCommand(layout.parent) + " 1 " + linkerCommand(layout.fexBin) + " " + x64Wine(layout).getPath();
    }

    public static String nativeLoader(File protonDir) {
        return "/system/bin/linker64 " + new File(protonDir, "bin/wine").getPath();
    }

    public static String sessionX11Socket(EnvVars env, String rootDir) {
        String gamescope = env.get(GAMESCOPE_X11_DISPLAY);
        return gamescope.isEmpty() ? rootDir + UnixSocketConfig.XSERVER_PATH : gamescope;
    }

    private static boolean isHostOnly(String name) {
        return name.equals("LD_PRELOAD") || name.equals("LD_LIBRARY_PATH") || name.equals("HODLL")
                || name.equals("WINEDLLPATH") || name.equals("WINELOADER") || name.equals("WINESERVER")
                || name.startsWith("REDIRECT_") || name.startsWith("FEX_")
                || name.equals("VK_LAYER_PATH") || name.equals("GST_PLUGIN_PATH")
                || name.startsWith("ADRENOTOOLS_") || name.startsWith("WRAPPER_");
    }

    /**
     * Changes from the launch environment {@code env} to the x86-64 process environment, in order;
     * an empty value removes the variable. Bionic-only variables (preloads, library paths, the
     * ARM64EC emulator's FEX settings, the bionic Vulkan driver, layers and GStreamer plugins)
     * are removed (the Vulkan ones reach FEX's host side as {@code WINE_HYBRID_HOST_<name>}), and
     * {@code LINUXFEX_<name>} container variables reach the x86-64 process as {@code <name>}.
     */
    public static EnvVars x64Changes(Layout layout, String x11Socket, String defaultPrefix, EnvVars env) {
        EnvVars changes = new EnvVars();
        for (String name : env) {
            if (isHostOnly(name)) changes.put(name, "");
        }
        changes.put("HOME", layout.home.getPath());
        changes.put("XDG_RUNTIME_DIR", layout.run.getPath());
        changes.put("TMPDIR", layout.run.getPath());
        // the region file follows TMPDIR, which differs here: name the server's file
        String ntsyncShm = ntsyncShm(env);
        if (!ntsyncShm.isEmpty()) changes.put("NTSYNC_SHM", ntsyncShm);
        changes.put("XDG_DATA_HOME", layout.home.getPath());
        changes.put("XDG_CONFIG_HOME", layout.home.getPath());
        changes.put("PATH", new File(layout.wine, "bin").getPath() + ":/usr/bin:/bin");
        changes.put("LANG", "C.UTF-8");
        // one prefix, one profile: the x86-64 Wine names its user after the Unix user, as the container's Wine does
        changes.put("USER", ImageFs.USER);
        changes.put("LOGNAME", ImageFs.USER);
        changes.put("FEX_ROOTFS", layout.rootfs.getPath());
        changes.put("FEX_HIGHVAWINDOW", "1");
        changes.put("FEX_SIDECARDIR", layout.sidecar.getPath());
        changes.put("FEX_NEEDSSECCOMP", "1");
        changes.put("FEX_PROCHIDEPIDFILTER", "1");
        changes.put(ENV_EXEC_PREFIX, linkerCommand(layout.fexBin));
        changes.put("WINEARCH", "wow64");
        // HOME changes, so the prefix must be named even where the launch relies on the default
        changes.put("WINEPREFIX", env.has("WINEPREFIX") && !env.get("WINEPREFIX").isEmpty() ? env.get("WINEPREFIX") : defaultPrefix);
        changes.put("DISPLAY", x11Socket);
        String launchRunDir = env.get("XDG_RUNTIME_DIR");
        if (!env.get(GAMESCOPE_X11_DISPLAY).isEmpty() && !launchRunDir.isEmpty())
            changes.put("WAYLAND_DISPLAY", new File(launchRunDir, GAMESCOPE_WAYLAND_DISPLAY).getPath());
        // a process that x86-64 code starts with a plain exec gets only this environment, not the one Steam gave its parent
        String appId = env.get("STEAMHOST_APPID");
        if (!appId.isEmpty()) {
            changes.put("SteamAppId", appId);
            changes.put("SteamGameId", appId);
            changes.put("SteamOverlayGameId", appId);
        }
        // the host side gets the bionic Vulkan settings under another name; the guest gets no Vulkan driver at all
        for (String name : env) {
            if (isHostVulkan(name)) changes.put(HOST_ENV_PREFIX + name, env.get(name));
        }
        changes.put(HOST_ENV_PREFIX + "VK_DRIVER_FILES", "");
        changes.put("VK_ICD_FILENAMES", "");
        changes.put("VK_DRIVER_FILES", "/dev/null");
        changes.put("LD_LIBRARY_PATH", new File(nativeVkDir(layout), "guest").getPath());
        changes.put("FEX_THUNKHOSTLIBS", nativeVkDir(layout).getPath());
        changes.put("WINE_HYBRID_DESKTOP", SESSION_DESKTOP);
        String prefix = ENV_PASSTHROUGH_PREFIX;
        for (String name : env) {
            if (name.startsWith(prefix) && name.length() > prefix.length() && !name.equals(ENV_EXES)) {
                changes.put(name.substring(prefix.length()), env.get(name));
            }
        }
        return changes;
    }

    /**
     * Encodes {@code changes} for {@code WINE_HYBRID_X64_ENV} and their reversal for
     * {@code WINE_HYBRID_NATIVE_ENV} (each name back to its value in {@code env}, or removed).
     * A name whose value on either side contains ';' cannot be encoded; it is left unchanged and
     * added to {@code skipped}.
     */
    public static String[] encodeEnv(EnvVars changes, EnvVars env, List<String> skipped) {
        return encodeEnv(changes, env, skipped, new EnvVars());
    }

    public static String[] encodeEnv(EnvVars changes, EnvVars env, List<String> skipped, EnvVars nativeKeeps) {
        StringBuilder x64 = new StringBuilder(), nativeEnv = new StringBuilder();
        for (String name : changes) {
            String value = changes.get(name);
            String original = env.get(name);
            if (original.isEmpty()) original = nativeKeeps.get(name);
            if (value.contains(";") || original.contains(";") || name.contains(";") || name.contains("=")) {
                skipped.add(name);
                continue;
            }
            if (x64.length() > 0) {
                x64.append(';');
                nativeEnv.append(';');
            }
            x64.append(name).append('=').append(value);
            nativeEnv.append(name).append('=').append(original);
        }
        return new String[] {x64.toString(), nativeEnv.toString()};
    }

    /**
     * Adds the hybrid variables to the launch environment {@code env}; everything already in it stays
     * as the container's own Wine needs it. In-process sync stays as the container has it: the x86-64
     * Wine joins the server's userspace ntsync region. Returns the names that could not be passed (see {@link #encodeEnv}).
     */
    public static List<String> apply(EnvVars env, Layout layout, File protonDir, String x11Socket, String defaultPrefix, String exes) {
        List<String> skipped = new ArrayList<>();
        EnvVars nativeKeeps = new EnvVars();
        nativeKeeps.put("DISPLAY", x11Socket);
        nativeKeeps.put("WAYLAND_DISPLAY", GAMESCOPE_WAYLAND_DISPLAY);
        String[] encoded = encodeEnv(x64Changes(layout, x11Socket, defaultPrefix, env), env, skipped, nativeKeeps);
        env.put("WINEESYNC", "0");
        env.put("WINEFSYNC", "0");
        // the x86-64 processes join the userspace region; a kernel /dev/ntsync is not used in this mode
        env.put("PROTON_NO_KERNEL_NTSYNC", "1");
        env.put("WINE_HYBRID_X64_EXES", exes);
        env.put("WINE_HYBRID_X64_LOADER", x64Loader(layout));
        env.put("WINE_HYBRID_X64_ENV", encoded[0]);
        env.put("WINE_HYBRID_NATIVE_LOADER", nativeLoader(protonDir));
        env.put("WINE_HYBRID_NATIVE_ENV", encoded[1]);
        env.put("WINE_HYBRID_NATIVE_EXES", NATIVE_EXES);
        return skipped;
    }

    /** {@link #ENV_EXES} when the container sets it, otherwise the game directory of the A: drive. */
    public static String selectedExes(Container container, EnvVars env) {
        String exes = env.get(ENV_EXES);
        if (!exes.isEmpty()) return exes;
        for (String[] drive : Container.drivesIterator(container.getDrives())) {
            if (drive[0].equals("A")) exes = defaultExes(drive[0], drive[1]);
        }
        return exes;
    }

    /**
     * Adds the hybrid variables of {@code container}'s launch to {@code env} and returns the environment
     * FEXServer starts with. When the container does not use the mode, returns null and leaves {@code env}
     * as it is. Names that could not be passed are added to {@code skipped}.
     */
    public static EnvVars applyLaunch(Container container, EnvVars env, Layout layout, File filesDir, File protonDir,
                                      String x11Socket, String defaultPrefix, List<String> skipped) {
        if (!isEnabled(container)) return null;
        String exes = selectedExes(container, env);
        putAcRuntimes(env, filesDir);
        EnvVars fexServerEnv = x64Env(env, layout, x11Socket, defaultPrefix);
        skipped.addAll(apply(env, layout, protonDir, x11Socket, defaultPrefix, exes));
        return fexServerEnv;
    }

    /** The complete x86-64 environment, for processes the app starts itself (FEXServer). */
    public static EnvVars x64Env(EnvVars env, Layout layout, String x11Socket, String defaultPrefix) {
        EnvVars changes = x64Changes(layout, x11Socket, defaultPrefix, env);
        EnvVars result = new EnvVars();
        result.putAll(env);
        for (String name : changes) {
            if (changes.get(name).isEmpty()) result.remove(name);
            else result.put(name, changes.get(name));
        }
        return result;
    }

    /** Creates the x86-64 side's own directories and its resolver configuration. */
    public static void prepare(Layout layout, String dns) {
        layout.home.mkdirs();
        layout.run.mkdirs();
        FileUtils.chmod(layout.run, 0700);
        layout.sidecar.mkdirs();
        FileUtils.chmod(layout.sidecar, 0700);
        File etc = new File(layout.rootfs, "etc");
        etc.mkdirs();
        FileUtils.writeString(new File(etc, "resolv.conf"), "nameserver " + dns + "\n");
        if (overlayLib(layout).isFile()) FileUtils.writeString(new File(etc, "ld.so.preload"), OVERLAY_GUEST_LIB + "\n");
    }
}
