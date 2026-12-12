package top.zainzh.rearscreen;

import org.json.JSONException;
import org.json.JSONObject;

/** Assembles the JSON returned to the copy and share actions. */
final class CompatibilityDiagnosticsReport {
    interface ServiceSource {
        String read() throws Exception;
    }

    private CompatibilityDiagnosticsReport() { }

    static String serialize(JSONObject snapshot, JSONObject failures, ServiceSource service,
                            String packageName, ProcessExitDiagnostics.Source exits) throws JSONException {
        if (service != null) {
            try {
                snapshot.put("capabilities", CompatibilityDiagnosticsExport.project(new JSONObject(service.read())));
            } catch (Exception ignored) {
                snapshot.put("serviceError", "unavailable");
            }
        } else {
            snapshot.put("serviceError", "unavailable");
        }
        if (snapshot.has("serviceError")) {
            failures.getJSONArray("knownGaps").put("control_service_snapshot_unavailable");
        }
        snapshot.put("failureRecords", failures);
        ProcessExitDiagnostics.addToReport(snapshot, packageName, snapshot.getLong("snapshotTakenAtMs"), exits);
        return snapshot.toString();
    }
}
