package rikka.shizuku.server;

import moe.shizuku.server.BuildConfig;

public class ServerConstants {

    public static final int MANAGER_APP_NOT_FOUND = 50;

    /** Apps made for Shizuku ask for this. It is Shizuku's own: Tribrid only looks for it, to recognise those apps. */
    public static final String PERMISSION = "moe.shizuku.manager.permission.API_V23";
    /** When it is installed, apps made for it are left to it. Two services for the same app would get in each other's way. */
    public static final String SHIZUKU = "moe.shizuku.privileged.api";
    public static final String REQUEST_PERMISSION_ACTION = BuildConfig.MANAGER_APPLICATION_ID + ".intent.action.REQUEST_PERMISSION";

    public static final int BINDER_TRANSACTION_getApplications = 10001;
}
