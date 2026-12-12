package top.zainzh.rearscreen;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** System process evidence, independent of the application's operation records. */
final class ProcessExitDiagnostics {
    private static final long WINDOW_MS = 72L * 60 * 60 * 1000;
    private static final int MAX_RECORDS = 20;
    private static final int QUERY_LIMIT = MAX_RECORDS + 1;

    interface Source {
        List<Entry> read();
    }

    static final class Entry {
        final String processName;
        final long timestampMs;
        final int reason;

        Entry(String processName, long timestampMs, int reason) {
            this.processName = processName;
            this.timestampMs = timestampMs;
            this.reason = reason;
        }
    }

    private ProcessExitDiagnostics() { }

    static Source source(Context context) {
        return () -> {
            ActivityManager manager = context.getSystemService(ActivityManager.class);
            if (manager == null) throw new IllegalStateException("ActivityManager unavailable");
            List<ApplicationExitInfo> history = manager.getHistoricalProcessExitReasons(context.getPackageName(), 0, QUERY_LIMIT);
            List<Entry> entries = new ArrayList<>();
            for (ApplicationExitInfo exit : history) {
                entries.add(new Entry(exit.getProcessName(), exit.getTimestamp(), exit.getReason()));
            }
            return entries;
        };
    }

    static void addToReport(JSONObject report, String packageName, long now, Source source) throws JSONException {
        JSONObject summary = new JSONObject();
        JSONArray records = new JSONArray();
        summary.put("windowStartMs", now - WINDOW_MS).put("windowEndMs", now)
                .put("maxRecords", MAX_RECORDS).put("records", records);
        summary.put("knownGaps", new JSONArray()
                .put("system_history_may_be_incomplete")
                .put("control_process_coverage_not_guaranteed")
                .put("other_apps_not_covered")
                .put("exit_reason_does_not_establish_operation_cause"));
        try {
            List<Entry> history = source.read();
            List<Entry> eligible = new ArrayList<>();
            for (Entry entry : history) {
                if (entry.processName != null
                        && (entry.processName.equals(packageName) || entry.processName.startsWith(packageName + ":"))
                        && entry.timestampMs >= now - WINDOW_MS && entry.timestampMs <= now) {
                    eligible.add(entry);
                }
            }
            eligible.sort(Comparator.comparingLong((Entry entry) -> entry.timestampMs).reversed());
            for (int i = 0; i < Math.min(MAX_RECORDS, eligible.size()); i++) {
                Entry entry = eligible.get(i);
                records.put(new JSONObject().put("process", entry.processName.equals(packageName) ? "host" : "app_subprocess")
                        .put("timestampMs", entry.timestampMs).put("reason", entry.reason));
            }
            summary.put("status", records.length() > 0 ? "available" : history.isEmpty() ? "empty" : "no_records_in_window");
            summary.put("truncated", history.size() >= QUERY_LIMIT || eligible.size() > MAX_RECORDS);
        } catch (Exception ignored) {
            summary.put("status", "unavailable");
        }
        report.put("processExits", summary);
    }
}
