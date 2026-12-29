package top.zainzh.rearscreen;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.Set;
import java.util.Arrays;

/** Projects the legacy privileged snapshot onto explicit, content-safe compatibility fields. */
public final class CompatibilityDiagnosticsExport {
    private static final Pattern LEGACY_EVENT = Pattern.compile("^(\\d{13}) ([A-Za-z0-9_]{1,80})(?: .*)?$");
    private static final Pattern SAFE_TOKEN = Pattern.compile("[A-Za-z0-9_]{1,80}");
    private static final Pattern SAFE_NAME = Pattern.compile("[\\p{L}\\p{N} _().-]{1,80}");
    private static final Pattern SAFE_CUTOUT = Pattern.compile("[A-Za-z0-9 (),={}.-]{1,256}");
    private static final Set<String> SAFE_EVENT_CATEGORIES = Set.copyOf(Arrays.asList(
            "controlled_physical_move", "controlled_virtual_start_failed", "current_focus",
            "freeze_guard_package_finalize_failed", "freeze_guard_package_rollback_failed",
            "input_association", "input_inventory_partial", "input_selected", "input_start_failed",
            "launcher_discovery", "launcher_identity", "launcher_resolve", "launcher_restore",
            "launcher_restore_skipped", "move_result", "owned_notification_activity", "rotation",
            "scene_close", "scene_display_wake", "scene_launch", "scene_launch_attempt", "scene_launch_failed",
            "scene_task_present", "scene_task_query_unavailable", "scene_task_snapshot", "scene_verify",
            "scene_verify_query_unavailable", "screenshot_failed", "task_move", "task_move_failed",
            "task_service_start", "virtual_candidate_abort", "virtual_candidate_cleanup_failed",
            "virtual_ime_defer_unavailable", "virtual_ime_focus", "virtual_ime_focus_helper",
            "virtual_ime_focus_prepare", "virtual_ime_focus_ready", "virtual_ime_locked_start",
            "virtual_ime_policy", "virtual_ime_system_return", "virtual_start_failed", "wake_failed"));
    private static final Set<String> SAFE_DISPLAY_REASONS = Set.of("not_detected", "secondary_internal_panel",
            "missing_or_ambiguous_internal_panel", "service_identity");
    private static final Pattern SAFE_LAUNCHER_COMPONENT = Pattern.compile(
            "^(?:com\\.xiaomi\\.subscreencenter|com\\.xiaomi\\.mirror)/(?:\\.)?[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)*$");

    private CompatibilityDiagnosticsExport() { }

    static JSONObject project(JSONObject source) {
        JSONObject result = new JSONObject();
        try {
            for (String key : new String[]{"version", "package", "device", "model", "manufacturer",
                    "android", "incremental"}) copyString(source, result, key);
            for (String key : new String[]{"schema", "sdk"}) copyNumber(source, result, key);
            if (source.has("serviceUid")) {
                Object uid = source.opt("serviceUid");
                if (uid instanceof Number && (((Number) uid).doubleValue() == 0 || ((Number) uid).doubleValue() == 2000))
                    result.put("serviceUid", ((Number) uid).intValue());
                else result.put("serviceUidAvailable", false);
            }
            if ("not_queried: blocked private API on Android 16+".equals(source.optString("moveRootTaskTransactionError")))
                result.put("moveRootTaskTransactionError", "not_queried: blocked private API on Android 16+");
            if (source.has("physicalDisplayId")) result.put("physicalDisplayIdAvailable", !source.isNull("physicalDisplayId"));
            if (source.optJSONObject("display") != null) result.put("display", display(source.optJSONObject("display")));
            if (source.optJSONArray("launchers") != null) result.put("launchers", launchers(source.optJSONArray("launchers")));
            if (source.optJSONObject("input") != null) result.put("input", input(source.optJSONObject("input")));
            if (source.optJSONObject("virtualCast") != null) result.put("virtualCast", status(source.optJSONObject("virtualCast"), true));
            if (source.optJSONObject("inputProxy") != null) result.put("inputProxy", status(source.optJSONObject("inputProxy"), false));
            JSONArray oldEvents = source.optJSONArray("events");
            if (oldEvents != null) result.put("events", events(oldEvents));
            JSONArray gaps = new JSONArray();
            if (source.has("inputError") || !source.has("input")) gaps.put("input_inventory_unavailable");
            if (source.has("physicalDisplayError")) gaps.put("physical_display_id_unavailable");
            if (source.optJSONObject("display") != null && source.optJSONObject("display").has("error"))
                gaps.put("display_inventory_unavailable");
            if (gaps.length() > 0) result.put("knownGaps", gaps);
        } catch (Exception ignored) {
            try { result.put("knownGaps", new JSONArray().put("legacy_projection_incomplete")); }
            catch (Exception ignoredAgain) { }
        }
        return result;
    }

    /** Small compatibility projection used by the lab session archive without launcher details. */
    public static JSONObject projectForLabSession(JSONObject source) throws org.json.JSONException {
        JSONObject projected = project(source);
        JSONObject result = new JSONObject();
        for (String key : new String[]{"display", "virtualCast", "inputProxy", "events"}) {
            if (projected.has(key)) result.put(key, projected.get(key));
        }
        return result;
    }

    private static JSONObject display(JSONObject source) throws Exception {
        JSONObject result = new JSONObject();
        copyNumber(source, result, "selectedId");
        String rawReason = source.optString("reason", "");
        String reason = SAFE_DISPLAY_REASONS.contains(rawReason) ? rawReason
                : rawReason.startsWith("service_identity: ") ? "service_identity" : null;
        if (reason != null) result.put("reason", reason);
        else if (source.has("reason")) result.put("reasonAvailable", false);
        JSONArray rows = source.optJSONArray("displays");
        if (rows != null) {
            JSONArray safe = new JSONArray();
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                JSONObject item = new JSONObject();
                for (String key : new String[]{"id", "type", "width", "height", "rotation", "density", "state", "flags"})
                    copyNumber(row, item, key);
                // User-controlled display names can identify owners even when alphanumeric.
                String cutout = row.optString("cutout", "");
                if (SAFE_CUTOUT.matcher(cutout).matches()) item.put("cutout", cutout);
                safe.put(item);
            }
            result.put("displays", safe);
        }
        if (source.has("error")) result.put("inventoryAvailable", false);
        return result;
    }

    private static JSONObject input(JSONObject source) throws Exception {
        JSONObject result = new JSONObject();
        JSONArray rows = source.optJSONArray("devices");
        int selectedIndex = -1;
        String selectedPath = source.optString("selected", "");
        if (rows != null) {
            JSONArray safe = new JSONArray();
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                JSONObject item = new JSONObject();
                for (String key : new String[]{"xmin", "xmax", "ymin", "ymax", "slots", "associatedDisplay"})
                    copyNumber(row, item, key);
                for (String key : new String[]{"external", "direct", "eligible"}) copyBoolean(row, item, key);
                if (!selectedPath.isEmpty() && selectedPath.equals(row.optString("path"))) selectedIndex = safe.length();
                safe.put(item);
            }
            result.put("devices", safe);
        }
        if (selectedIndex >= 0) result.put("selectedIndex", selectedIndex);
        if (source.has("selectionError")) result.put("selectionAvailable", false);
        return result;
    }

    private static JSONArray launchers(JSONArray source) {
        JSONArray result = new JSONArray();
        for (int i = 0; i < source.length(); i++) {
            String value = source.optString(i, "");
            if (SAFE_LAUNCHER_COMPONENT.matcher(value).matches()) result.put(value);
        }
        return result;
    }

    private static JSONObject status(JSONObject source, boolean cast) throws Exception {
        JSONObject result = new JSONObject();
        for (String key : new String[]{"state", "readerLifecycle", "renderProfile", "compatibility",
                "sizePolicy", "freezeProtection"}) {
            String value = token(source.optString(key, ""));
            if (value != null) result.put(key, value);
            else if (source.has(key)) result.put(key + "Available", false);
        }
        if (source.has("reason")) result.put("reasonAvailable", false);
        for (String key : new String[]{"outputAvailable", "resourcesStopped", "managerResourcesStopped", "closed",
                "menuOpen", "viewportChanging"}) copyBoolean(source, result, key);
        for (String key : new String[]{"display", "density", "requestedDensity", "contentRotation", "frames", "events", "backs"})
            copyNumber(source, result, key);
        JSONObject viewport = source.optJSONObject("viewport");
        if (viewport != null) {
            JSONObject safeViewport = new JSONObject();
            for (String key : new String[]{"physicalWidth", "physicalHeight", "rotation", "density", "left", "top",
                    "right", "bottom", "width", "height", "bufferWidth", "bufferHeight"})
                copyNumber(viewport, safeViewport, key);
            result.put("viewport", safeViewport);
        }
        JSONObject nested = source.optJSONObject("input");
        if (nested != null) result.put("input", status(nested, false));
        JSONObject manager = source.optJSONObject("managerInput");
        if (manager != null) result.put("managerInput", status(manager, false));
        if (cast && source.has("state") && !source.has("outputAvailable")) result.put("state", "unavailable");
        return result;
    }

    private static JSONArray events(JSONArray source) {
        JSONArray result = new JSONArray();
        for (int i = 0; i < source.length(); i++) {
            Matcher match = LEGACY_EVENT.matcher(source.optString(i, ""));
            if (match.matches() && SAFE_EVENT_CATEGORIES.contains(match.group(2)))
                result.put(match.group(1) + " " + match.group(2));
        }
        return result;
    }

    private static String token(String value) {
        return value != null && SAFE_TOKEN.matcher(value).matches() ? value : null;
    }
    private static void copyString(JSONObject from, JSONObject to, String key) throws Exception {
        Object value = from.opt(key);
        if (value instanceof String) to.put(key, value);
    }
    private static void copyNumber(JSONObject from, JSONObject to, String key) throws Exception {
        Object value = from.opt(key);
        if (value instanceof Number) to.put(key, value);
    }
    private static void copyBoolean(JSONObject from, JSONObject to, String key) throws Exception {
        Object value = from.opt(key);
        if (value instanceof Boolean) to.put(key, value);
    }
}
