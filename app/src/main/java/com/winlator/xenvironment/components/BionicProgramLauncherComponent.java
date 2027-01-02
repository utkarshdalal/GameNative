package com.winlator.xenvironment.components;

import android.app.Service;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.Image;
import android.net.ConnectivityManager;
import android.net.InetAddresses;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.system.Os;
import android.provider.ContactsContract;
import android.util.Log;
import android.view.Display;

import androidx.annotation.NonNull;

import com.winlator.PrefManager;

import app.gamenative.PluviaApp;
import app.gamenative.display.GameNativeDrm;
import app.gamenative.display.GamescopeSettings;
import app.gamenative.utils.Cross86;
import app.gamenative.utils.FexCodeCaches;
import app.gamenative.utils.FexCodeMaps;
import app.gamenative.utils.LsfgQuickMenuHelper;
import app.gamenative.shadercache.FossilizeManager;
import app.gamenative.neuralscale.NeuralscaleSettings;
import app.gamenative.utils.LsfgVkManager;
import app.gamenative.utils.RuntimeCapture;
import com.winlator.box86_64.Box86_64Preset;
import com.winlator.box86_64.Box86_64PresetManager;
import com.winlator.container.Container;
import com.winlator.container.ContainerOverlay;
import com.winlator.container.Shortcut;
import com.winlator.contents.ContentProfile;
import com.winlator.contents.ContentsManager;
import com.winlator.core.Callback;
import com.winlator.core.DefaultVersion;
import com.winlator.core.envvars.EnvVarRedaction;
import com.winlator.core.envvars.EnvVars;
import com.winlator.core.AppUtils;
import com.winlator.core.FileUtils;
import com.winlator.core.GPUInformation;
import com.winlator.core.ProcessHelper;
import com.winlator.core.SharedComponents;
import com.winlator.core.TarCompressorUtils;
import com.winlator.core.WineInfo;
import com.winlator.fexcore.FEXCoreManager;
import com.winlator.fexcore.FEXCorePreset;
import com.winlator.fexcore.FEXCorePresetManager;
import com.winlator.sysvshm.SysVSHMConnectionHandler;
import com.winlator.sysvshm.SysVSHMRequestHandler;
import com.winlator.sysvshm.SysVSharedMemory;
import com.winlator.xconnector.UnixSocketConfig;
import com.winlator.xconnector.XConnectorEpoll;
import com.winlator.xenvironment.ImageFs;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;

import app.gamenative.BuildConfig;
import app.gamenative.PluviaApp;
import app.gamenative.events.AndroidEvent;
import app.gamenative.service.SteamService;

public class BionicProgramLauncherComponent extends GuestProgramLauncherComponent {
    private String guestExecutable;
    private static int pid = -1;
    private String[] bindingPaths;
    private EnvVars envVars;
    private WineInfo wineInfo;
    private String box64Version = DefaultVersion.BOX64;
    private String box64Preset = Box86_64Preset.COMPATIBILITY;
    private String fexcorePreset = FEXCorePreset.INTERMEDIATE;
    private Callback<Integer> terminationCallback;
    private static final Object lock = new Object();
    static final String GST_FEATURE_RANK = "ximagesink:3000,avdec_wmav1:PRIMARY,avdec_wmav2:PRIMARY,avdec_wmapro:PRIMARY,avdec_wmalossless:PRIMARY,avdec_wmavoice:PRIMARY";

    static String gstFeatureRank(String containerRank) {
        return containerRank == null || containerRank.isEmpty() ? GST_FEATURE_RANK : GST_FEATURE_RANK + "," + containerRank;
    }

    private boolean wow64Mode = true;
    private final ContentsManager contentsManager;
    private final ContentProfile wineProfile;
    private Container container;
    private File workingDir;

    public void setWineInfo(WineInfo wineInfo) {
        this.wineInfo = wineInfo;
    }
    public WineInfo getWineInfo() {
        return this.wineInfo;
    }

    public Container getContainer() { return this.container; }
    public void setContainer(Container container) {
        this.container = container;
        // A session that was killed leaves its file behind; helper commands run before the next write.
        if (container != null) FEXCoreManager.deleteContainerConfig(container.getRootDir());
    }

    // The full shim is preloaded only while the external-storage fast path is active.
    // Otherwise modern preloads the minimal one and legacy preloads none.
    private String resolveLibredirectPreload(ImageFs imageFs) {
        if (fastExternalLoadingActive()) {
            return imageFs.getLibDir() + (BuildConfig.MODERN_ANDROID ? "/libredirect-bionic-wx.so" : "/libredirect-bionic.so");
        }
        return BuildConfig.MODERN_ANDROID ? imageFs.getLibDir() + "/libredirect-bionic-wx-minimal.so" : null;
    }

    private boolean fastExternalLoadingActive() {
        if (container == null || !container.isFasterExternalLoading() || isColorOs17()) return false;
        String ffpGameDir = gameDrivePath();
        return ffpGameDir != null && ffpGameDir.startsWith("/storage/")
                && !ffpGameDir.startsWith("/storage/emulated/");
    }

    private String gameDrivePath() {
        if (container == null) {
            return null;
        }
        for (String[] drive : Container.drivesIterator(container.getDrives())) {
            if (drive[0].equals("A")) {
                try {
                    return new File(drive[1]).getCanonicalPath();
                } catch (IOException e) {
                    return drive[1];
                }
            }
        }
        return null;
    }

    // exFAT/FAT volumes reachable through MediaProvider's FUSE mount fold case;
    // ext4/f2fs do not. Probe an existing component with its case toggled.
    static boolean isCaseInsensitivePath(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        String candidate = path;
        while (candidate.endsWith("/") && candidate.length() > 1) {
            candidate = candidate.substring(0, candidate.length() - 1);
        }
        while (!candidate.isEmpty()) {
            int slash = candidate.lastIndexOf('/');
            String name = slash >= 0 ? candidate.substring(slash + 1) : candidate;
            String parent = slash >= 0 ? candidate.substring(0, slash) : null;
            if (!name.isEmpty()) {
                String toggled = toggleAsciiCase(name);
                if (!toggled.equals(name)) {
                    String probe = parent == null ? toggled : parent + "/" + toggled;
                    if (new File(probe).exists()) {
                        return true;
                    }
                    if (new File(candidate).exists()) {
                        return false;
                    }
                }
            }
            if (parent == null || parent.isEmpty()) {
                break;
            }
            candidate = parent;
        }
        return false;
    }

    private static String toggleAsciiCase(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 'a' && c <= 'z') {
                sb.append((char) (c - 32));
            } else if (c >= 'A' && c <= 'Z') {
                sb.append((char) (c + 32));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    static boolean isColorOs17() {
        String rom = systemProperty("ro.build.version.oplusrom");
        if (rom != null && rom.startsWith("V17")) return true;
        if (Build.VERSION.SDK_INT < 37) return false;
        String maker = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.toLowerCase(Locale.ROOT);
        return maker.equals("oneplus") || maker.equals("oppo") || maker.equals("realme");
    }

    private static String systemProperty(String name) {
        try {
            Class<?> cls = Class.forName("android.os.SystemProperties");
            Object value = cls.getMethod("get", String.class).invoke(null, name);
            return value instanceof String && !((String) value).isEmpty() ? (String) value : null;
        }
        catch (Exception e) {
            return null;
        }
    }

    /** Numeric Steam appid for the game in this container (e.g. "221380").
     *  Set from XServerScreen before start(); only consumed in real-Steam mode
     *  to publish SteamGameId / SteamAppId for the steam_helper handshake. */
    private String steamAppId;
    public void setSteamAppId(String steamAppId) { this.steamAppId = steamAppId; }

    public BionicProgramLauncherComponent(ContentsManager contentsManager, ContentProfile wineProfile) {
        this.contentsManager = contentsManager;
        this.wineProfile = wineProfile;
    }

    private Runnable preUnpack;
    public void setPreUnpack(Runnable r) { this.preUnpack = r; }
    private BooleanSupplier launchCancelled;
    public void setLaunchCancelled(BooleanSupplier launchCancelled) { this.launchCancelled = launchCancelled; }
    // False while the guest executable is a prerequisite installer that runs before the game.
    private boolean gameStart = true;
    public void setGameStart(boolean gameStart) { this.gameStart = gameStart; }
    // Runs after each guest launch, with the guest's own wine already spawned.
    private Runnable onGuestStarted;
    public void setOnGuestStarted(Runnable r) { this.onGuestStarted = r; }
    private static final Object startState = new Object();
    private static Thread startingThread;
    private static final List<BionicProgramLauncherComponent> deferredStops = new ArrayList<>();

    @Override
    public void start() {
        synchronized (lock) {
            synchronized (startState) {
                startingThread = Thread.currentThread();
            }
            try {
                FexCodeCaches.onGuestStarting(environment.getContext(), contentsManager, this, gameStart);
                stop();
                if (wineInfo.isArm64EC())
                    extractEmulatorsDlls();
                else
                    extractBox64Files();
                if (preUnpack != null) preUnpack.run();
                if (launchCancelled != null && launchCancelled.getAsBoolean()) throw new IllegalStateException("Launch cancelled before the guest started");
                FexCodeCaches.onGuestReady(this);
                pid = execGuestProgram();
                Log.d("BionicProgramLauncherComponent", "Process " + pid + " started");
                SteamService.setKeepAlive(true);
                if (pid != -1 && onGuestStarted != null) onGuestStarted.run();
            } finally {
                List<BionicProgramLauncherComponent> stops;
                synchronized (startState) {
                    startingThread = null;
                    stops = new ArrayList<>(deferredStops);
                    deferredStops.clear();
                }
                for (BionicProgramLauncherComponent component : stops) {
                    try {
                        component.stop();
                    } catch (RuntimeException e) {
                        Log.e("BionicProgramLauncherComponent", "Deferred stop failed", e);
                    }
                }
            }
        }
    }

    @Override
    public void stop() {
        synchronized (startState) {
            if (startingThread != null && startingThread != Thread.currentThread()) {
                if (!deferredStops.contains(this)) deferredStops.add(this);
                Log.w("BionicProgramLauncherComponent", "Stop requested while " + startingThread.getName() + " is starting the guest; it stops once start ends");
                return;
            }
        }
        synchronized (lock) {
            if (pid != -1) {
                Process.killProcess(pid);
                Log.d("BionicProgramLauncherComponent", "Stopped process " + pid);
                List<ProcessHelper.ProcessInfo> subProcesses = ProcessHelper.listSubProcesses();
                for (ProcessHelper.ProcessInfo subProcess : subProcesses) {
                    Process.killProcess(subProcess.pid);
                }
                SteamService.setKeepAlive(false);
            }
            execShellCommand("wineserver -k");
            if (container != null) FEXCoreManager.deleteContainerConfig(container.getRootDir());
        }
    }

    public Callback<Integer> getTerminationCallback() {
        return terminationCallback;
    }

    public void setTerminationCallback(Callback<Integer> terminationCallback) {
        this.terminationCallback = terminationCallback;
    }

    public String getGuestExecutable() {
        return guestExecutable;
    }

    public void setGuestExecutable(String guestExecutable) {
        this.guestExecutable = guestExecutable;
    }

    public boolean isWoW64Mode() {
        return wow64Mode;
    }

    public void setWoW64Mode(boolean wow64Mode) {
        this.wow64Mode = wow64Mode;
    }

    public String[] getBindingPaths() {
        return bindingPaths;
    }

    public void setBindingPaths(String[] bindingPaths) {
        this.bindingPaths = bindingPaths;
    }

    public EnvVars getEnvVars() {
        return envVars;
    }

    public void setEnvVars(EnvVars envVars) {
        this.envVars = envVars;
    }

    public String getBox64Preset() {
        return box64Preset;
    }

    public void setBox64Preset(String box64Preset) {
        this.box64Preset = box64Preset;
    }

    public void setFEXCorePreset (String fexcorePreset) { this.fexcorePreset = fexcorePreset; }

    public String getFEXCorePreset() { return fexcorePreset; }

    public File getWorkingDir() {
        return workingDir;
    }

    public void setWorkingDir(File workingDir) {
        this.workingDir = workingDir;
    }

    private int execGuestProgram() {

        final int MAX_PLAYERS = 4;

        // Get the number of enabled players directly from ControllerManager.
        for (int i = 0; i < MAX_PLAYERS; i++) {
            String memPath;
            if (i == 0) {
                // Player 1 uses the original, non-numbered path that is known to work.
                memPath = "/data/data/app.gamenative/files/imagefs/tmp/gamepad.mem";
            } else {
                // Players 2, 3, 4 use a 1-based index.
                memPath = "/data/data/app.gamenative/files/imagefs/tmp/gamepad" + i + ".mem";
            }

            File memFile = new File(memPath);
            memFile.getParentFile().mkdirs();
            try (RandomAccessFile raf = new RandomAccessFile(memFile, "rw")) {
                raf.setLength(64);
            } catch (IOException e) {
                Log.e("EVSHIM_HOST", "Failed to create mem file for player index "+i, e);
            }
        }
        Context context = environment.getContext();
        ImageFs imageFs = ImageFs.find(context);
        File rootDir = imageFs.getRootDir();

        PrefManager.init(context);
        boolean enableBox86_64Logs = PrefManager.getBoolean("enable_box86_64_logs", true);
        boolean shareAndroidClipboard = PrefManager.getBoolean("share_android_clipboard", false);
        boolean enablePebLogs = PrefManager.getBoolean("enable_peb_logs", false);

        // Always set this to defer handling to WineRequestComponent
        envVars.put("WINE_OPEN_WITH_ANDROID_BROwSER", "1"); // Pipetto wine has a typo, so we need 2 envvar for it to work
        envVars.put("WINE_OPEN_WITH_ANDROID_BROWSER", "1");

        if (shareAndroidClipboard) {
            envVars.put("WINE_FROM_ANDROID_CLIPBOARD", "1");
            envVars.put("WINE_TO_ANDROID_CLIPBOARD", "1");
        }
        if (enablePebLogs) {
            envVars.put("WINE_LOG_PEB_DATA", "1");
        }

        EnvVars envVars = new EnvVars();

        // Use the ControllerManager's dynamic count for the environment variable
        envVars.put("EVSHIM_MAX_PLAYERS", String.valueOf(MAX_PLAYERS));
        if (true) {
            envVars.put("EVSHIM_SHM_ID", 1);
        }
        addBox64EnvVars(envVars, enableBox86_64Logs);
        EnvVars fexPreset = FEXCorePresetManager.getEnvVars(context, fexcorePreset);
        boolean fexContainerConfig = wineInfo.isArm64EC() && container != null;
        EnvVars fexConfig = fexContainerConfig ? FEXCoreManager.takeAppConfigOptions(fexPreset) : new EnvVars();
        envVars.putAll(fexPreset);

        String renderer = GPUInformation.getRenderer(context);

        if (renderer.contains("Mali"))
            envVars.put("BOX64_MMAP32", "0");

        if (envVars.get("BOX64_MMAP32").equals("1") && !wineInfo.isArm64EC())
            envVars.put("WRAPPER_DISABLE_PLACED", "1");

        // Setting up essential environment variables for Wine
        envVars.put("HOME", imageFs.home_path);
        envVars.put("USER", ImageFs.USER);
        envVars.put("TMPDIR", rootDir.getPath() + "/usr/tmp");
        new File(imageFs.home_path + "/.wine/drive_c" + rootDir.getPath() + "/usr/tmp").mkdirs();

        // Gamescope owns DISPLAY for its children (its Xwayland); only X11 mode claims :0 here.
        final boolean gamescopeMode = isGamescopeMode();
        if (!gamescopeMode) {
            envVars.put("DISPLAY", ":0");
        }
        else {
            // Both are read on the GUEST side and must be in this envp: GNDRM_HDR is what makes KMS
            // serve the 10-bit PQ surface formats a title needs to see HDR at all, and DXVK_HDR is what makes
            // DXVK report an HDR10 output to the game.
            final boolean hdr = isHdrSession();
            envVars.put("GNDRM_HDR", hdr ? "1" : "0");
            if (hdr) envVars.put("DXVK_HDR", "1");
        }

        String winePath = imageFs.getWinePath() + "/bin";

        Log.d("BionicProgramLauncherComponent", "WinePath is " + winePath);

        envVars.put("PATH", winePath + ":" +
                rootDir.getPath() + "/usr/bin");
        if (BuildConfig.MODERN_ANDROID) envVars.put("REDIRECT_EXEC__PROC_SELF_EXE", winePath + "/wine");

        String ldLibraryPath = rootDir.getPath() + "/usr/lib" + ":" + "/system/lib64";
        if (BuildConfig.MODERN_ANDROID) ldLibraryPath += ":" + imageFs.getWinePath() + "/lib";
        envVars.put("LD_LIBRARY_PATH", ldLibraryPath);
        envVars.put("ANDROID_SYSVSHM_SERVER", rootDir.getPath() + UnixSocketConfig.SYSVSHM_SERVER_PATH);
        envVars.put("FONTCONFIG_PATH", rootDir.getPath() + "/usr/etc/fonts");

        envVars.put("XDG_DATA_DIRS", rootDir.getPath() + "/usr/share");
        envVars.put("XDG_CONFIG_DIRS", rootDir.getPath() + "/usr/etc/xdg");
        envVars.put("GST_PLUGIN_PATH", rootDir.getPath() + "/usr/lib/gstreamer-1.0");
        envVars.put("VK_LAYER_PATH", rootDir.getPath() + "/usr/share/vulkan/implicit_layer.d" + ":" + rootDir.getPath() + "/usr/share/vulkan/explicit_layer.d");
        envVars.put("WINE_NO_DUPLICATE_EXPLORER", "1");
        envVars.put("PREFIX", rootDir.getPath() + "/usr");
        envVars.put("WINE_DISABLE_FULLSCREEN_HACK", "1");
        envVars.put("ENABLE_UTIL_LAYER", "1");
        envVars.put("GST_PLUGIN_FEATURE_RANK", GST_FEATURE_RANK);
        envVars.put("ALSA_CONFIG_PATH", rootDir.getPath() + "/usr/share/alsa/alsa.conf" + ":" + rootDir.getPath() + "/usr/etc/alsa/conf.d/android_aserver.conf");
        envVars.put("ALSA_PLUGIN_DIR", rootDir.getPath() + "/usr/lib/alsa-lib");
        envVars.put("OPENSSL_CONF", rootDir.getPath() + "/usr/etc/tls/openssl.cnf");
        envVars.put("SSL_CERT_FILE", rootDir.getPath() + "/usr/etc/tls/cert.pem");
        envVars.put("SSL_CERT_DIR", rootDir.getPath() + "/usr/etc/tls/certs");
        // Wine's crypt32 imports this bundle into the Windows ROOT certificate store. Without it
        // the store only holds Wine's built-in Microsoft roots: Android 14+ moved the system CAs
        // to an APEX path Wine does not scan, so TLS verification fails for anything that trusts
        // via the Windows store (e.g. the EOS SDK's websockets, winhttp/wininet callers).
        envVars.put("WINE_ADDITIONAL_CERTS_DIR", rootDir.getPath() + "/usr/etc/tls/cert.pem");
        envVars.put("WINE_X11FORCEGLX", "1");
        envVars.put("WINE_GST_NO_GL", "1");
        envVars.put("SteamGameId", "0");

        envVars.put("ANDROID_RESOLV_DNS", primaryDns(context));
        envVars.put("WINE_NEW_NDIS", "1");

        String ld_preload = "";
        // Some vendor libandroid.so builds (notably Xiaomi's) depend on a system
        // libjpeg-hyper.so whose jsimd symbols are supplied by the matching system
        // libjpeg.so.  Our imagefs also ships libjpeg.so, and LD_LIBRARY_PATH puts
        // it first for Wine dependencies.  Scope this workaround to Bionic Steam
        // launches on devices that actually ship libjpeg-hyper, so unrelated Bionic
        // Wine processes keep their existing imagefs libjpeg resolution.
        boolean hasVendorJpegHyper = new File("/system_ext/lib64/libjpeg-hyper.so").exists()
                || new File("/system_ext/lib/libjpeg-hyper.so").exists()
                || new File("/vendor/lib64/libjpeg-hyper.so").exists()
                || new File("/vendor/lib/libjpeg-hyper.so").exists();
        String systemJpegPath = Build.SUPPORTED_64_BIT_ABIS.length > 0
                ? "/system/lib64/libjpeg.so"
                : "/system/lib/libjpeg.so";
        if (container != null && container.isLaunchBionicSteam()
                && hasVendorJpegHyper && new File(systemJpegPath).exists()) {
            ld_preload += systemJpegPath;
        }
        String sysvPath = imageFs.getLibDir() + "/libandroid-sysvshm.so";
        String evshimPath = context.getApplicationInfo().nativeLibraryDir + "/libevshim.so";
        String replacePath = resolveLibredirectPreload(imageFs);

        if (new File(sysvPath).exists()) {
            if (!ld_preload.isEmpty()) ld_preload += ":";
            ld_preload += sysvPath;
        }

        if (!ld_preload.isEmpty()) ld_preload += ":";
        ld_preload += evshimPath;
        String dnsV4MappedPath = context.getApplicationInfo().nativeLibraryDir + "/libgamenative_dns_v4mapped.so";
        if (new File(dnsV4MappedPath).exists()) {
            ld_preload += ":" + dnsV4MappedPath;
        }
        if (replacePath != null) ld_preload += ":" + replacePath;

        envVars.put("LD_PRELOAD", ld_preload);
        envVars.put("EVSHIM_WINE", 1);
        envVars.put("EVSHIM_SHM_NAME", "controller-shm0");
        envVars.put("SDL_LINUX_JOYSTICK_CLASSIC", "1");

        if (fastExternalLoadingActive()) {
            envVars.put("FFP_ENABLE", "1");
            envVars.put("FFP_MARKERS", "/steamapps/common/;/dosdevices/a:");
        }
        String gameDrive = gameDrivePath();
        if (isCaseInsensitivePath(gameDrive)) {
            envVars.put("WINE_FS_CASE_INSENSITIVE", gameDrive);
        }

        // Check for specific shared memory libraries
//        if ((new File(imageFs.getLibDir(), "libandroid-sysvshm.so")).exists()){
//            ld_preload = imageFs.getLibDir() + "/libandroid-sysvshm.so";
//        }

        //String nativeDir = context.getApplicationInfo().nativeLibraryDir; // e.g. /data/app/…/lib/arm64

        // Bionic-Steam mode: env vars required by Proton's lsteamclient.dll +
        // native libsteamclient.so bridge (loader path, IPC endpoint, VDF root).
        if (container != null && container.isLaunchBionicSteam()) {
            addRealSteamEnvVars(envVars, imageFs);
            // Boot the native libsteamclient.so inside *this* (Android) process
            // so Wine-side lsteamclient.dll has something to connect to.
            bootstrapNativeSteamClient(envVars, imageFs);
        }

        // Merge any additional environment variables from external sources
        if (this.envVars != null) {
            envVars.putAll(this.envVars);
            envVars.put("GST_PLUGIN_FEATURE_RANK", gstFeatureRank(this.envVars.get("GST_PLUGIN_FEATURE_RANK")));
        }

        // Code-map capture (input for offline code caches, uploaded after exit) is decided here, after
        // every preset and container variable has been merged, so nothing can override the gate.
        envVars.remove("FEX_ENABLECODECACHINGWIP");
        fexConfig.remove("FEX_ENABLECODECACHINGWIP");
        envVars.remove("FEX_CODEMAPINDIRECTBRANCHES");
        fexConfig.remove("FEX_CODEMAPINDIRECTBRANCHES");
        envVars.remove("FEX_CODEMAPEXTENSIONS");
        fexConfig.remove("FEX_CODEMAPEXTENSIONS");
        envVars.remove("FEX_ENABLECODEMAP");
        fexConfig.remove("FEX_ENABLECODEMAP");
        boolean codeMapCapture = FexCodeMaps.captureEnabled(context, contentsManager, container);
        if (codeMapCapture) {
            (fexContainerConfig ? fexConfig : envVars).put("FEX_ENABLECODECACHINGWIP", "1");
            if (FexCodeMaps.indirectBranchesEnabled()) {
                (fexContainerConfig ? fexConfig : envVars).put("FEX_CODEMAPINDIRECTBRANCHES", "1");
            }
            int extensions = FexCodeMaps.extensionsEnabled();
            if (extensions != 0) {
                (fexContainerConfig ? fexConfig : envVars).put("FEX_CODEMAPEXTENSIONS", String.valueOf(extensions));
            }
            // Extra options from the code map server; not Config.json options the app knows, so environment only.
            for (java.util.Map.Entry<String, String> option : FexCodeMaps.captureOptions().entrySet()) {
                envVars.put(option.getKey(), option.getValue());
            }
            if (gameStart && container != null) {
                for (java.util.Map.Entry<String, String> option : RuntimeCapture.prepareLaunch(context, container).entrySet()) {
                    envVars.put(option.getKey(), option.getValue());
                }
            }
        }

        // The Steam client and launcher helpers keep code caching off but write code maps with the same options.
        if (wineInfo.isArm64EC()) {
            FEXCoreManager.writeAppConfigOverrides(context, codeMapCapture, FexCodeMaps.indirectBranchesEnabled(),
                    FexCodeMaps.extensionsEnabled());
        }

        // Through Config.json so the per-app files of the Steam client and launcher helpers override these options.
        if (fexContainerConfig && !FEXCoreManager.writeContainerConfig(container.getRootDir(), fexConfig)) {
            Log.e("BionicProgramLauncherComponent", "Could not write the FEX container config; passing it as environment variables");
            for (String name : fexConfig) {
                if (!envVars.has(name)) envVars.put(name, fexConfig.get(name));
            }
        }

        if (BuildConfig.XR_BUILD) {
            String shimPath = context.getApplicationInfo().nativeLibraryDir + "/libkgslshim.so";
            if (new File(shimPath).exists()) {
                String cur = envVars.get("LD_PRELOAD");
                envVars.put("LD_PRELOAD", cur.isEmpty() ? shimPath : shimPath + ":" + cur);
            }
        }

        if (LsfgVkManager.isSupported(container)) {
            LsfgVkManager.ensureRuntimeInstalled(environment.getContext(), container);
            LsfgVkManager.writeConfig(container);
            // A gamescope session must not load the lsfg-vk layer: its device init on this driver's
            // Turnip takes gamescope's own vkCreateDevice with it. Frame generation runs in the KMS
            // shim instead, configured through the daemon.
            if (gamescopeMode) {
                LsfgVkManager.disableLayer(container);
                // Sent again now that the DLL is in the container: the session screen's
                // push can predate the first install, and the presenter needs the path.
                if (LsfgVkManager.isArmed(container)) {
                    LsfgQuickMenuHelper.applyDrmSettings(container);
                }
            } else {
                LsfgVkManager.applyLaunchEnv(container, envVars);
                if (LsfgVkManager.isArmed(container)) {
                    final android.content.Context lsfgContext = environment.getContext();
                    new Thread(() -> LsfgVkManager.prepareNativeCache(lsfgContext, container),
                        "lsfg-native-cache").start();
                }
            }
        }

        FossilizeManager.applyLaunchEnv(context, container, envVars);
        NeuralscaleSettings.apply(
                container,
                context.getFilesDir(),
                envVars,
                context.getApplicationInfo().nativeLibraryDir,
                context);

        try {
            ContainerOverlay.applyBionicLaunchEnv(context, container, envVars);
        }
        catch (IllegalStateException e) {
            Log.e("BionicProgramLauncherComponent", e.getMessage());
            return -1;
        }

        if (gamescopeMode) {
            applyGamescopeEnv(context, envVars, rootDir);
        }

        if (LinuxFexHybrid.isEnabled(container) && !applyLinuxFexHybrid(context, imageFs, envVars)) {
            if (terminationCallback != null) terminationCallback.call(1);
            return -1;
        }

        Log.d("BionicProgramLauncherComponent", "env vars are " + EnvVarRedaction.redact(envVars));

        String emulator = container.getEmulator();

        // Construct the command without Box64 to the Wine executable
        String command = "";
        String overriddenCommand = envVars.get("GUEST_PROGRAM_LAUNCHER_COMMAND");
        if (!overriddenCommand.isEmpty()) {
            String[] parts = overriddenCommand.split(";");
            for (String part : parts)
                command += part + " ";
            command = command.trim();
        }
        else {
            command = getFinalCommand(winePath, emulator, envVars, imageFs.getBinDir(), guestExecutable, gamescopeMode);
        }

        // **Maybe remove this: Set execute permissions for box64 if necessary (Glibc/Proot artifact)
        File box64File = new File(rootDir, "/usr/bin/box64");
        if (box64File.exists()) {
            FileUtils.chmod(box64File, 0755);
        }

        return ProcessHelper.exec(command, envVars.toStringArray(), workingDir != null ? workingDir : rootDir, (status) -> {
            synchronized (lock) {
                pid = -1;
            }
            if (!environment.isWinetricksRunning()) {
                SteamService.setKeepAlive(false);
                if (terminationCallback != null)
                    terminationCallback.call(status);
            }
        });
    }

    private static String primaryDns(Context context) {
        String primaryDNS = "8.8.4.4";
        ConnectivityManager connectivityManager = (ConnectivityManager) context.getSystemService(Service.CONNECTIVITY_SERVICE);
        if (connectivityManager.getActiveNetwork() != null) {
            ArrayList<InetAddress> dnsServers = new ArrayList<>(connectivityManager.getLinkProperties(connectivityManager.getActiveNetwork()).getDnsServers());

            // Check if the dnsServers list is not empty before getting an item
            if (!dnsServers.isEmpty()) {
                InetAddress selectedDNS = dnsServers.get(0);
                for (InetAddress dnsServer : dnsServers) {
                    if (dnsServer instanceof Inet4Address) {
                        selectedDNS = dnsServer;
                        break;
                    }
                }
                primaryDNS = selectedDNS.getHostAddress();
            }
        }
        return primaryDNS;
    }

    /**
     * Adds the hybrid routing variables (see {@link LinuxFexHybrid}) to this launch's environment and
     * starts FEXServer for the x86-64 side. Returns false when a piece is missing; the launch
     * dependency checks the same pieces first and stops the launch with a message.
     */
    private boolean applyLinuxFexHybrid(Context context, ImageFs imageFs, EnvVars envVars) {
        File protonDir = new File(imageFs.getWinePath());
        LinuxFexHybrid.Layout layout = LinuxFexHybrid.layout(context.getFilesDir(), new File(context.getApplicationInfo().nativeLibraryDir), LinuxFexHybrid.wineCommit(protonDir));
        List<String> missing = LinuxFexHybrid.missing(layout, protonDir, envVars.has(ContainerOverlay.ENV_UPPER));
        if (!wineInfo.isArm64EC()) missing.add(wineInfo.identifier() + " (not an arm64ec Wine)");
        if (!missing.isEmpty()) {
            Log.e("BionicProgramLauncherComponent", "Linux FEX hybrid launch: missing " + missing);
            return false;
        }
        LinuxFexHybrid.prepare(layout, primaryDns(context));

        String x11Socket = LinuxFexHybrid.sessionX11Socket(envVars, imageFs.getRootDir().getPath());
        List<String> skipped = new ArrayList<>();
        EnvVars fexServerEnv = LinuxFexHybrid.applyLaunch(container, envVars, layout, context.getFilesDir(), protonDir, x11Socket, imageFs.wineprefix, skipped);
        if (!skipped.isEmpty()) Log.w("BionicProgramLauncherComponent", "Linux FEX hybrid: not passed (';' in a value): " + skipped);
        if (envVars.get("WINE_HYBRID_X64_EXES").isEmpty()) Log.w("BionicProgramLauncherComponent", "Linux FEX hybrid: no game directory, no process is selected");
        Log.i("BionicProgramLauncherComponent", "Linux FEX hybrid: PROTON_EAC_RUNTIME=" + envVars.get("PROTON_EAC_RUNTIME")
                + " PROTON_BATTLEYE_RUNTIME=" + envVars.get("PROTON_BATTLEYE_RUNTIME"));
        Log.i("BionicProgramLauncherComponent", "Linux FEX hybrid: x86-64 for " + envVars.get("WINE_HYBRID_X64_EXES") + " via " + envVars.get("WINE_HYBRID_X64_LOADER"));

        ProcessHelper.exec(layout.fexServer.getPath() + " -f -p 30", fexServerEnv.toStringArray(), layout.root, null);
        return true;
    }

    // Gamescope payload paths: everything is payload-relative (build-host prefixes don't exist on device).
    private void applyGamescopeEnv(Context context, EnvVars envVars, File rootDir) {
        String gsDir = context.getFilesDir().getPath() + "/gamescope";

        // Append the shim, never prepend: its opens pass straight through to syscalls, so going first would hide the base prefix's DLLs from libgnoverlay/wine.
        String preload = envVars.get("LD_PRELOAD");
        envVars.put("LD_PRELOAD", preload.isEmpty()
                ? gsDir + "/lib/libgndrm_shim.so"
                : preload + ":" + gsDir + "/lib/libgndrm_shim.so");
        String gamescopeLibPath = gsDir + "/lib";
        String libPath = envVars.get("LD_LIBRARY_PATH");
        envVars.put("LD_LIBRARY_PATH", libPath.isEmpty() ? gamescopeLibPath : gamescopeLibPath + ":" + libPath);
        boolean kopperGl = GamescopeSettings.GUEST_GL_KOPPER.equals(
                container.getExtra(GamescopeSettings.EXTRA_GUEST_GL, GamescopeSettings.GUEST_GL_DEFAULT));
        if (kopperGl && new File(gsDir, "lib/gl/libGL.so.1").exists()) {
            envVars.put("LD_LIBRARY_PATH", gsDir + "/lib/gl:" + envVars.get("LD_LIBRARY_PATH"));
            envVars.put("LIBGL_DRIVERS_PATH", gsDir + "/lib/gl/dri:" + gsDir + "/lib/dri");
            envVars.put("MESA_LOADER_DRIVER_OVERRIDE", "zink");
            envVars.put("MESA_GLX_FORCE_DIRECT", "1");
        } else {
            File legacyGl = new File(rootDir, "usr/lib/libGL.so.1");
            if (legacyGl.exists()) {
                File zinkGlDir = new File(gsDir, "tmp/zink-gl");
                zinkGlDir.mkdirs();
                FileUtils.symlink(legacyGl, new File(zinkGlDir, "libGL.so.1"));
                FileUtils.symlink(legacyGl, new File(zinkGlDir, "libGL.so"));
                envVars.put("LD_LIBRARY_PATH", zinkGlDir.getPath() + ":" + envVars.get("LD_LIBRARY_PATH"));
            }
        }
        // gamescope execvp's gamescopereaper and wlroots spawns xkbcomp.
        String path = envVars.get("PATH");
        envVars.put("PATH", path.isEmpty() ? gsDir + "/bin" : gsDir + "/bin:" + path);

        File xdgRunDir = new File(rootDir, "tmp/xdg-run");
        xdgRunDir.mkdirs();
        FileUtils.chmod(xdgRunDir, 0700);
        envVars.put("XDG_RUNTIME_DIR", xdgRunDir.getPath());
        envVars.put("GAMENATIVE_DRM_SOCKET", "gndrm");
        if (!envVars.has("GNDRM_SCANOUT_LAYOUT"))
            envVars.put("GNDRM_SCANOUT_LAYOUT", scanoutLayout(context));

        envVars.put("XKB_CONFIG_ROOT", gsDir + "/share/xkeyboard-config-2");
        envVars.put("GAMESCOPE_PNP_IDS_PATH", gsDir + "/share/hwdata/pnp.ids");
        envVars.put("__EGL_VENDOR_LIBRARY_DIRS", gsDir + "/share/glvnd/egl_vendor.d");
        envVars.put("WLR_XWAYLAND", gsDir + "/bin/Xwayland");

        // Non-Adreno (system Vulkan driver): glamor over zink stalls Xwayland, and Vulkan guests present through the shim.
        if (!new File("/dev/kgsl-3d0").exists())
            envVars.put("XWAYLAND_NO_GLAMOR", "1");

        // wlroots binds the X11 sockets here; gamescope's libX11 would resolve ":0" to a build-host dir, so it gets the socket path.
        String x11SocketDir = rootDir.getPath() + "/usr/tmp";
        new File(x11SocketDir).mkdirs();
        envVars.put("WLR_X11_SOCKET_DIR", x11SocketDir);
        envVars.put(LinuxFexHybrid.GAMESCOPE_X11_DISPLAY, x11SocketDir + "/.X11-unix/X0");

        File sessionIcd = new File(context.getFilesDir(), "gamescope/share/vulkan/icd.d/adrenotools_gamescope.aarch64.json");
        envVars.put("VK_ICD_FILENAMES", sessionIcd.getAbsolutePath());

        if (container != null && container.getGraphicsDriver() != null)
            envVars.put("GNDRM_DRIVER_TYPE", container.getGraphicsDriver());

        // Same source as gamescope's -W/-H and the daemon's mode; the panel is the fallback when the resolution is unreadable.
        int[] scanoutOutput = GamescopeSettings.scanoutSize(container);
        if (scanoutOutput == null)
            scanoutOutput = displaySize();
        if (scanoutOutput == null)
            scanoutOutput = gamescopeNestedSize();
        if (scanoutOutput != null)
            envVars.put("GNDRM_SCANOUT", scanoutOutput[0] + "x" + scanoutOutput[1]);

        // The nested (-w/-h) geometry, seeded the same way: Xwayland's first window-sized allocations
        // reach the daemon as a bare length, and without this it learns that size only from a later
        // commit, so those early buffers stay kernel-owned and get copied in.
        int[] nested = gamescopeNestedSize();
        if (nested != null)
            envVars.put("GNDRM_SCANOUT_NESTED", nested[0] + "x" + nested[1]);

        Log.i("BionicProgramLauncherComponent", "Gamescope display server active; bin="
                + new File(gsDir, "bin/gamescope").exists() + " shim="
                + new File(gsDir, "lib/libgndrm_shim.so").exists() + " xwayland="
                + new File(gsDir, "bin/Xwayland").exists() + " xdg=" + xdgRunDir.getPath());
    }

    private static String scanoutLayout(Context context) {
        try {
            return GameNativeDrm.nativeScanoutLayout();
        } catch (LinkageError e) {
            return "bgra";
        }
    }

    /** Mirrors XServerScreen.resolveGamescopeMode; a session override (setGamescopeModeOverride) wins to force X11 for the open-container session (the setup/pre-install session has no separate arm and follows the game arm). */
    private boolean isGamescopeMode() {
        if (gamescopeModeOverride != null) return gamescopeModeOverride;
        if (container == null || LinuxFexHybrid.isEnabled(container)) return false;
        return Container.DISPLAY_SERVER_GAMESCOPE.equalsIgnoreCase(container.getDisplayServer());
    }

    /** null = decide from the container/profile (see isGamescopeMode). */
    private Boolean gamescopeModeOverride = null;

    public void setGamescopeModeOverride(Boolean override) {
        gamescopeModeOverride = override;
    }

    /** @param isGamescope true only for the guest launch; shell commands (e.g. wineserver -k) run with a different env and would fail to load the gamescope binary. */
    @NonNull
    private String getFinalCommand(String winePath, String emulator, EnvVars envVars, File binDir, String guestExecutable, boolean isGamescope) {
        String command;
        if (wineInfo.isArm64EC()) {
            command = winePath + "/" + guestExecutable;
            if (emulator.toLowerCase().equals("fexcore"))
                envVars.put("HODLL", "libwow64fex.dll");
            else if (Cross86.isSelected(emulator))
                envVars.put("HODLL", Cross86.WOW64_DLL);
            else
                envVars.put("HODLL", "wowbox64.dll");
        }
        else
            command = binDir + "/box64 " + guestExecutable;

        if (isGamescope) {
            // -W/-H = output (Surface/mode) size, not the game size; --expose-wayland keeps gamescope's socket for KMS; XWayland (count 1) serves wine's X11.
            command = wrapWithGamescope(command);
        }

        return command;
    }

    /** Prefix {@code command} with the gamescope wrapper used for guest launches. */
    private String wrapWithGamescope(String command) {
        String gamescope = environment.getContext().getFilesDir().getPath() + "/gamescope/bin/gamescope";
        linkReshadeShaders();
        // HDR output is asked for only when the container asks AND the panel reports HDR types.
        Display.HdrCapabilities hdrCaps = PluviaApp.getDisplayHdrCapabilities();
        final boolean hdr = isHdrSession(hdrCaps);
        setGndrmHdrEnv(hdr, hdrCaps);
        // No --hdr-itm-enabled: inverse tone mapping is for SDR input and forces full composition on every
        // frame.
        // The effect the QuickMenu last chose is applied here too, so a relaunch keeps it. A path the
        // manifest no longer lists is dropped rather than handed to gamescope as a missing file.
        String reshade = container != null ? container.getExtra(GamescopeSettings.EXTRA_RESHADE, "") : "";
        if (!reshade.isEmpty() && !manifestShaders(environment.getContext()).contains(reshade)) reshade = "";
        return gamescope + " --backend drm --expose-wayland"
                + (hdr ? " --hdr-enabled" : "")
                + (reshade.isEmpty() ? "" : " --reshade-effect " + reshade)
                + GamescopeSettings.scalerArg(container)
                + gamescopeModeGeometry() + " -- " + command;
    }

    /** The effect paths `all_shaders.json` lists, as staged in `<files>/reshade`. */
    private static java.util.Set<String> manifestShaders(Context context) {
        java.util.Set<String> paths = new java.util.HashSet<>();
        try {
            java.io.File manifest = new java.io.File(context.getFilesDir(), "reshade/all_shaders.json");
            org.json.JSONArray entries = new org.json.JSONArray(FileUtils.readString(manifest));
            for (int i = 0; i < entries.length(); i++) {
                org.json.JSONObject entry = entries.optJSONObject(i);
                if (entry == null) continue;
                String path = entry.optString("path");
                if (!path.isEmpty()) paths.add(path);
            }
        }
        catch (Exception e) {
            Log.w("BionicProgramLauncher", "ReShade manifest unreadable: " + e.getMessage());
        }
        return paths;
    }

    /**
     * Copy each pack under `assets/reshade` to `<files>/reshade/Shaders/<pack>` and the manifest to
     * the root, the layout gamescope resolves an effect path against. The staged copy is rebuilt every
     * launch so it cannot drift from the APK.
     */
    private static void stageReshadeShaders(Context context, File root) {
        // The APK is the source of truth: a shader removed from it must disappear on device too.
        if (root.exists()) FileUtils.delete(root);
        root.mkdirs();
        try {
            String[] entries = context.getAssets().list("reshade");
            if (entries == null) return;
            for (String entry : entries) {
                // copy() appends the asset's own name only when the destination is a directory
                // already, so each destination is built rather than left to it.
                if (FileUtils.isDirectory(context, "reshade/" + entry))
                    FileUtils.copy(context, "reshade/" + entry, new File(new File(root, "Shaders"), entry));
                else FileUtils.copy(context, "reshade/" + entry, new File(root, entry));
            }
        }
        catch (java.io.IOException e) {
            Log.w("BionicProgramLauncher", "ReShade staging failed: " + e.getMessage());
        }
    }

    /**
     * Stage the bundled ReShade shaders and point the container home at them. gamescope resolves an
     * effect name against `$HOME/.local/share/gamescope/reshade/Shaders`, and `$HOME` is the shared
     * `home/xuser` link, so the shaders are copied out of the APK once per launch and only the link
     * varies by container.
     */
    private void linkReshadeShaders() {
        Context context = environment.getContext();
        File shaders = new File(context.getFilesDir(), "reshade");
        stageReshadeShaders(context, shaders);
        File target = new File(new File(context.getFilesDir(), "imagefs/home/xuser"), ".local/share/gamescope/reshade");
        try {
            File parent = target.getParentFile();
            if (parent != null) parent.mkdirs();
            if (java.nio.file.Files.isSymbolicLink(target.toPath()) || target.isFile())
                target.delete();
            else if (target.isDirectory())
                com.winlator.core.FileUtils.delete(target);
            com.winlator.core.FileUtils.symlink(shaders.getAbsolutePath(), target.getPath());
            Log.i("BionicProgramLauncher", "ReShade shaders linked from " + shaders);
        }
        catch (Exception e) {
            Log.w("BionicProgramLauncher", "ReShade shader link failed: " + e.getMessage());
        }
    }

    /** HDR output is ours to ask for only when the container asks AND the panel reports HDR types. */
    private boolean isHdrSession() {
        return container != null && container.isHdrEnabled() && PluviaApp.getDisplayHdrCapabilities() != null;
    }

    /** Same test, against a capability read the caller already has. */
    private boolean isHdrSession(Display.HdrCapabilities hdrCaps) {
        return container != null && container.isHdrEnabled() && hdrCaps != null;
    }

    /** Set the daemon's HDR-output intent and the panel luminances in this process's environment. */
    private static void setGndrmHdrEnv(boolean hdr, Display.HdrCapabilities caps) {
        try {
            Os.setenv("GNDRM_HDR", hdr ? "1" : "0", true);
            if (hdr && caps != null) {
                Os.setenv("GNDRM_HDR_MAX_NITS", Float.toString(caps.getDesiredMaxLuminance()), true);
                Os.setenv("GNDRM_HDR_FALL_NITS", Float.toString(caps.getDesiredMaxAverageLuminance()), true);
                Os.setenv("GNDRM_HDR_MIN_NITS", Float.toString(caps.getDesiredMinLuminance()), true);
            }
        }
        catch (Exception ignored) {
            // The daemon reads the variable defensively; a failure leaves SDR output.
        }
    }

    /** " -W <w> -H <h> -w <w> -h <h>": -W/-H from the container's output resolution (the container screen size when Off, the panel when Device's), -w/-h from the container screen size; either pair omitted if unknown. */
    private String gamescopeModeGeometry() {
        int[] containerSize = gamescopeNestedSize();
        StringBuilder args = new StringBuilder(GamescopeSettings.outputGeometryArg(container));
        if (containerSize != null) args.append(" -w ").append(containerSize[0]).append(" -h ").append(containerSize[1]);
        return args.toString();
    }

    /** The container's screen size — the nested (-w/-h) geometry of a gamescope session — or null if unreadable. */
    private int[] gamescopeNestedSize() {
        return AppUtils.parseScreenSize(container != null ? container.getScreenSize() : null);
    }

    /** The panel's real pixel size, or null if unreadable; only the shim seed's last-resort fallback. */
    private static int[] displaySize() {
        int[] nativeSize = AppUtils.parseScreenSize(PluviaApp.getNativeDisplaySize());
        if (nativeSize != null) return nativeSize;
        return AppUtils.parseScreenSize(PluviaApp.getDefaultScreenSize());
    }

    private void extractBox64Files() {
        ImageFs imageFs = environment.getImageFs();
        Context context = environment.getContext();
        String box64Version = container.getBox64Version();

        Log.i("Extraction", "Extracting required box64 version: " + box64Version);
        File rootDir = imageFs.getRootDir();

        // No more version check, just extract directly.
        ContentProfile profile = contentsManager.getProfileByEntryName("box64-" + box64Version);
        if (profile != null) {
            contentsManager.applyContent(profile);
        } else {
            TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, context.getAssets(), "box86_64/box64-" + box64Version + "-bionic.tzst", rootDir);
        }

        // Update the metadata so the container knows which version is installed.
        container.putExtra("box64Version", box64Version);
        container.saveData();

        // Set execute permissions.
        File box64File = new File(rootDir, "usr/bin/box64");
        if (box64File.exists()) {
            FileUtils.chmod(box64File, 0755);
        }
    }

    private void extractEmulatorsDlls() {
        Context context = environment.getContext();
        File rootDir = environment.getImageFs().getRootDir();
        File system32dir = new File(rootDir + "/home/xuser/.wine/drive_c/windows/system32");
        boolean containerDataChanged = false;

        ImageFs imageFs = ImageFs.find(context);

        String wowbox64Version = container.getBox64Version();
        String fexcoreVersion = container.getFEXCoreVersion();

        Log.d("Extraction", "box64Version in use: " + wowbox64Version);
        Log.d("Extraction", "fexcoreVersion in use: " + fexcoreVersion);

        ContentProfile wowboxprofile = contentsManager.getProfileByEntryName("wowbox64-" + wowbox64Version);
        if (wowboxprofile != null) {
            contentsManager.applyContent(wowboxprofile);
        } else {
            Log.d("Extraction", "Extracting box64Version: " + wowbox64Version);
            SharedComponents.extractAndLink(environment.getContext(), "wowbox64-" + wowbox64Version, TarCompressorUtils.Type.ZSTD, "wowbox64/wowbox64-" + wowbox64Version + ".tzst", system32dir, null);
        }
        container.putExtra("box64Version", wowbox64Version);
        containerDataChanged = true;

        ContentProfile fexprofile = contentsManager.getProfileByEntryName("fexcore-" + fexcoreVersion);
        if (fexprofile != null) {
            contentsManager.applyContent(fexprofile);
        } else {
            Log.d("Extraction", "Extracting fexcoreVersion: " + fexcoreVersion);
            SharedComponents.extractAndLink(environment.getContext(), "fexcore-" + fexcoreVersion, TarCompressorUtils.Type.ZSTD, "fexcore/fexcore-" + fexcoreVersion + ".tzst", system32dir, null);
        }
        container.putExtra("fexcoreVersion", fexcoreVersion);

        // Only reached for an arm64ec Wine; cross86 covers both the WoW64 (HODLL) and arm64ec sides.
        if (Cross86.isSelected(container.getEmulator())) {
            Log.d("Extraction", "Installing cross86 " + Cross86.VERSION);
            Cross86.install(context, system32dir);
        }
        Cross86.applyArm64ecModule(context, container);

        containerDataChanged = true;
        if (containerDataChanged) container.saveData();
    }

    private void addBox64EnvVars(EnvVars envVars, boolean enableLogs) {
        Context context = environment.getContext();
        ImageFs imageFs = ImageFs.find(context);
        envVars.put("BOX64_NOBANNER", ProcessHelper.PRINT_DEBUG && enableLogs ? "0" : "1");
        envVars.put("BOX64_DYNAREC", "1");

        if (enableLogs) {
            envVars.put("BOX64_LOG", "1");
            envVars.put("BOX64_DYNAREC_MISSING", "1");
        }

        envVars.putAll(Box86_64PresetManager.getEnvVars("box64", environment.getContext(), box64Preset));
        envVars.put("BOX64_X11GLX", "1");
        File box64RCFile = new File(imageFs.getRootDir(), "/etc/config.box64rc");
        envVars.put("BOX64_RCFILE", box64RCFile.getPath());
    }

    /**
     * Sets env vars required when launching with the real Steam client
     * (Proton's steam.exe + lsteamclient.dll talking to the native libsteamclient.so).
     *
     * Three groups:
     *   A. WINESTEAMCLIENTPATH{,64} — where lsteamclient.dll dlopens the native bridge.
     *   B. _STEAM_SETENV_MANAGER + friends — bootstrap-gate handshake checked by
     *      libsteamclient.so's init_process_env_manager_from_dll, plus the IPC endpoint
     *      overrides resolved in its endpoint string parser.
     *   C. SteamPath / SteamUser / SteamClientLaunch — Wine-side identity expected by
     *      steam_helper (steam.exe) and Steamworks games inside the prefix.
     *
     * STEAM_BASE_FOLDER points the native .so at the Linux-side directory that mirrors
     * the Windows `C:\Program Files (x86)\Steam` install, so its `<base>/config/config.vdf`
     * read lands on the file SteamTokenLogin.phase1SteamConfig() writes.
     */
    private void addRealSteamEnvVars(EnvVars envVars, ImageFs imageFs) {
        String steamRootLinux = imageFs.wineprefix + "/drive_c/Program Files (x86)/Steam";
        String breakpadDir = imageFs.getRootDir().getPath() + "/usr/tmp/breakpad";
        new File(breakpadDir).mkdirs();

        // A. lsteamclient.dll loader paths -> native Linux client/bridge .so
        envVars.put("WINESTEAMCLIENTPATH64", steamRootLinux + "/linux64/steamclient.so");
        envVars.put("WINESTEAMCLIENTPATH",   steamRootLinux + "/linux32/steamclient.so");

        // B. libsteamclient.so bootstrap-gate handshake (all required together)
        envVars.put("_STEAM_SETENV_MANAGER", "1");
        envVars.put("BREAKPAD_DUMP_LOCATION", breakpadDir);
        envVars.put("STEAM_BASE_FOLDER", steamRootLinux);
        envVars.put("ENABLE_VK_LAYER_VALVE_steam_overlay_1", "0");
        // ISteamUtils::IsOverlayEnabled() is not engine state -- it resolves in-process to
        // `getenv("SteamOS") ? true : dlsym(RTLD_DEFAULT, "IsOverlayEnabled")`. No overlay
        // module is loaded here (the bionic asset set ships none), so without this it returns
        // false and games that gate their invite/host UI on it refuse to open it.
        envVars.put("SteamOS", "1");
        envVars.put("STEAMVIDEOTOKEN", "1");

        // IPC endpoints; override defaults if the MCP-hosted .so listens elsewhere
        envVars.put("Steam3Master",       "127.0.0.1:57343");
        envVars.put("SteamClientService", "127.0.0.1:57344");

        // C. Wine-side Steam identity for steam_helper / games
        String username = app.gamenative.PrefManager.INSTANCE.getUsername();
        if (username != null && !username.isEmpty()) {
            envVars.put("SteamUser", username);
            // Mirrors what the real Steam client publishes; some Steamworks
            // games (and steam_helper itself) read SteamAppUser as a fallback.
            envVars.put("SteamAppUser", username);
        }
        envVars.put("SteamClientLaunch", "1");
        envVars.put("SteamEnv", "1");
        envVars.put("SteamPath", "C:\\Program Files (x86)\\Steam");
        envVars.put("ValvePlatformMutex", "c:\\Program Files (x86)\\Steam/");

        long steamId64 = app.gamenative.PrefManager.INSTANCE.getSteamUserSteamId64();
        if (steamId64 != 0L) {
            envVars.put("STEAMID", Long.toString(steamId64));
        }

        // Override the SteamGameId=0 set above with the actual Steam appid for
        // this container, and publish the matching SteamAppId. Steamworks games
        // (and the steam.exe / steam_helper handshake) require both to be set
        // to the running game's appid for the IPC bridge to attach correctly.
        if (steamAppId != null && !steamAppId.isEmpty()) {
            envVars.put("SteamGameId", steamAppId);
            envVars.put("SteamAppId", steamAppId);
        }
    }

    /**
     * Loads libsteamclient.so into the Android process (via JNI -> dlopen) and
     * brings it up to a connected SteamClient + pipe + global-user state, so
     * Proton's lsteamclient.dll inside the Wine subprocess we launch next has
     * a live IPC peer.
     *
     * HOME handling: the native init calls setenv("HOME", ...) on the Android
     * process. The Wine subprocess we spawn afterwards is invoked with an
     * explicit envp via ProcessHelper.exec(...), which already contains the
     * project's own HOME (imageFs.home_path) — so the value we set here does
     * NOT leak into Wine.
     */
    private void bootstrapNativeSteamClient(EnvVars envVars, ImageFs imageFs) {
        // HOME for libsteamclient.so points at the parent of `Steam/`; the .so
        // resolves <HOME>/Steam/config/config.vdf etc. relative to it.
        String nativeHome = imageFs.wineprefix + "/drive_c/Program Files (x86)";
        // The Android-Steam build of libsteamclient.so ships inside our imagefs
        // (e.g. /data/data/app.gamenative/files/imagefs/usr/lib/libsteamclient.so).
        String libPath = new File(imageFs.getLibDir(), "libsteamclient.so").getAbsolutePath();

        File libFile = new File(libPath);
        if (!libFile.exists()) {
            Log.w("BionicProgramLauncherComponent",
                  "libsteamclient.so not found at " + libPath + "; skipping native bootstrap");
            return;
        }

        java.util.HashMap<String, String> extra = new java.util.HashMap<>();
        // bootstrap-gate handshake vars libsteamclient.so checks during init
        String[] passthrough = new String[] {
                "_STEAM_SETENV_MANAGER",
                "BREAKPAD_DUMP_LOCATION",
                "STEAM_BASE_FOLDER",
                "ENABLE_VK_LAYER_VALVE_steam_overlay_1",
                "STEAMVIDEOTOKEN",
                "SteamUser",
                "SteamOS",
        };
        for (String key : passthrough) {
            String val = envVars.get(key);
            if (val != null && !val.isEmpty()) {
                extra.put(key, val);
            }
        }

        // Credentials for the explicit refresh-token logon path inside the .so.
        // PrefManager.username is the Steam account login name; refreshToken is
        // the JWT-style token Steam issued during our app login; steamUserSteamId64
        // is the 64-bit SteamID. If any are missing we fall back to whatever
        // cached auto-logon libsteamclient.so can do on its own.
        String accountName  = app.gamenative.PrefManager.INSTANCE.getUsername();
        String refreshToken = app.gamenative.PrefManager.INSTANCE.getRefreshToken();
        long   steamId64    = app.gamenative.PrefManager.INSTANCE.getSteamUserSteamId64();

        try {
            int rc = app.gamenative.SteamBootstrap.INSTANCE.start(
                    environment.getContext(),
                    libPath,
                    nativeHome,
                    envVars.get("Steam3Master"),
                    envVars.get("SteamClientService"),
                    extra,
                    accountName,
                    refreshToken,
                    steamId64);
            Log.i("BionicProgramLauncherComponent", "SteamBootstrap.start rc=" + rc);

            // Once the engine is logged on, kick PICS + encrypted-ticket
            // pre-warm for the app we're about to launch. The Wine-side
            // lsteamclient.dll has no path to drive these itself before the
            // game asks for an ownership ticket, so without this the launch
            // typically stalls at "Validating Subscriptions". Best-effort:
            // skipped silently if rc != 0 or steamAppId isn't a valid AppID.
            if (rc == 0 && steamAppId != null && !steamAppId.isEmpty()) {
                try {
                    int appIdInt = Integer.parseInt(steamAppId);
                    Log.i("BionicProgramLauncherComponent",
                          "SteamBootstrap.prepareApp(" + appIdInt + ")");
                    app.gamenative.SteamBootstrap.INSTANCE.prepareApp(appIdInt);
                } catch (NumberFormatException nfe) {
                    Log.w("BionicProgramLauncherComponent",
                          "steamAppId=" + steamAppId + " is not numeric; "
                          + "skipping SteamBootstrap.prepareApp");
                }
            }
        } catch (Throwable t) {
            Log.e("BionicProgramLauncherComponent", "SteamBootstrap.start threw", t);
        }
    }

    public String execShellCommand(String command) {
        return execShellCommand(command, true);
    }

    public String execShellCommand(String command, boolean includeStderr) {
        return execShellCommand(command, includeStderr, null, null);
    }

    public String execShellCommand(String command, boolean includeStderr, EnvVars extraEnv, String[] unsetEnv) {
        return execShellCommand(command, includeStderr, extraEnv, unsetEnv, null);
    }

    public String execShellCommand(String command, boolean includeStderr, EnvVars extraEnv, String[] unsetEnv, Callback<String> onLine) {
        Context context = environment.getContext();
        ImageFs imageFs = ImageFs.find(context);
        EnvVars envVars = buildShellEnvVars(extraEnv, unsetEnv);
        if (envVars == null) return "";
        String winePath = imageFs.getWinePath() + "/bin";
        String emulator = container.getEmulator();

        // Never gamescope-wrap shell commands (wineserver -k, winetricks, ...): they run wine directly with this method's env.
        String finalCommand = getFinalCommand(winePath, emulator, envVars, imageFs.getBinDir(), command, false);

        File box64File = new File(imageFs.getRootDir(), "/usr/bin/box64");
        if (box64File.exists()) {
            FileUtils.chmod(box64File, 0755);
        }

        Log.d("BionicProgramLauncherComponent", "Shell command is " + finalCommand);
        return ProcessHelper.execWithOutput(finalCommand, envVars.toStringArray(),
                workingDir != null ? workingDir : imageFs.getRootDir(), includeStderr, -1, onLine);
    }

    public EnvVars buildShellEnvVars(EnvVars extraEnv, String[] unsetEnv) {
        Context context = environment.getContext();
        ImageFs imageFs = ImageFs.find(context);
        File rootDir = imageFs.getRootDir();
        EnvVars envVars = new EnvVars();
        addBox64EnvVars(envVars, false);

        envVars.put("HOME", imageFs.home_path);
        envVars.put("USER", ImageFs.USER);
        envVars.put("TMPDIR", imageFs.getRootDir().getPath() + "/tmp");
        envVars.put("DISPLAY", ":0");

        String winePath = imageFs.getWinePath() + "/bin";

        Log.d("BionicProgramLauncherComponent", "WinePath is " + winePath);

        envVars.put("PATH", winePath + ":" + rootDir.getPath() + "/usr/bin");
        if (BuildConfig.MODERN_ANDROID) envVars.put("REDIRECT_EXEC__PROC_SELF_EXE", winePath + "/wine");

        String ldLibraryPath = rootDir.getPath() + "/usr/lib" + ":" + "/system/lib64";
        if (BuildConfig.MODERN_ANDROID) ldLibraryPath += ":" + imageFs.getWinePath() + "/lib";
        envVars.put("LD_LIBRARY_PATH", ldLibraryPath);
        envVars.put("ANDROID_SYSVSHM_SERVER", rootDir.getPath() + UnixSocketConfig.SYSVSHM_SERVER_PATH);
        envVars.put("WINE_NO_DUPLICATE_EXPLORER", "1");
        envVars.put("PREFIX", rootDir.getPath() + "/usr");
        envVars.put("WINE_DISABLE_FULLSCREEN_HACK", "1");
        envVars.put("SteamGameId", "0");

        String ld_preload = "";
        String sysvPath = imageFs.getLibDir() + "/libandroid-sysvshm.so";
        String replacePath = resolveLibredirectPreload(imageFs);

        if (new File(sysvPath).exists()) ld_preload += sysvPath;

        if (replacePath != null) ld_preload += ":" + replacePath;

        envVars.put("LD_PRELOAD", ld_preload);

        if (this.envVars != null) envVars.putAll(this.envVars);
        try {
            ContainerOverlay.applyBionicLaunchEnv(context, container, envVars);
        }
        catch (IllegalStateException e) {
            Log.e("BionicProgramLauncherComponent", e.getMessage());
            return null;
        }
        if (extraEnv != null) envVars.putAll(extraEnv);
        if (unsetEnv != null) for (String name : unsetEnv) envVars.remove(name);
        return envVars;
    }

    public void restartWineServer() {
        ProcessHelper.terminateAllWineProcesses();
        pid = execGuestProgram();
        Log.d("BionicProgramLauncherComponent", "Wine restarted successfully");

    }
}
