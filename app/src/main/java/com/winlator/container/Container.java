package com.winlator.container;

import app.gamenative.data.GameSource;
import android.os.Environment;
import android.util.Log;

import com.winlator.box86_64.Box86_64Preset;
import com.winlator.core.DefaultVersion;
import com.winlator.core.FileUtils;
import com.winlator.core.KeyValueSet;
import com.winlator.core.WineInfo;
import com.winlator.core.WineThemeManager;
import com.winlator.fexcore.FEXCorePreset;
import com.winlator.inputcontrols.OnScreenControlsVisibility;
import com.winlator.winhandler.WinHandler;
import com.winlator.xenvironment.ImageFs;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

public class Container {
    public enum XrControllerMapping {
        BUTTON_A, BUTTON_B, BUTTON_X, BUTTON_Y, BUTTON_GRIP, BUTTON_TRIGGER,
        THUMBSTICK_UP, THUMBSTICK_DOWN, THUMBSTICK_LEFT, THUMBSTICK_RIGHT
    }

    // External display modes
    public static final String EXTERNAL_DISPLAY_MODE_OFF = "off";
    public static final String EXTERNAL_DISPLAY_MODE_TOUCHPAD = "touchpad";
    public static final String EXTERNAL_DISPLAY_MODE_KEYBOARD = "keyboard";
    public static final String EXTERNAL_DISPLAY_MODE_HYBRID = "hybrid";
    public static final String DEFAULT_EXTERNAL_DISPLAY_MODE = EXTERNAL_DISPLAY_MODE_OFF;

    public static final String DEFAULT_ENV_VARS = "WRAPPER_MAX_IMAGE_COUNT=0 ZINK_DESCRIPTORS=lazy ZINK_DEBUG=compact MESA_SHADER_CACHE_DISABLE=false MESA_SHADER_CACHE_MAX_SIZE=512MB mesa_glthread=true WINEESYNC=1 MESA_VK_WSI_PRESENT_MODE=mailbox TU_DEBUG=noconform PULSE_LATENCY_MSEC=144";
    public static final String DEFAULT_SCREEN_SIZE_16_9 = "1280x720";
    public static final String DEFAULT_SCREEN_SIZE_16_10 = "1280x800";
    public static final String DEFAULT_SCREEN_SIZE_4_3 = "1280x960";
    public static final String DEFAULT_GRAPHICS_DRIVER = DefaultVersion.DEFAULT_GRAPHICS_DRIVER;
    public static final String DEFAULT_AUDIO_DRIVER = "pulseaudio";
    public static final String AUDIO_DRIVER_GNAUDIO = "gnaudio";
    public static final String DEFAULT_EMULATOR = "FEXCore";
    public static final String DEFAULT_DXWRAPPER = "dxvk";
    public static final String DEFAULT_DISPLAY_RENDERER = "vulkan";
    public static final String DISPLAY_SERVER_X11 = "x11";
    public static final String DISPLAY_SERVER_GAMESCOPE = "gamescope";
    /** libgamenative_drm.so imports memfd_create, which bionic only exports from API 30 (Android 11); it does not load on Android 10. */
    public static final int GAMESCOPE_MIN_SDK = 30;
    public static final String DEFAULT_DDRAWRAPPER = "none";
    public static final String DEFAULT_DXWRAPPERCONFIG = "version=" + DefaultVersion.DXVK + ",framerate=0,maxDeviceMemory=0,async=" + DefaultVersion.ASYNC + ",asyncCache=" + DefaultVersion.ASYNC_CACHE + ",vkd3dVersion=" + DefaultVersion.VKD3D + ",vkd3dLevel=12_1" + ",ddrawrapper=" + Container.DEFAULT_DDRAWRAPPER + ",csmt=3" + ",gpuName=NVIDIA GeForce GTX 480" + ",videoMemorySize=2048" + ",strict_shader_math=1" + ",OffscreenRenderingMode=fbo" + ",renderer=gl";;
    public static final String DEFAULT_GRAPHICSDRIVERCONFIG = "vulkanVersion=1.3" + ",version=" + DefaultVersion.WRAPPER + ",blacklistedExtensions=" + ",maxDeviceMemory=0" + ",presentMode=mailbox" + ",syncFrame=0" + ",disablePresentWait=0" + ",resourceType=auto" + ",bcnEmulation=auto" + ",bcnEmulationType=compute" + ",bcnEmulationCache=1" + ",gpuName=Device";
    public static final String DEFAULT_WINCOMPONENTS = "direct3d=1,directsound=1,directinput8=0,directinput=0,directmusic=0,directshow=0,directplay=0,vcrun2010=1,wmdecoder=1,opengl=0";
    /**
     * Wincomponents outside DEFAULT_WINCOMPONENTS that redist detection adds to a container: the
     * vcrun families of RedistInstallerExtractor.FAMILY_MAJOR_VERSIONS, PhysXLayout.COMPONENT and
     * the DirectX xaudio of SteamRedistDepots. Loading keeps them with their stored value.
     */
    public static final Set<String> REDIST_WINCOMPONENTS = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
            "vcrun2005", "vcrun2008", "vcrun2012", "vcrun2013", "vcrun2022", "xaudio", "physx")));
    public static final String FALLBACK_WINCOMPONENTS = "direct3d=1,directsound=1,directinput8=0,directinput=0,directmusic=1,directshow=1,directplay=1,vcrun2010=1,wmdecoder=1,opengl=0";
    public static final String[] MEDIACONV_ENV_VARS = {
            "MEDIACONV_AUDIO_DUMP_FILE=/data/data/app.gamenative/files/imagefs/home/xuser/audio.dmp",
            "MEDIACONV_VIDEO_DUMP_FILE=/data/data/app.gamenative/files/imagefs/home/xuser/video.dmp",
            "MEDIACONV_VIDEO_TRANSCODED_FILE=/data/data/app.gamenative/files/imagefs/home/xuser/transcoded.mkv",
            "MEDIACONV_AUDIO_TRANSCODED_FILE=/data/data/app.gamenative/files/imagefs/home/xuser/transcoded.wav",
            "MEDIACONV_BLANK_AUDIO_FILE=/data/data/app.gamenative/files/imagefs/home/xuser/blank.wav",
            "MEDIACONV_BLANK_VIDEO_FILE=/data/data/app.gamenative/files/imagefs/home/xuser/blank.mkv",
    };
    public static final String DEFAULT_DRIVES = "D:"+Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)+"E:/data/data/app.gamenative/storage";
    public static final String DEFAULT_VARIANT = DefaultVersion.VARIANT;
    public static final String DEFAULT_WINE_VERSION = DefaultVersion.WINE_VERSION;
    public static final byte STARTUP_SELECTION_NORMAL = 0;
    public static final byte STARTUP_SELECTION_ESSENTIAL = 1;
    public static final byte STARTUP_SELECTION_AGGRESSIVE = 2;

    // Process suspend policy for runtime behavior while in-game.
    public static final String SUSPEND_POLICY_AUTO = "auto";
    public static final String SUSPEND_POLICY_NEVER = "never";
    public static final String SUSPEND_POLICY_MANUAL = "manual";

    public static final String STEAM_TYPE_NORMAL = "normal";
    public static final String STEAM_TYPE_LIGHT = "light";
    public static final String STEAM_TYPE_ULTRALIGHT = "ultralight";
    public static final String STEAM_TYPE_HEADLESS = "headless";

    public static final String RUNTIME_WINE = "wine";
    public static final String RUNTIME_WEBVIEW = "webview";

    public static final String GLIBC = "glibc";
    public static final String BIONIC = "bionic";
    // variant=html5 ⇔ runtime=webview, enforced in setContainerVariant + setRuntime.
    public static final String CONTAINER_VARIANT_HTML5 = "html5";
    public static final byte MAX_DRIVE_LETTERS = 8;
    public final String id;
    private String name;
    private String screenSize = DEFAULT_SCREEN_SIZE_16_9;
    private String envVars = DEFAULT_ENV_VARS;
    private String graphicsDriver = DEFAULT_GRAPHICS_DRIVER;
    private String dxwrapper = DEFAULT_DXWRAPPER;
    private String dxwrapperConfig = DEFAULT_DXWRAPPERCONFIG;
    private String graphicsDriverConfig = DEFAULT_GRAPHICSDRIVERCONFIG;
    private String rendererPresentMode = "fifo";
    private String displayRenderer = Container.DEFAULT_DISPLAY_RENDERER;
    private String displayServer = DefaultVersion.DISPLAY_SERVER;
    private int xrRefreshRate = 72;
    private int xrRenderScale = 100;
    private boolean sfCompatMode = true;
    private String wincomponents = DEFAULT_WINCOMPONENTS;
    private String audioDriver = DEFAULT_AUDIO_DRIVER;
    private boolean pulseaudioLowLatency = false;
    private boolean gnaudioLowLatency = false;
    /** Exposes the Android microphone to Wine/Proton as a capture device. Opt-in, off by default. */
    private boolean micEnabled = false;
    private String drives = DEFAULT_DRIVES;
    private String wineVersion = WineInfo.MAIN_WINE_VERSION.identifier();
    private boolean showFPS;
    private boolean launchImmersiveMode = app.gamenative.BuildConfig.XR_BUILD;
    private boolean launchRealSteam;
    private boolean launchBionicSteam;
    private static final String ANTICHEAT_ACCEPTED_EXTRA = "anticheatAccepted";
    private boolean enableAnticheat;
    private boolean anticheatUserSet;
    private boolean allowSteamUpdates;
    private boolean wow64Mode = true;
    private boolean needsUnpacking = true;
    private byte startupSelection = STARTUP_SELECTION_AGGRESSIVE;
    private String cpuList;
    private String cpuListWoW64;
    private String desktopTheme = WineThemeManager.DEFAULT_DESKTOP_THEME;
    private String box86Version = DefaultVersion.BOX86;
    private String box64Version = DefaultVersion.BOX64;
    private String box86Preset = Box86_64Preset.PERFORMANCE;
    private String box64Preset = Box86_64Preset.PERFORMANCE;
    private String fexcoreVersion = DefaultVersion.FEXCORE;
    private String fexcorePreset = FEXCorePreset.INTERMEDIATE;
    private String emulator = DEFAULT_EMULATOR;
    private File rootDir;
    private String installPath = "";
    private JSONObject extraData;
    private JSONObject sessionMetadata;
    private String configSource = "";
    private int rcfileId = 0;
    private String midiSoundFont = "";
    private int inputType = WinHandler.PreferredInputApi.BOTH.ordinal();
    private String lc_all = "en_US.utf8";
    private int primaryController = 1;
    private String controllerMapping = new String(new char[XrControllerMapping.values().length]);

    private String graphicsDriverVersion = "25.1.0"; // Default version or fallback

    private String execArgs = ""; // Default exec arguments
    private String executablePath = ""; // Executable path for container
    private boolean sdlControllerAPI;
    private boolean fasterExternalLoading;
    private boolean disableEpicOverlay;

    // Preferred game language for Goldberg force_language.txt
    private String language = "english";

    private ContainerManager containerManager;

    private byte dinputMapperType = 1;  // 1=standard, 2=XInput mapper
    // Disable external mouse input
    private boolean disableMouseInput = false;
    private OnScreenControlsVisibility onScreenControlsVisibility = OnScreenControlsVisibility.AUTOMATIC;
    // Touchscreen mode (defaults on for XR builds)
    private boolean touchscreenMode = app.gamenative.BuildConfig.XR_BUILD;
    // Shooter mode
    private boolean shooterMode = true;
    // Open the keyboard when a game under headless Steam asks for text
    private boolean openKeyboardOnGameRequest = true;
    // Serialised JSON gesture configuration (used when touchscreenMode is true)
    private String gestureConfig = "";
    // Serialised JSON shooter mode configuration (used when shooterMode is true)
    private String shooterConfig = "";
    // External display input handling
    private String externalDisplayMode = DEFAULT_EXTERNAL_DISPLAY_MODE;
    // Swap game/input between internal and external displays
    private boolean externalDisplaySwap = false;
    // Prefer DRI3 WSI path
    private boolean useDRI3 = true;
    // Enable HDR output when a Gamescope session renders the display
    private boolean hdrEnabled = false;
    // Steam client flavour: headless (steamhost, no client UI) or the Valve GUI client under
    // one of the Box64 RC configs (normal, light, ultralight)
    private String steamType = DefaultVersion.STEAM_TYPE;

    private boolean gstreamerWorkaround = false;

    private boolean forceDlc = false;

    private boolean localSavesOnly = false;

    private boolean steamOfflineMode = false;

    private boolean loadMods = false;

    private boolean epicOfflineMode = false;

    private boolean useLegacyDRM = false;

    private boolean unpackFiles = false;

    private String suspendPolicy = SUSPEND_POLICY_MANUAL;

    private boolean portraitMode = false;
    private boolean portraitBelowCutout = false;

    private String containerVariant = DEFAULT_VARIANT;

    private String basePrefix = "";

    // pre-html5 containers have no runtime key in json
    private String runtime = RUNTIME_WINE;

    public String getGraphicsDriverVersion() {
        return graphicsDriverVersion;
    }

    public void setGraphicsDriverVersion(String graphicsDriverVersion) {
        this.graphicsDriverVersion = graphicsDriverVersion;
    }

    public String getSteamType() {
        return steamType;
    }

    public void setSteamType(String steamType) {
        String normalized = (steamType == null) ? "" : steamType.toLowerCase();
        switch (normalized) {
            case STEAM_TYPE_LIGHT:
                this.steamType = STEAM_TYPE_LIGHT;
                break;
            case STEAM_TYPE_ULTRALIGHT:
                this.steamType = STEAM_TYPE_ULTRALIGHT;
                break;
            case STEAM_TYPE_HEADLESS:
                this.steamType = STEAM_TYPE_HEADLESS;
                break;
            default:
                this.steamType = STEAM_TYPE_NORMAL;
                break;
        }
    }

    public String getExecArgs() {
        return execArgs;
    }

    public void setExecArgs(String execArgs) {
        this.execArgs = execArgs != null ? execArgs : "";
    }

    public String getExecutablePath() {
        return executablePath;
    }

    public void setExecutablePath(String executablePath) {
        this.executablePath = executablePath != null ? executablePath : "";
    }

    public Container(String id) {
        this.id = id;
        this.name = "Container-"+id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getScreenSize() {
        return screenSize;
    }

    public void setScreenSize(String screenSize) {
        this.screenSize = screenSize;
    }

    public String getEnvVars() {
        return envVars;
    }

    public void setEnvVars(String envVars) {
        this.envVars = envVars != null ? envVars : "";
    }

    public String getGraphicsDriver() {
        return graphicsDriver;
    }

    public void setGraphicsDriver(String graphicsDriver) {
        this.graphicsDriver = graphicsDriver;
    }

    public String getDXWrapper() {
        return dxwrapper;
    }

    public void setDXWrapper(String dxwrapper) {
        this.dxwrapper = dxwrapper;
    }

    public String getGraphicsDriverConfig() {
        return this.graphicsDriverConfig;
    }

    public void setGraphicsDriverConfig(String graphicsDriverConfig) {
        this.graphicsDriverConfig = graphicsDriverConfig != null ? graphicsDriverConfig : "";
    }

    public String getRendererPresentMode() { return rendererPresentMode; }

    public void setRendererPresentMode(String v) { this.rendererPresentMode = v != null ? v : "fifo"; }

    public String getDisplayRenderer() { return displayRenderer; }

    public String getDisplayServer() { return displayServer; }

    public int getXrRefreshRate() { return xrRefreshRate; }

    public void setXrRefreshRate(int v) { this.xrRefreshRate = v; }

    public int getXrRenderScale() { return xrRenderScale; }

    public void setXrRenderScale(int v) { this.xrRenderScale = v; }

    public void setDisplayRenderer(String v) { this.displayRenderer = v; }

    public void setDisplayServer(String v) { this.displayServer = v; }

    /** Whether the gamescope display path can run on a device at this API level. */
    public static boolean isGamescopeSupported(int sdkInt) {
        return sdkInt >= GAMESCOPE_MIN_SDK;
    }

    public static String defaultDisplayServer(boolean isAdreno, int sdkInt) {
        return isAdreno && isGamescopeSupported(sdkInt) ? DISPLAY_SERVER_GAMESCOPE : DISPLAY_SERVER_X11;
    }

    public static boolean isX11Display(String containerVariant, String displayServer) {
        return !BIONIC.equalsIgnoreCase(containerVariant) || !DISPLAY_SERVER_GAMESCOPE.equalsIgnoreCase(displayServer);
    }

    public boolean getSfCompatMode() { return sfCompatMode; }

    public void setSfCompatMode(boolean v) { this.sfCompatMode = v; }

    public String getDXWrapperConfig() {
        return dxwrapperConfig;
    }

    public void setDXWrapperConfig(String dxwrapperConfig) {
        this.dxwrapperConfig = dxwrapperConfig != null ? dxwrapperConfig : "";
    }

    public String getAudioDriver() {
        return audioDriver;
    }

    public void setAudioDriver(String audioDriver) {
        this.audioDriver = audioDriver;
    }

    public boolean getPulseaudioLowLatency() {
        return pulseaudioLowLatency;
    }

    public void setPulseaudioLowLatency(boolean pulseaudioLowLatency) {
        this.pulseaudioLowLatency = pulseaudioLowLatency;
    }

    public boolean getGnaudioLowLatency() {
        return gnaudioLowLatency;
    }

    public void setGnaudioLowLatency(boolean gnaudioLowLatency) {
        this.gnaudioLowLatency = gnaudioLowLatency;
    }

    public boolean getMicEnabled() {
        return micEnabled;
    }

    public void setMicEnabled(boolean micEnabled) {
        this.micEnabled = micEnabled;
    }

    public String getWinComponents() {
        return wincomponents;
    }

    public void setWinComponents(String wincomponents) {
        this.wincomponents = wincomponents;
    }

    public String getDrives() {
        return drives;
    }

    public void setDrives(String drives) {
        this.drives = drives;
    }

    public String getLC_ALL() {
        return lc_all;
    }

    public void setLC_ALL(String lc_all) {
        this.lc_all = lc_all;
    }

    public int getPrimaryController() {
        return primaryController;
    }

    public void setPrimaryController(int primaryController) {
        this.primaryController = primaryController;
    }

    public byte getControllerMapping(XrControllerMapping input) {
        return (byte) controllerMapping.charAt(input.ordinal());
    }

    public void setControllerMapping(String controllerMapping) {
        this.controllerMapping = controllerMapping;
    }

    public boolean isShowFPS() {
        return showFPS;
    }

    public void setShowFPS(boolean showFPS) {
        this.showFPS = showFPS;
    }

    public boolean isLaunchImmersiveMode() {
        return launchImmersiveMode;
    }

    public void setLaunchImmersiveMode(boolean launchImmersiveMode) {
        this.launchImmersiveMode = launchImmersiveMode;
    }

    /** A Steam game's x86-64 mode runs with the Steam client, whatever the stored setting says. */
    public boolean isLaunchRealSteam() {
        return launchRealSteam || (isAnticheatEnabled() && isSteamGame());
    }

    private boolean isSteamGame() {
        GameSource source = GameSource.Companion.fromContainerId(id);
        return source == null || source == GameSource.STEAM;
    }

    /** The stored setting, without the x86-64 mode's launch-time choice. */
    public boolean isLaunchRealSteamSetting() {
        return launchRealSteam;
    }

    public void setLaunchRealSteam(boolean launchRealSteam) {
        this.launchRealSteam = launchRealSteam;
    }

    /** Real Steam through the headless steamhost rather than the Valve GUI client. */
    public boolean isLaunchHeadlessSteam() {
        return isLaunchRealSteam() && STEAM_TYPE_HEADLESS.equals(steamType);
    }

    public boolean isLaunchBionicSteam() {
        return launchBionicSteam && !isAnticheatEnabled();
    }

    /** The stored setting, without the x86-64 mode's launch-time choice. */
    public boolean isLaunchBionicSteamSetting() {
        return launchBionicSteam;
    }

    public void setLaunchBionicSteam(boolean launchBionicSteam) {
        this.launchBionicSteam = launchBionicSteam;
    }

    /**
     * The game directory's 64-bit executables run as x86-64 Wine processes; see LinuxFexHybrid.
     * The switch has no effect until the user accepts the launch warning for this game.
     */
    public boolean isAnticheatEnabled() {
        return enableAnticheat && isAnticheatAccepted();
    }

    public boolean isAnticheatAccepted() {
        return "1".equals(getExtra(ANTICHEAT_ACCEPTED_EXTRA));
    }

    public void setAnticheatAccepted() {
        putExtra(ANTICHEAT_ACCEPTED_EXTRA, "1");
    }

    /** The stored switch, whoever set it. */
    public boolean isEnableAnticheat() {
        return enableAnticheat;
    }

    public void setEnableAnticheat(boolean enableAnticheat) {
        this.enableAnticheat = enableAnticheat;
    }

    /** True once the user chose the switch's value; a known config then leaves it alone. */
    public boolean isAnticheatUserSet() {
        return anticheatUserSet;
    }

    public void setAnticheatUserSet(boolean anticheatUserSet) {
        this.anticheatUserSet = anticheatUserSet;
    }

    public boolean isAllowSteamUpdates() {
        return allowSteamUpdates;
    }

    public void setAllowSteamUpdates(boolean allowSteamUpdates) {
        this.allowSteamUpdates = allowSteamUpdates;
    }

    public boolean isSdlControllerAPI() {
        return sdlControllerAPI;
    }

    public void setSdlControllerAPI(boolean sdlControllerAPI) {
        this.sdlControllerAPI = sdlControllerAPI;
    }

    public boolean isFasterExternalLoading() {
        return fasterExternalLoading;
    }

    public void setFasterExternalLoading(boolean fasterExternalLoading) {
        this.fasterExternalLoading = fasterExternalLoading;
    }

    public boolean isDisableEpicOverlay() {
        return disableEpicOverlay;
    }

    public void setDisableEpicOverlay(boolean disableEpicOverlay) {
        this.disableEpicOverlay = disableEpicOverlay;
    }

    public String getLanguage() {
        return language != null ? language : "english";
    }

    public void setLanguage(String language) {
        this.language = (language != null && !language.isEmpty()) ? language : "english";
    }

    public boolean isWoW64Mode() {
        return wow64Mode;
    }

    public void setWoW64Mode(boolean wow64Mode) {
        this.wow64Mode = wow64Mode;
    }

    public boolean isNeedsUnpacking() {
        return needsUnpacking;
    }

    public void setNeedsUnpacking(boolean needsUnpacking) {
        this.needsUnpacking = needsUnpacking;
    }

    public byte getStartupSelection() {
        return startupSelection;
    }

    public void setStartupSelection(byte startupSelection) {
        this.startupSelection = startupSelection;
    }

    public String getCPUList() {
        return getCPUList(true);
    }

    public String getCPUList(boolean allowFallback) {
        return cpuList != null ? cpuList : (allowFallback ? getFallbackCPUList() : null);
    }

    public void setCPUList(String cpuList) {
        this.cpuList = cpuList != null && !cpuList.isEmpty() ? cpuList : null;
    }

    public String getCPUListWoW64() {
        return getCPUListWoW64(true);
    }

    public String getCPUListWoW64(boolean allowFallback) {
        return cpuListWoW64 != null ? cpuListWoW64 : (allowFallback ? getFallbackCPUListWoW64() : null);
    }

    public void setCPUListWoW64(String cpuListWoW64) {
        this.cpuListWoW64 = cpuListWoW64 != null && !cpuListWoW64.isEmpty() ? cpuListWoW64 : null;
    }

    public String getBox86Version() { return box86Version; }

    public void setBox86Version(String box86Version) { this.box86Version = box86Version; }

    public String getBox64Version() { return box64Version; }

    public void setBox64Version(String box64Version) { this.box64Version = box64Version; }

    public void setEmulator(String emulator) {
        this.emulator = emulator;
    }

    public String getEmulator() {
        return this.emulator;
    }

    public String getBox86Preset() {
        return box86Preset;
    }

    public void setBox86Preset(String box86Preset) {
        this.box86Preset = box86Preset;
    }

    public String getBox64Preset() {
        return box64Preset;
    }

    public void setBox64Preset(String box64Preset) {
        this.box64Preset = box64Preset;
    }

    public String getFEXCoreVersion() { return this.fexcoreVersion; }

    public void setFEXCoreVersion(String version) { this.fexcoreVersion = version; }

    public void setFEXCorePreset(String preset) { this.fexcorePreset = preset; }

    public String getFEXCorePreset() { return fexcorePreset; }

    public File getRootDir() {
        return rootDir;
    }

    public void setRootDir(File rootDir) {
        this.rootDir = rootDir;
    }

    public String getInstallPath() {
        return installPath;
    }

    public void setInstallPath(String installPath) {
        this.installPath = installPath != null ? installPath : "";
    }

    public void setExtraData(JSONObject extraData) {
        this.extraData = extraData;
    }

    public JSONObject getExtraData() {
        return extraData;
    }

    public boolean isGstreamerWorkaround() { // Add this getter
        return this.gstreamerWorkaround;
    }

    public void setGstreamerWorkaround(boolean gstreamerWorkaround) { // Add this setter
        this.gstreamerWorkaround = gstreamerWorkaround;
    }

    public void setContainerVariant(String variant) {
        this.containerVariant = variant;
        // html5 variant <=> webview runtime; leaving html5 reverts the runtime to wine.
        if (CONTAINER_VARIANT_HTML5.equals(variant)) runtime = RUNTIME_WEBVIEW;
        else if (RUNTIME_WEBVIEW.equals(runtime)) runtime = RUNTIME_WINE;
    }

    public String getContainerVariant() {
        return this.containerVariant;
    }

    public String getBasePrefix() {
        return basePrefix != null ? basePrefix : "";
    }

    public void setBasePrefix(String basePrefix) {
        this.basePrefix = basePrefix != null ? basePrefix : "";
    }

    public boolean isOverlay() {
        return ContainerOverlay.isEligible(this) && !getBasePrefix().isEmpty();
    }

    public String getExtra(String name) {
        return getExtra(name, "");
    }

    public String getExtra(String name, String fallback) {
        try {
            return extraData != null && extraData.has(name) ? extraData.getString(name) : fallback;
        }
        catch (JSONException e) {
            return fallback;
        }
    }

    public void putExtra(String name, Object value) {
        if (extraData == null) extraData = new JSONObject();
        try {
            if (value != null) {
                extraData.put(name, value);
            }
            else extraData.remove(name);
        }
        catch (JSONException e) {
            Log.e("Container", "Failed to put extra: " + e);
        }
    }

    public String getSessionMetadata(String name) {
        return getSessionMetadata(name, "");
    }

    public String getSessionMetadata(String name, String fallback) {
        try {
            return sessionMetadata != null && sessionMetadata.has(name) ? sessionMetadata.getString(name) : fallback;
        }
        catch (JSONException e) {
            return fallback;
        }
    }

    public void putSessionMetadata(String name, Object value) {
        if (sessionMetadata == null) sessionMetadata = new JSONObject();
        try {
            if (value != null) {
                sessionMetadata.put(name, value);
            }
            else sessionMetadata.remove(name);
        }
        catch (JSONException e) {
            Log.e("Container", "Failed to put session metadata: " + e);
        }
    }

    public void clearSessionMetadata() {
        sessionMetadata = null;
    }

    public String getWineVersion() {
        return wineVersion;
    }

    public void setWineVersion(String wineVersion) {
        this.wineVersion = correctedWineVersion(wineVersion);
    }

    public static String correctedWineVersion(String wineVersion) {
        return "proton-12.0-3-arm64ec-12".equals(wineVersion) ? "proton-11.0-3-arm64ec-12" : wineVersion;
    }

    public File getConfigFile() {
        return new File(rootDir, ".container");
    }

    public File getDesktopDir() {
        return new File(rootDir, ".wine/drive_c/users/"+ImageFs.USER+"/Desktop/");
    }

    public File getStartMenuDir() {
        return new File(rootDir, ".wine/drive_c/ProgramData/Microsoft/Windows/Start Menu/");
    }

    public File getIconsDir(int size) {
        return new File(rootDir, ".local/share/icons/hicolor/"+size+"x"+size+"/apps/");
    }

    public String getDesktopTheme() {
        return desktopTheme;
    }

    public void setDesktopTheme(String desktopTheme) {
        this.desktopTheme = desktopTheme;
    }

    public int getRCFileId() {
        return rcfileId;
    }

    public void setRcfileId(int id) {
        rcfileId = id;
    }

    public String getMIDISoundFont() {
        return midiSoundFont;
    }

    public void setMidiSoundFont(String fileName) {
        midiSoundFont = fileName;
    }

    public int getInputType() {
        return inputType;
    }

    public void setInputType(int inputType) {
        this.inputType = inputType;
    }

    /**
     * Gets the DirectInput mapper type: 1=standard, 2=XInput mapper
     */
    public byte getDinputMapperType() {
        return dinputMapperType;
    }

    /**
     * Sets the DirectInput mapper type: 1=standard, 2=XInput mapper
     */
    public void setDinputMapperType(byte dinputMapperType) {
        this.dinputMapperType = dinputMapperType;
    }

    public Iterable<String[]> drivesIterator() {
        return drivesIterator(drives);
    }

    public static char getNextAvailableDriveLetter(String drives) throws Exception {
        char drive = 'A';
        while (drives.contains(drive + ":")) {
            drive += 1;
            if (drive > 'Z') {
                throw new Exception("All drive letters taken");
            }
        }
        return drive;
    }
    public static Iterable<String[]> drivesIterator(final String drives) {
        final int[] index = {drives.indexOf(":")};
        final String[] item = new String[2];
        return () -> new Iterator<String[]>() {
            @Override
            public boolean hasNext() {
                return index[0] != -1;
            }

            @Override
            public String[] next() {
                item[0] = String.valueOf(drives.charAt(index[0]-1));
                int nextIndex = drives.indexOf(":", index[0]+1);
                item[1] = drives.substring(index[0]+1, nextIndex != -1 ? nextIndex-1 : drives.length());
                index[0] = nextIndex;
                return item;
            }
        };
    }

    public void saveData() {
        saveDataChecked();
    }

    /** Checked persistence for callers that must not report success after a failed write. */
    public boolean saveDataChecked() {
        try {
            JSONObject data = new JSONObject();
            data.put("id", id);
            data.put("name", name);
            data.put("screenSize", screenSize);
            data.put("envVars", envVars);
            data.put("cpuList", cpuList);
            data.put("cpuListWoW64", cpuListWoW64);
            data.put("graphicsDriver", graphicsDriver);
            data.put("graphicsDriverVersion", graphicsDriverVersion); // Ensure this is added
            if (!graphicsDriverConfig.isEmpty()) data.put("graphicsDriverConfig", graphicsDriverConfig);
            data.put("rendererPresentMode", rendererPresentMode);
            data.put("displayRendererMode", displayRenderer);
            data.put("displayServer", displayServer);
            data.put("xrRefreshRate", xrRefreshRate);
            data.put("xrRenderScale", xrRenderScale);
            data.put("sfCompatMode", sfCompatMode);
            data.put("dxwrapper", dxwrapper);
            if (!dxwrapperConfig.isEmpty()) data.put("dxwrapperConfig", dxwrapperConfig);
            data.put("audioDriver", audioDriver);
            data.put("pulseaudioLowLatency", pulseaudioLowLatency);
            data.put("gnaudioLowLatency", gnaudioLowLatency);
            data.put("micEnabled", micEnabled);
            data.put("wincomponents", wincomponents);
            data.put("drives", drives);
            data.put("showFPS", showFPS);
            data.put("launchImmersiveMode", launchImmersiveMode);
            data.put("launchRealSteam", launchRealSteam);
            data.put("launchBionicSteam", launchBionicSteam);
            data.put("enableAnticheat", enableAnticheat);
            data.put("anticheatUserSet", anticheatUserSet);
            data.put("allowSteamUpdates", allowSteamUpdates);
            data.put("inputType", inputType);
            data.put("dinputMapperType", dinputMapperType);
            data.put("wow64Mode", wow64Mode);
            data.put("startupSelection", startupSelection);
            data.put("box86Version", box86Version);
            data.put("box64Version", box64Version);
            data.put("box86Preset", box86Preset);
            data.put("box64Preset", box64Preset);
            data.put("fexcorePreset", fexcorePreset);
            data.put("desktopTheme", desktopTheme);
            data.put("extraData", extraData);
            data.put("sessionMetadata", sessionMetadata);
            data.put("configSource", configSource);
            data.put("rcfileId", rcfileId);
            data.put("midiSoundFont", midiSoundFont);
            data.put("lc_all", lc_all);
            data.put("primaryController", primaryController);
            data.put("controllerMapping", controllerMapping);
            data.put("execArgs", execArgs);
            data.put("executablePath", executablePath);
            data.put("needsUnpacking", needsUnpacking);
            data.put("sdlControllerAPI", sdlControllerAPI);
            data.put("fasterExternalLoading", fasterExternalLoading);
            data.put("disableEpicOverlay", disableEpicOverlay);
            // Disable mouse input flag
            data.put("disableMouseInput", disableMouseInput);
            data.put("onScreenControlsVisibility", onScreenControlsVisibility.getValue());
            // Touchscreen mode flag
            data.put("touchscreenMode", touchscreenMode);
            // Shooter mode flag
            data.put("shooterMode", shooterMode);
            data.put("openKeyboardOnGameRequest", openKeyboardOnGameRequest);
            // Gesture configuration JSON
            if (gestureConfig != null && !gestureConfig.isEmpty()) {
                data.put("gestureConfig", gestureConfig);
            }
            // Shooter mode configuration JSON
            if (shooterConfig != null && !shooterConfig.isEmpty()) {
                data.put("shooterConfig", shooterConfig);
            }
            data.put("externalDisplayMode", externalDisplayMode);
            data.put("externalDisplaySwap", externalDisplaySwap);
            data.put("useDRI3", useDRI3);
            data.put("hdrEnabled", hdrEnabled);
            data.put("installPath", installPath);
            data.put("steamType", steamType);
            data.put("language", language);
            data.put("containerVariant", containerVariant);
            if (!getBasePrefix().isEmpty()) data.put("basePrefix", basePrefix);
            data.put("emulator", emulator);
            data.put("fexcoreVersion", fexcoreVersion);

            // Force DLC setting
            data.put("forceDlc", forceDlc);

            // Local saves only setting
            data.put("localSavesOnly", localSavesOnly);

            // Steam offline mode setting
            data.put("steamOfflineMode", steamOfflineMode);
            data.put("loadMods", loadMods);

            // Steam offline mode setting
            data.put("epicOfflineMode", epicOfflineMode);

            // Use Legacy DRM setting
            data.put("useLegacyDRM", useLegacyDRM);

            // Unpack Files setting
            data.put("unpackFiles", unpackFiles);

            // Process suspend policy setting
            data.put("suspendPolicy", suspendPolicy);
            data.put("portraitMode", portraitMode);
            data.put("portraitBelowCutout", portraitBelowCutout);

            // wine is the absent-key default, so wine container JSON stays as it was.
            if (RUNTIME_WEBVIEW.equals(runtime)) data.put("runtime", runtime);

            if (!WineInfo.isMainWineVersion(wineVersion)) data.put("wineVersion", wineVersion);
            return FileUtils.writeString(getConfigFile(), data.toString());
        }
        catch (JSONException e) {
            Log.e("Container", "Failed to save data: " + e);
            return false;
        }
    }

    public void loadData(JSONObject data) throws JSONException {
        wineVersion = WineInfo.MAIN_WINE_VERSION.identifier();
        dxwrapperConfig = "";
        onScreenControlsVisibility = OnScreenControlsVisibility.AUTOMATIC;
        checkObsoleteOrMissingProperties(data);

        for (Iterator<String> it = data.keys(); it.hasNext(); ) {
            String key = it.next();
            switch (key) {
                case "runtime" :
                    setRuntime(data.getString(key));
                    break;
                case "name" :
                    setName(data.getString(key));
                    break;
                case "screenSize" :
                    setScreenSize(data.getString(key));
                    break;
                case "envVars" :
                    setEnvVars(data.getString(key));
                    break;
                case "cpuList" :
                    setCPUList(data.getString(key));
                    break;
                case "cpuListWoW64" :
                    setCPUListWoW64(data.getString(key));
                    break;
                case "graphicsDriver" :
                    setGraphicsDriver(data.getString(key));
                    break;
                case "graphicsDriverVersion":
                    setGraphicsDriverVersion(data.getString(key));
                    break;
                case "graphicsDriverConfig" :
                    setGraphicsDriverConfig(data.getString(key));
                    break;
                case "rendererPresentMode" :
                    setRendererPresentMode(data.getString(key));
                    break;
                case "displayRendererMode" :
                    setDisplayRenderer(data.getString(key));
                    break;
                case "displayServer" :
                    setDisplayServer(data.getString(key));
                    break;
                case "xrRefreshRate" :
                    setXrRefreshRate(data.getInt(key));
                    break;
                case "xrRenderScale" :
                    setXrRenderScale(data.getInt(key));
                    break;
                case "sfCompatMode" :
                    setSfCompatMode(data.getBoolean(key));
                    break;
                case "wincomponents" :
                    setWinComponents(data.getString(key));
                    break;
                case "dxwrapper" :
                    setDXWrapper(data.getString(key));
                    break;
                case "dxwrapperConfig" :
                    setDXWrapperConfig(data.getString(key));
                    break;
                case "drives" :
                    setDrives(data.getString(key));
                    break;
                case "showFPS" :
                    setShowFPS(data.getBoolean(key));
                    break;
                case "launchImmersiveMode" :
                    setLaunchImmersiveMode(data.getBoolean(key));
                    break;
                case "launchRealSteam" :
                    setLaunchRealSteam(data.getBoolean(key));
                    break;
                case "launchBionicSteam" :
                    setLaunchBionicSteam(data.getBoolean(key));
                    break;
                case "enableAnticheat" :
                    setEnableAnticheat(data.getBoolean(key));
                    break;
                case "anticheatUserSet" :
                    setAnticheatUserSet(data.getBoolean(key));
                    break;
                case "allowSteamUpdates" :
                    setAllowSteamUpdates(data.getBoolean(key));
                    break;
                case "steamType" :
                    setSteamType(data.getString(key));
                    break;
                case "language" :
                    setLanguage(data.getString(key));
                    break;
                case "containerVariant" :
                    setContainerVariant(data.getString(key));
                    break;
                case "inputType" :
                    setInputType(data.getInt(key));
                    break;
                case "dinputMapperType" :
                    setDinputMapperType((byte) data.getInt(key));
                    break;
                case "wow64Mode" :
                    setWoW64Mode(data.getBoolean(key));
                    break;
                case "startupSelection" :
                    setStartupSelection((byte)data.getInt(key));
                    break;
                case "extraData" : {
                    JSONObject extraData = data.getJSONObject(key);
                    setExtraData(extraData);
                    break;
                }
                case "configSource" : {
                    configSource = data.getString(key);
                    break;
                }
                case "sessionMetadata" : {
                    try {
                        JSONObject sessionMetadata = data.getJSONObject(key);
                        this.sessionMetadata = sessionMetadata;
                    } catch (JSONException e) {
                        this.sessionMetadata = null;
                    }
                    break;
                }
                case "wineVersion" :
                    setWineVersion(data.getString(key));
                    break;
                case "emulator" :
                    setEmulator(data.getString(key));
                    break;
                case "box86Version":
                    setBox86Version(data.getString(key));
                    break;
                case "box64Version":
                    setBox64Version(data.getString(key));
                    break;
                case "box86Preset" :
                    setBox86Preset(data.getString(key));
                    break;
                case "box64Preset" :
                    setBox64Preset(data.getString(key));
                    break;
                case "fexcorePreset":
                    setFEXCorePreset(data.getString(key));
                    break;
                case "audioDriver" :
                    setAudioDriver(data.getString(key));
                    break;
                case "pulseaudioLowLatency" :
                    setPulseaudioLowLatency(data.getBoolean(key));
                    break;
                case "gnaudioLowLatency" :
                    setGnaudioLowLatency(data.getBoolean(key));
                    break;
                case "micEnabled" :
                    setMicEnabled(data.getBoolean(key));
                    break;
                case "desktopTheme" :
                    setDesktopTheme(data.getString(key));
                    break;
                case "rcfileId" :
                    setRcfileId(data.getInt(key));
                    break;
                case "midiSoundFont" :
                    setMidiSoundFont(data.getString(key));
                    break;
                case "lc_all" :
                    setLC_ALL(data.getString(key));
                    break;
                case "primaryController" :
                    setPrimaryController(data.getInt(key));
                    break;
                case "controllerMapping" :
                    controllerMapping = data.getString(key);
                    break;
                case "execArgs" :
                    setExecArgs(data.getString(key));
                    break;
                case "executablePath" :
                    setExecutablePath(data.getString(key));
                    break;
                case "needsUnpacking" :
                    setNeedsUnpacking(data.getBoolean(key));
                    break;
                case "sdlControllerAPI" :
                    setSdlControllerAPI(data.getBoolean(key));
                    break;
                case "fasterExternalLoading" :
                    setFasterExternalLoading(data.getBoolean(key));
                    break;
                case "disableEpicOverlay" :
                    setDisableEpicOverlay(data.getBoolean(key));
                    break;
                case "disableMouseInput" :
                    setDisableMouseInput(data.getBoolean(key));
                    break;
                case "touchscreenMode" :
                    setTouchscreenMode(data.getBoolean(key));
                    break;
                case "onScreenControlsVisibility" :
                    setOnScreenControlsVisibility(OnScreenControlsVisibility.fromValue(data.optString(key)));
                    break;
                case "shooterMode" :
                    setShooterMode(data.getBoolean(key));
                    break;
                case "openKeyboardOnGameRequest" :
                    setOpenKeyboardOnGameRequest(data.getBoolean(key));
                    break;
                case "gestureConfig" :
                    setGestureConfig(data.optString(key, ""));
                    break;
                case "shooterConfig" :
                    setShooterConfig(data.optString(key, ""));
                    break;
                case "externalDisplayMode" :
                    setExternalDisplayMode(data.getString(key));
                    break;
                case "externalDisplaySwap" :
                    setExternalDisplaySwap(data.getBoolean(key));
                    break;
                case "useDRI3" :
                    setUseDRI3(data.getBoolean(key));
                    break;
                case "hdrEnabled" :
                    setHdrEnabled(data.getBoolean(key));
                    break;
                case "fexcoreVersion" :
                    setFEXCoreVersion(data.getString(key));
                    break;
                case "installPath":
                    setInstallPath(data.getString(key));
                    break;
                case "forceDlc":
                    this.forceDlc = data.getBoolean(key);
                    break;
                case "localSavesOnly":
                    this.localSavesOnly = data.getBoolean(key);
                    break;
                case "steamOfflineMode":
                    this.steamOfflineMode = data.getBoolean(key);
                    break;
                case "loadMods":
                    this.loadMods = data.getBoolean(key);
                    break;
                case "epicOfflineMode":
                    this.epicOfflineMode = data.getBoolean(key);
                    break;
                case "useLegacyDRM":
                    this.useLegacyDRM = data.getBoolean(key);
                    break;
                case "unpackFiles":
                    this.unpackFiles = data.getBoolean(key);
                    break;
                case "suspendPolicy":
                    setSuspendPolicy(data.getString(key));
                    break;
                case "portraitMode":
                    this.portraitMode = data.getBoolean(key);
                    break;
                case "portraitBelowCutout":
                    this.portraitBelowCutout = data.getBoolean(key);
                    break;
                case "basePrefix":
                    setBasePrefix(data.optString(key, ""));
                    break;
            }
        }

    }

    public static void checkObsoleteOrMissingProperties(JSONObject data) {
        try {
            if (!data.has("displayRendererMode") && data.has("useLegacyRenderer")) {
                boolean legacy = data.optBoolean("useLegacyRenderer", false);
                data.put("displayRendererMode", legacy ? "gl" : DEFAULT_DISPLAY_RENDERER);
            }
            data.remove("useLegacyRenderer");

            // displayServer: introduced with the Gamescope display path; older
            // containers default to the winlator X11 server.
            if (!data.has("displayServer")) {
                data.put("displayServer", DISPLAY_SERVER_X11);
            }

            if (data.has("dxcomponents")) {
                data.put("wincomponents", data.getString("dxcomponents"));
                data.remove("dxcomponents");
            }

            if (data.has("dxwrapper")) {
                String dxwrapper = data.getString("dxwrapper");
                if (dxwrapper.equals("original-wined3d")) {
                    data.put("dxwrapper", DEFAULT_DXWRAPPER);
                }
                else if (dxwrapper.startsWith("d8vk-") || dxwrapper.startsWith("dxvk-")) {
                    data.put("dxwrapper", dxwrapper);
                }
            }

            if (data.has("graphicsDriver")) {
                String graphicsDriver = data.getString("graphicsDriver");
                if (graphicsDriver.equals("turnip-zink")) {
                    data.put("graphicsDriver", "turnip");
                }
                else if (graphicsDriver.equals("llvmpipe")) {
                    data.put("graphicsDriver", "virgl");
                }
            }

            if (!data.has("wincomponents")) {
                data.put("wincomponents", DEFAULT_WINCOMPONENTS);
            }

            KeyValueSet wincomponents1 = new KeyValueSet(DEFAULT_WINCOMPONENTS);
            KeyValueSet wincomponents2 = new KeyValueSet(data.getString("wincomponents"));
            String result = "";

            for (String[] wincomponent1 : wincomponents1) {
                String value = wincomponent1[1];

                for (String[] wincomponent2 : wincomponents2) {
                    if (wincomponent1[0].equals(wincomponent2[0])) {
                        value = wincomponent2[1];
                        break;
                    }
                }

                result += (!result.isEmpty() ? "," : "")+wincomponent1[0]+"="+value;
            }

            Set<String> kept = new HashSet<>();
            for (String[] wincomponent2 : wincomponents2) {
                String key = wincomponent2[0];
                if (REDIST_WINCOMPONENTS.contains(key) && kept.add(key)) {
                    result += (!result.isEmpty() ? "," : "")+key+"="+wincomponent2[1];
                }
            }

            data.put("wincomponents", result);
        }
        catch (JSONException e) {
            Log.e("Container", "Failed to check obsolete or missing properties: " + e);
        }
    }

    public boolean isForceDlc() {
        return forceDlc;
    }

    public void setForceDlc(boolean forceDlc) {
        this.forceDlc = forceDlc;
    }

    public boolean isLocalSavesOnly() {
        return localSavesOnly;
    }

    public void setLocalSavesOnly(boolean localSavesOnly) {
        this.localSavesOnly = localSavesOnly;
    }

    public boolean isSteamOfflineMode() {
        return steamOfflineMode;
    }

    public boolean isEpicOfflineMode() {
        return epicOfflineMode;
    }

    public void setSteamOfflineMode(boolean steamOfflineMode) {
        this.steamOfflineMode = steamOfflineMode;
    }

    public boolean isLoadMods() {
        return loadMods;
    }

    public void setLoadMods(boolean loadMods) {
        this.loadMods = loadMods;
    }

    public void setEpicOfflineMode(boolean epicOfflineMode) {
        this.epicOfflineMode = epicOfflineMode;
    }

    public boolean isUseLegacyDRM() {
        return useLegacyDRM;
    }

    public void setUseLegacyDRM(boolean useLegacyDRM) {
        this.useLegacyDRM = useLegacyDRM;
    }

    public boolean isUnpackFiles() {
        return unpackFiles;
    }

    public void setUnpackFiles(boolean unpackFiles) {
        this.unpackFiles = unpackFiles;
    }

    public static String normalizeSuspendPolicy(String suspendPolicy) {
        String normalized = (suspendPolicy == null) ? "" : suspendPolicy.toLowerCase(Locale.ROOT);
        switch (normalized) {
            case SUSPEND_POLICY_NEVER:
                return SUSPEND_POLICY_NEVER;
            case SUSPEND_POLICY_MANUAL:
                return SUSPEND_POLICY_MANUAL;
            case SUSPEND_POLICY_AUTO:
            default:
                return SUSPEND_POLICY_AUTO;
        }
    }

    public String getSuspendPolicy() {
        return normalizeSuspendPolicy(suspendPolicy);
    }

    public void setSuspendPolicy(String suspendPolicy) {
        this.suspendPolicy = normalizeSuspendPolicy(suspendPolicy);
    }

    // hand-edited JSON ("WEBVIEW", " Wine ") must still route; unknown values default to wine.
    public static String normalizeRuntime(String runtime) {
        String normalized = (runtime == null) ? "" : runtime.trim().toLowerCase(Locale.ROOT);
        switch (normalized) {
            case RUNTIME_WEBVIEW:
                return RUNTIME_WEBVIEW;
            case RUNTIME_WINE:
            default:
                return RUNTIME_WINE;
        }
    }

    public String getRuntime() {
        return normalizeRuntime(runtime);
    }

    public void setRuntime(String runtime) {
        this.runtime = normalizeRuntime(runtime);
        // webview runtime <=> html5 variant; leaving webview reverts the variant to the default.
        if (RUNTIME_WEBVIEW.equals(this.runtime)) containerVariant = CONTAINER_VARIANT_HTML5;
        else if (CONTAINER_VARIANT_HTML5.equals(containerVariant)) containerVariant = DEFAULT_VARIANT;
    }

    public boolean isPortraitMode() {
        return portraitMode;
    }

    public void setPortraitMode(boolean portraitMode) {
        this.portraitMode = portraitMode;
    }

    public boolean isPortraitBelowCutout() {
        return portraitBelowCutout;
    }

    public void setPortraitBelowCutout(boolean portraitBelowCutout) {
        this.portraitBelowCutout = portraitBelowCutout;
    }

    public String getConfigSource() {
        return configSource;
    }

    public void setConfigSource(String configSource) {
        this.configSource = configSource;
    }

    public String getContainerJson() {
        String content = FileUtils.readString(getConfigFile());
        if (content == null) {
            Log.e("Container", "Failed to read container config file");
            return "{}";
            }
        return content.replace("\\u0000", "").replace("\u0000", "");
    }

    public static String getFallbackCPUList() {
        String cpuList = "";
        int numProcessors = Runtime.getRuntime().availableProcessors();
        for (int i = 0; i < numProcessors; i++) cpuList += (!cpuList.isEmpty() ? "," : "")+i;
        return cpuList;
    }

    public static String getFallbackCPUListWoW64() {
        String cpuList = "";
        int numProcessors = Runtime.getRuntime().availableProcessors();
        for (int i = numProcessors / 2; i < numProcessors; i++) cpuList += (!cpuList.isEmpty() ? "," : "")+i;
        return cpuList;
    }

    // Disable external mouse input
    public boolean isDisableMouseInput() {
        return disableMouseInput;
    }

    public void setDisableMouseInput(boolean disableMouseInput) {
        this.disableMouseInput = disableMouseInput;
    }

    public OnScreenControlsVisibility getOnScreenControlsVisibility() {
        return onScreenControlsVisibility;
    }

    public void setOnScreenControlsVisibility(OnScreenControlsVisibility visibility) {
        onScreenControlsVisibility = visibility != null ? visibility :
                OnScreenControlsVisibility.AUTOMATIC;
    }

    // Touchscreen mode
    public boolean isTouchscreenMode() {
        return touchscreenMode;
    }

    public void setTouchscreenMode(boolean touchscreenMode) {
        this.touchscreenMode = touchscreenMode;
    }

    // Shooter mode
    public boolean isShooterMode() {
        return shooterMode;
    }

    public void setShooterMode(boolean shooterMode) {
        this.shooterMode = shooterMode;
    }

    public boolean isOpenKeyboardOnGameRequest() {
        return openKeyboardOnGameRequest;
    }

    public void setOpenKeyboardOnGameRequest(boolean openKeyboardOnGameRequest) {
        this.openKeyboardOnGameRequest = openKeyboardOnGameRequest;
    }

    // Gesture configuration JSON
    public String getGestureConfig() {
        return gestureConfig != null ? gestureConfig : "";
    }

    public void setGestureConfig(String gestureConfig) {
        this.gestureConfig = gestureConfig != null ? gestureConfig : "";
    }

    // Shooter mode configuration JSON
    public String getShooterConfig() {
        return shooterConfig != null ? shooterConfig : "";
    }

    public void setShooterConfig(String shooterConfig) {
        this.shooterConfig = shooterConfig != null ? shooterConfig : "";
    }

    // External display mode
    public String getExternalDisplayMode() {
        return externalDisplayMode != null ? externalDisplayMode : DEFAULT_EXTERNAL_DISPLAY_MODE;
    }

    public void setExternalDisplayMode(String externalDisplayMode) {
        this.externalDisplayMode = externalDisplayMode != null ? externalDisplayMode : DEFAULT_EXTERNAL_DISPLAY_MODE;
    }

    public boolean isExternalDisplaySwap() {
        return externalDisplaySwap;
    }

    public void setExternalDisplaySwap(boolean externalDisplaySwap) {
        this.externalDisplaySwap = externalDisplaySwap;
    }

    // Use DRI3 WSI
    public boolean isUseDRI3() {
        return useDRI3;
    }

    public void setUseDRI3(boolean useDRI3) {
        this.useDRI3 = useDRI3;
    }

    // Enable HDR output in a Gamescope session
    public boolean isHdrEnabled() {
        return hdrEnabled;
    }

    public void setHdrEnabled(boolean hdrEnabled) {
        this.hdrEnabled = hdrEnabled;
    }
}
