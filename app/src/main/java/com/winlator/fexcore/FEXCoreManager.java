package com.winlator.fexcore;

import app.gamenative.R;

import android.content.Context;
import com.winlator.container.Shortcut;

import android.widget.ArrayAdapter;
import android.widget.Spinner;

import com.winlator.container.Container;
import com.winlator.contents.ContentProfile;
import com.winlator.contents.ContentsManager;
import com.winlator.core.AppUtils;
import com.winlator.core.DefaultVersion;
import com.winlator.core.FileUtils;
import com.winlator.core.envvars.EnvVars;
import com.winlator.xenvironment.ImageFs;
import java.io.File;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import timber.log.Timber;

public final class FEXCoreManager {

    private static final String[] APP_CONFIG_EXE_NAMES = {
        "AssettoCorsa.exe",
        "RockstarService.exe",
        "RockstarSteamHelper.exe",
        "SocialClubHelper.exe",
        "UplayWebCore.exe",
        "steamservice.exe",
        "steamwebhelper.exe",
        "steam.exe",
    };

    // Embedded browser helpers: no code map and no code cache.
    private static final String[] EMBEDDED_BROWSER_EXE_NAMES = {
        "UplayWebCore.exe",
        "steamwebhelper.exe",
    };

    private static final String[][] APP_CONFIG_OPTIONS = {
        {"Multiblock", "0"},
        {"X87ReducedPrecision", "0"},
        {"TSOEnabled", "1"},
        {"VectorTSOEnabled", "1"},
        {"MemcpySetTSOEnabled", "1"},
        {"HalfBarrierTSOEnabled", "1"},
        {"MonoHacks", "0"},
        {"EnableCodeCachingWIP", "0"},
        {"EnableCodeMap", "0"},
        {"CodeMapIndirectBranches", "0"},
        {"CodeMapExtensions", "0"},
    };

    static final String APP_CONFIG_CONTENT = appConfigContent(null, false, false, 0);

    private static final String CONTAINER_CONFIG_PATH = ".fex-emu/Config.json";

    FEXCoreManager() {
    }

    /**
     * Per-program Config.json content. Code caching stays off for every listed program. With code-map
     * capture on, all of them except the embedded browser helpers write a code map (EnableCodeMap, which
     * does not turn on code caching) with the session's code map options; a FEX without EnableCodeMap
     * ignores the key.
     */
    static String appConfigContent(String exeName, boolean codeMap, boolean indirectBranches, int extensions) {
        EnvVars options = new EnvVars();
        for (String[] option : APP_CONFIG_OPTIONS) options.put(envName(option[0]), option[1]);
        if (codeMap && !isEmbeddedBrowser(exeName)) {
            options.put(envName("EnableCodeMap"), "1");
            options.put(envName("CodeMapIndirectBranches"), indirectBranches ? "1" : "0");
            options.put(envName("CodeMapExtensions"), String.valueOf(extensions));
        }
        return containerConfigContent(options);
    }

    private static boolean isEmbeddedBrowser(String exeName) {
        if (exeName == null) return false;
        for (String name : EMBEDDED_BROWSER_EXE_NAMES) {
            if (name.equalsIgnoreCase(exeName)) return true;
        }
        return false;
    }

    private static String envName(String option) {
        return "FEX_" + option.toUpperCase(Locale.ROOT);
    }

    /**
     * FEX ranks FEX_* environment variables above the per-app files, so an option those files set
     * only reaches them when every other process gets it from the container's Config.json instead.
     * Removes those options from envVars and returns them.
     */
    public static EnvVars takeAppConfigOptions(EnvVars envVars) {
        EnvVars taken = new EnvVars();
        for (String[] option : APP_CONFIG_OPTIONS) {
            String name = envName(option[0]);
            if (!envVars.has(name)) continue;
            taken.put(name, envVars.get(name));
            envVars.remove(name);
        }
        return taken;
    }

    /** Config.json content for options named by their FEX_* environment variables. */
    public static String containerConfigContent(EnvVars options) {
        StringBuilder json = new StringBuilder("{\n  \"Config\": {");
        String separator = "\n";
        for (String[] option : APP_CONFIG_OPTIONS) {
            String name = envName(option[0]);
            if (!options.has(name)) continue;
            json.append(separator).append("    ").append(JSONObject.quote(option[0])).append(": ").append(JSONObject.quote(options.get(name)));
            separator = ",\n";
        }
        return json.append("\n  }\n}\n").toString();
    }

    public static boolean writeContainerConfig(File containerRootDir, EnvVars options) {
        String content = containerConfigContent(options);
        if (!FileUtils.writeString(new File(containerRootDir, CONTAINER_CONFIG_PATH), content)) return false;
        Timber.i("FEX container config: %s", content.replaceAll("\\s+", " "));
        return true;
    }

    public static void deleteContainerConfig(File containerRootDir) {
        new File(containerRootDir, CONTAINER_CONFIG_PATH).delete();
    }

    public static File ensureAppConfigOverrides(Context context) {
        return writeAppConfigOverrides(context, false, false, 0);
    }

    /** Writes the per-program files with the session's code-map capture settings (see appConfigContent). */
    public static File writeAppConfigOverrides(Context context, boolean codeMap, boolean indirectBranches, int extensions) {
        try {
            ImageFs imageFs = ImageFs.find(context);
            File rootDir = imageFs.getRootDir();
            File baseDir = new File(rootDir, "/home/xuser/.fex-emu");
            File appConfigDir = new File(baseDir, "AppConfig");

            for (String exeName : APP_CONFIG_EXE_NAMES) {
                File appConfigFile = new File(appConfigDir, exeName + ".json");
                FileUtils.writeString(appConfigFile, appConfigContent(exeName, codeMap, indirectBranches, extensions));
            }

            return baseDir;
        } catch (Exception e) {
            Timber.e(e, "Failed to write FEX app config overrides");
            return null;
        }
    }

    public static String findAppConfigExeName(String commandLine) {
        if (commandLine == null || commandLine.isEmpty()) return null;
        String lowerCommand = commandLine.toLowerCase(Locale.ENGLISH);
        for (String exeName : APP_CONFIG_EXE_NAMES) {
            if (lowerCommand.contains(exeName.toLowerCase(Locale.ENGLISH))) {
                return exeName;
            }
        }
        return null;
    }

    /**
     * Delete existing FEXCore config files for the given container.
     * Removes both container-level config files and app-level config directories.
     */
    public static void deleteConfigFiles(Context context, String containerId) {
        try {
            ImageFs imageFs = ImageFs.find(context);
            // Delete container-level config
            File containerConfig = new File(imageFs.home_path + "-" + containerId + "/.fex-emu/Config.json");
            if (containerConfig.exists()) {
                containerConfig.delete();
            }
            // Delete app-level config directory
            File appConfigDir = new File(context.getFilesDir(), "imagefs/home/xuser/.fex-emu/AppConfig");
            if (appConfigDir.exists() && appConfigDir.isDirectory()) {
                FileUtils.delete(appConfigDir);
            }
        } catch (Exception e) {
            Timber.e(e, "Failed to delete FEXCore config files");
        }
    }

    public static void loadFEXCoreVersion(Context context, ContentsManager contentsManager, Spinner spinner, Container container) {
        String[] originalItems = context.getResources().getStringArray(R.array.fexcore_version_entries);
        List<String> itemList = new ArrayList<>(Arrays.asList(originalItems));
        for (ContentProfile profile : contentsManager.getProfiles(ContentProfile.ContentType.CONTENT_TYPE_FEXCORE)) {
            String entryName = ContentsManager.getEntryName(profile);
            int firstDashIndex = entryName.indexOf('-');
            itemList.add(entryName.substring(firstDashIndex + 1));
        }
        spinner.setAdapter(new ArrayAdapter<>(context, android.R.layout.simple_spinner_dropdown_item, itemList));
        if (container != null)
            AppUtils.setSpinnerSelectionFromValue(spinner, container.getFEXCoreVersion());
        else
            AppUtils.setSpinnerSelectionFromValue(spinner, DefaultVersion.FEXCORE);
    }

    public static void loadFEXCoreVersion(Context context, ContentsManager contentsManager, Spinner spinner, Shortcut shortcut) {
        String[] originalItems = context.getResources().getStringArray(R.array.fexcore_version_entries);
        List<String> itemList = new ArrayList<>(Arrays.asList(originalItems));
        for (ContentProfile profile : contentsManager.getProfiles(ContentProfile.ContentType.CONTENT_TYPE_FEXCORE)) {
            String entryName = ContentsManager.getEntryName(profile);
            int firstDashIndex = entryName.indexOf('-');
            itemList.add(entryName.substring(firstDashIndex + 1));
        }
        spinner.setAdapter(new ArrayAdapter<>(context, android.R.layout.simple_spinner_dropdown_item, itemList));
        AppUtils.setSpinnerSelectionFromValue(spinner, shortcut.getExtra("fexcoreVersion", shortcut.container.getFEXCoreVersion()));
    }
}
