package top.zainzh.rearscreen;

import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.display.DisplayManager;
import android.view.Display;
import top.zainzh.rearscreen.lab.LabCompatibilityOverridesRuntime;
import top.zainzh.rearscreen.lab.LabCompatibilityOverrides;
import top.zainzh.rearscreen.lab.ViewportMode;

/** Per-App presentation; save confirmed menu results, never in-flight requests. */
public final class RearPresentationPreferences {
    private static final String PREFS = "rear_presentation";
    public static final class Selection {
        public final Integer rotation;
        public final boolean full;
        Selection(Integer rotation, boolean full) { this.rotation = rotation; this.full = full; }
    }
    static SharedPreferences preferences(Context context) { return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }
    private static String key(String field, String packageName) { return field + ":" + VirtualCastRequest.packageName(packageName); }
    public static Selection read(Context context, String packageName) {
        return read(context, packageName, mainDisplayRotation(context));
    }
    public static Selection read(Context context, String packageName, Integer mainRotation) {
        SharedPreferences p = preferences(context);
        int rotation = p.getInt(key("rotation", packageName), -1);
        // A saved 0° is a deliberate landscape override, not the absence of a setting.
        Integer selectedRotation = rotation >= 0 && rotation <= 3 ? rotation : null;
        boolean selectedFull = p.getBoolean(key("full", packageName), false);
        if (BuildConfig.LAB_DIAGNOSTICS) {
            LabCompatibilityOverrides overrides = LabCompatibilityOverridesRuntime.current(context);
            if (overrides.getRotationPolicyOverride() != top.zainzh.rearscreen.lab.RotationPolicyOverride.DEFAULT) {
                selectedRotation = LabCompatibilityOverrides.resolveRotation(overrides, selectedRotation, mainRotation);
            }
            ViewportMode selectedViewport = LabCompatibilityOverrides.resolveViewport(overrides,
                    selectedFull ? ViewportMode.FULL : ViewportMode.SAFE_AREA);
            selectedFull = selectedViewport == ViewportMode.FULL;
        }
        return new Selection(selectedRotation, selectedFull);
    }
    public static Integer mainDisplayRotation(Context context) {
        DisplayManager manager = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
        Display main = manager == null ? null : manager.getDisplay(Display.DEFAULT_DISPLAY);
        return main == null || !main.isValid() ? null : main.getRotation();
    }
    public static void saveRotation(Context context, String packageName, int rotation) {
        RearCastViewport.validateContentRotation(rotation);
        preferences(context).edit().putInt(key("rotation", packageName), rotation).apply();
    }
    public static void saveViewport(Context context, String packageName, boolean full) {
        preferences(context).edit().putBoolean(key("full", packageName), full).apply();
    }
}
