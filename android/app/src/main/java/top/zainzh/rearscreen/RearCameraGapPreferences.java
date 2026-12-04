package top.zainzh.rearscreen;

import android.content.Context;
import android.content.SharedPreferences;

public final class RearCameraGapPreferences {
    public static final String ENABLED = "camera_gap_battery_enabled";
    public static final String STATUS_ENABLED = "camera_status_enabled";
    private RearCameraGapPreferences() {}
    private static final java.util.concurrent.Executor DIAGNOSTICS = java.util.concurrent.Executors.newSingleThreadExecutor();
    public static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("mrss_settings", Context.MODE_PRIVATE);
    }
    public static boolean enabled(Context context) { return preferences(context).getBoolean(ENABLED, false); }
    public static void setEnabled(Context context, boolean enabled) {
        preferences(context).edit().putBoolean(ENABLED, enabled).apply();
    }
    public static void setEnabledWithDiagnostics(Context context, boolean enabled, String device, boolean virtual) {
        setEnabled(context, enabled);
        recordChoice(context, false, device, virtual);
    }
    public static boolean statusEnabled(Context context) { return preferences(context).getBoolean(STATUS_ENABLED, false); }
    public static void setStatusEnabled(Context context, boolean enabled) {
        preferences(context).edit().putBoolean(STATUS_ENABLED, enabled).apply();
    }
    public static void setStatusEnabledWithDiagnostics(Context context, boolean enabled, String device, boolean virtual) {
        setStatusEnabled(context, enabled);
        recordChoice(context, true, device, virtual);
    }

    private static void recordChoice(Context context, boolean statusOverlay, String device, boolean virtual) {
        RearCameraGapGeometry.Profile profile = RearCameraGapGeometry.supported(device);
        boolean supported = profile != null && (!statusOverlay || RearCameraStatusGeometry.supported(profile));
        long timestampMs = System.currentTimeMillis();
        Context appContext = context.getApplicationContext();
        DIAGNOSTICS.execute(() -> {
            boolean applicable = supported && virtual;
            FailureDiagnostics.INSTANCE.record(appContext, new FailureDiagnostics.Record(
                    java.util.UUID.randomUUID().toString(), timestampMs,
                    FailureDiagnostics.Feature.DISPLAY, FailureDiagnostics.Entry.PAGE,
                    !applicable ? FailureDiagnostics.Stage.DISPLAY_CONDITION : FailureDiagnostics.Stage.CONFIGURATION,
                    !supported || !applicable ? FailureDiagnostics.Outcome.SKIPPED : FailureDiagnostics.Outcome.UNCONFIRMED,
                    !supported ? FailureDiagnostics.Reason.DISPLAY_UNSUPPORTED
                            : !applicable ? FailureDiagnostics.Reason.DISPLAY_CONDITION_UNMET
                            : FailureDiagnostics.Reason.CONFIGURATION_SAVED_ONLY,
                    supported ? java.util.Collections.singleton(FailureDiagnostics.Evidence.CONFIGURATION_SAVED)
                            : java.util.Collections.emptySet()));
        });
    }
}
