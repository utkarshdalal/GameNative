package com.winlator.core;

import static com.winlator.container.Container.STEAM_TYPE_HEADLESS;

import com.winlator.container.Container;

public abstract class DefaultVersion {

    public static final String BOX86 = "0.3.2";
    public static final String BOX64 = "0.4.2";
    public static final String FEXCORE = "2611-gn-13";
    public static String WRAPPER = "System";
    public static final String TURNIP = "25.2.0";
    public static final String ZINK = "22.2.5";
    public static final String VIRGL = "23.1.9";
    public static String DXVK = "2.6.1-gplasync";
    public static String DXVK_BUNDLED = "2.6.1-gplasync";
    public static final String D8VK = "1.0";
    public static String VKD3D = "3.2-0";
    public static final String VKD3D_BUNDLED = "2.14.1";
    public static final String CNC_DDRAW = "6.6";
    public static final String VORTEK = "2.1-22.2.5";
    public static final String ADRENO = "819.2";
    public static final String SD8ELITE = "800.51";
    public static String STEAM_TYPE = STEAM_TYPE_HEADLESS;
    public static String VARIANT = Container.GLIBC;
    public static String DEFAULT_GRAPHICS_DRIVER = "vortek";
    public static String WINE_VERSION = com.winlator.core.WineInfo.MAIN_WINE_VERSION.identifier();
    public static String ASYNC = "1";
    public static String ASYNC_CACHE = "0";
    public static String DISPLAY_SERVER = Container.DISPLAY_SERVER_X11;
}
