package moe.shizuku.manager;

import moe.shizuku.manager.utils.MultiLocaleEntity;

public class Helps {

    public static final MultiLocaleEntity ADB = new MultiLocaleEntity();
    public static final MultiLocaleEntity ADB_ANDROID11 = new MultiLocaleEntity();
    public static final MultiLocaleEntity APPS = new MultiLocaleEntity();
    public static final MultiLocaleEntity HOME = new MultiLocaleEntity();
    public static final MultiLocaleEntity DOWNLOAD = new MultiLocaleEntity();
    public static final MultiLocaleEntity SUI = new MultiLocaleEntity();
    public static final MultiLocaleEntity RISH = new MultiLocaleEntity();
    public static final MultiLocaleEntity ADB_PERMISSION = new MultiLocaleEntity();

    static {
        ADB.put("zh-CN", "https://github.com/goodstuffstudios/Tribrid#start-the-service");
        ADB.put("zh-TW", "https://github.com/goodstuffstudios/Tribrid#start-the-service");
        ADB.put("en", "https://github.com/goodstuffstudios/Tribrid#start-the-service");

        ADB_ANDROID11.put("zh-CN", "https://github.com/goodstuffstudios/Tribrid#start-the-service");
        ADB_ANDROID11.put("zh-TW", "https://github.com/goodstuffstudios/Tribrid#start-the-service");
        ADB_ANDROID11.put("en", "https://github.com/goodstuffstudios/Tribrid#start-the-service");

        APPS.put("zh-CN", "https://shizuku.rikka.app/zh-hans/apps/");
        APPS.put("zh-TW", "https://shizuku.rikka.app/zh-hant/apps/");
        APPS.put("en", "https://shizuku.rikka.app/apps/");

        HOME.put("en", "https://github.com/RikkaApps/Shizuku-API#readme");

        DOWNLOAD.put("zh-CN", "https://shizuku.rikka.app/zh-hans/download/");
        DOWNLOAD.put("zh-TW", "https://shizuku.rikka.app/zh-hant/download/");
        DOWNLOAD.put("en", "https://shizuku.rikka.app/download/");

        ADB_PERMISSION.put("zh-CN", "https://github.com/goodstuffstudios/Tribrid#start-the-service");
        ADB_PERMISSION.put("zh-TW", "https://github.com/goodstuffstudios/Tribrid#start-the-service");
        ADB_PERMISSION.put("en", "https://github.com/goodstuffstudios/Tribrid#start-the-service");

        SUI.put("en", "https://github.com/RikkaApps/Sui");

        RISH.put("en", "https://github.com/RikkaApps/Shizuku-API/tree/master/rish");
    }
}
