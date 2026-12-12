package top.zainzh.rearscreen;

import org.json.JSONObject;
import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public class ProcessExitDiagnosticsTest {
    private static final long NOW = 1_800_000_000_000L;
    private static final long WINDOW = 72L * 60 * 60 * 1000;

    @Test public void exportedReportKeepsOnlyBoundedTypedProcessEvidence() throws Exception {
        JSONObject report = new JSONObject().put("failureRecords", new JSONObject().put("outcome", "failed"));
        List<ProcessExitDiagnostics.Entry> entries = new ArrayList<>();
        entries.add(new ProcessExitDiagnostics.Entry("app.package", NOW - 1, 4));
        entries.add(new ProcessExitDiagnostics.Entry("app.package:worker", NOW - WINDOW, 6));
        entries.add(new ProcessExitDiagnostics.Entry("app.package:secret trace", NOW - 2, 3));
        entries.add(new ProcessExitDiagnostics.Entry("other.app", NOW - 3, 1));
        entries.add(new ProcessExitDiagnostics.Entry("app.package", NOW - WINDOW - 1, 2));
        entries.add(new ProcessExitDiagnostics.Entry("app.package", NOW + 1, 2));
        for (int i = 0; i < 30; i++) entries.add(new ProcessExitDiagnostics.Entry("app.package", NOW - 10 - i, 1));
        ProcessExitDiagnostics.addToReport(report, "app.package", NOW, () -> entries);
        JSONObject exits = report.getJSONObject("processExits");
        assertEquals("available", exits.getString("status"));
        assertEquals(20, exits.getJSONArray("records").length());
        JSONObject first = exits.getJSONArray("records").getJSONObject(0);
        assertEquals("host", first.getString("process"));
        assertEquals(NOW - 1, first.getLong("timestampMs"));
        assertEquals(4, first.getInt("reason"));
        assertEquals("failed", report.getJSONObject("failureRecords").getString("outcome"));
        assertFalse(report.toString().contains("secret"));
        assertFalse(report.toString().contains("trace"));
        assertTrue(exits.getBoolean("truncated"));
    }

    @Test public void emptyAndFailedReadsLeaveBusinessResultsExportable() throws Exception {
        for (boolean fails : new boolean[]{false, true}) {
            JSONObject report = new JSONObject().put("failureRecords", new JSONObject().put("stage", "render").put("outcome", "failed"));
            ProcessExitDiagnostics.addToReport(report, "app.package", NOW, () -> {
                if (fails) throw new SecurityException("private exception");
                return List.of();
            });
            JSONObject decoded = new JSONObject(report.toString());
            assertEquals(fails ? "unavailable" : "empty", decoded.getJSONObject("processExits").getString("status"));
            assertEquals("failed", decoded.getJSONObject("failureRecords").getString("outcome"));
            assertFalse(decoded.toString().contains("private exception"));
        }
    }

    @Test public void oldRecordsAreDistinctFromEmptyHistory() throws Exception {
        JSONObject report = new JSONObject();
        ProcessExitDiagnostics.addToReport(report, "app.package", NOW,
                () -> List.of(new ProcessExitDiagnostics.Entry("app.package", NOW - WINDOW - 1, 4)));
        JSONObject exits = report.getJSONObject("processExits");
        assertEquals("no_records_in_window", exits.getString("status"));
        assertEquals(0, exits.getJSONArray("records").length());
        assertFalse(exits.getBoolean("truncated"));
    }

    @Test public void includesBoundaryAndLabelsSubprocessWithoutItsName() throws Exception {
        JSONObject report = new JSONObject();
        ProcessExitDiagnostics.addToReport(report, "app.package", NOW,
                () -> List.of(new ProcessExitDiagnostics.Entry("app.package:worker", NOW - WINDOW, 6)));
        JSONObject record = report.getJSONObject("processExits").getJSONArray("records").getJSONObject(0);
        assertEquals("app_subprocess", record.getString("process"));
        assertEquals(NOW - WINDOW, record.getLong("timestampMs"));
        assertEquals(6, record.getInt("reason"));
        assertFalse(report.toString().contains("worker"));
    }
}
