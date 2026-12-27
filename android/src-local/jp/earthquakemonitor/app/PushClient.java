package jp.earthquakemonitor.app;

import android.content.Context;

final class PushClient {
    static boolean available(Context context) { return false; }
    static boolean warnings(Context context) { return false; }
    static void setWarnings(Context context, boolean enabled) {}
    static boolean needsRecovery(Context context) { return false; }
    static boolean deletionPending(Context context) { return false; }
    static void deleteRegistration(Context context) {}
    static String status(Context context) { return ""; }
    static void sync(Context context) {}
}
