package top.zainzh.rearscreen;

import android.content.Context;
import android.content.SharedPreferences;
import top.zainzh.rearscreen.lab.CastMode;
import top.zainzh.rearscreen.lab.LabCompatibilityOverrides;
import top.zainzh.rearscreen.lab.LabCompatibilityOverridesRuntime;

/** A choice for the next cast. The running session always owns its own shutdown path. */
public final class RearCastMode {
    public static final String PREFS = "rear_cast_mode";
    public static final String VIRTUAL = "virtual_display";
    public static SharedPreferences preferences(Context context) { return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }
    public static boolean useVirtual(Context context) {
        boolean automatic = preferences(context).getBoolean(VIRTUAL, true);
        if (BuildConfig.LAB_DIAGNOSTICS) {
            return LabCompatibilityOverrides.resolveCastMode(LabCompatibilityOverridesRuntime.current(context),
                    automatic ? CastMode.VIRTUAL : CastMode.DIRECT) == CastMode.VIRTUAL;
        }
        return automatic;
    }
    public static void setVirtual(Context context, boolean enabled) {
        preferences(context).edit().putBoolean(VIRTUAL, enabled).apply();
    }
}
