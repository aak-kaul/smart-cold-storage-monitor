package edu.northeastern.coldstorage.view.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.northeastern.coldstorage.alerts.AlertManager;
import edu.northeastern.coldstorage.command.CommandInvoker;
import edu.northeastern.coldstorage.controller.MonitorController;
import edu.northeastern.coldstorage.logging.AuditEntry;
import edu.northeastern.coldstorage.logging.AuditLogger;
import edu.northeastern.coldstorage.ml.ComplianceChecker;
import edu.northeastern.coldstorage.model.Alert;
import edu.northeastern.coldstorage.model.SensorReading;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Phase 4 QA tests for FR4 (web dashboard) and FR5 (alert management) over real HTTP:
 * error handling found in system testing (D-04, D-06) and the API contract for bad requests.
 */
class DashboardServerQaTest {

    private final HttpClient http = HttpClient.newHttpClient();
    private MonitorController controller;
    private AlertManager alerts;
    private DashboardServer server;

    @BeforeEach
    void setUp() throws IOException {
        controller = new MonitorController(new ComplianceChecker());
        alerts = new AlertManager();
        controller.addListener(alerts);
        server = new DashboardServer(controller, alerts, new CommandInvoker(AuditLogger.getInstance()));
        server.start(0); // any free port
    }

    @AfterEach
    void tearDown() {
        server.stop();
    }

    @Test
    void acknowledgingAnUnknownAlertReturns404AndIsStillAudited() throws Exception {
        // Defect D-04: this used to return 200, so API clients could not tell it failed.
        HttpResponse<String> response = send("POST", "/api/alerts/987654/acknowledge");

        assertEquals(404, response.statusCode());
        assertEquals("{\"message\":\"Alert #987654 is not active\"}", response.body());
        List<AuditEntry> log = AuditLogger.getInstance().getEntries();
        AuditEntry last = log.get(log.size() - 1);
        assertEquals(AuditLogger.OPERATOR_ACTION, last.getEventType());
        assertTrue(last.getDetails().startsWith("Acknowledge alert #987654 by web"));
    }

    @Test
    void acknowledgingTheSameAlertTwiceReturns200Then404() throws Exception {
        feed(9.0);
        Alert alert = alerts.getActiveAlerts().get(0);
        String path = "/api/alerts/" + alert.getId() + "/acknowledge";

        assertEquals(200, send("POST", path).statusCode());
        HttpResponse<String> second = send("POST", path);

        assertEquals(404, second.statusCode());
        assertTrue(second.body().contains("is not active"));
        assertTrue(alert.isAcknowledged());
    }

    @Test
    void badOrMissingModelIsA400WithAHelpfulMessage() throws Exception {
        HttpResponse<String> missing = send("POST", "/api/predictor");
        HttpResponse<String> unknown = send("POST", "/api/predictor?model=magic");

        assertEquals(400, missing.statusCode());
        assertEquals("{\"message\":\"Missing query parameter: model\"}", missing.body());
        assertEquals(400, unknown.statusCode());
        assertTrue(unknown.body().contains("use 'linear' or 'moving-average'"));
        assertEquals("Moving average", controller.getPredictor().name(), "model unchanged after bad requests");
    }

    @Test
    void unsupportedMethodsAre405AndUnknownPathsAre404() throws Exception {
        assertEquals(405, send("PUT", "/api/status").statusCode());
        assertEquals(405, send("DELETE", "/api/alerts/1/acknowledge").statusCode());
        assertEquals(404, send("GET", "/api/alarm/silence").statusCode()); // POST-only path
        assertEquals(404, send("POST", "/api/alerts/abc/acknowledge").statusCode());
    }

    @Test
    void errorResponsesAreJsonAndNeverCached() throws Exception {
        HttpResponse<String> response = send("GET", "/api/does-not-exist");
        assertEquals("application/json", response.headers().firstValue("Content-Type").orElse(""));
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(""));
        assertTrue(response.body().startsWith("{\"message\":"));
    }

    @Test
    void pageWorksOfflineAndDeclaresAnInlineIcon() throws Exception {
        String page = send("GET", "/").body();
        assertTrue(page.contains("<link rel=\"icon\" href=\"data:,\">"), "D-06: no /favicon.ico request");
        assertFalse(page.contains("http://") || page.contains("https://"), "no CDN or external files");
        assertTrue(page.contains("Math.ceil((hi - lo) / 8)"), "D-05: y-axis labels are thinned out");
    }

    private void feed(double... temperatures) {
        for (int i = 0; i < temperatures.length; i++) {
            controller.process(new SensorReading(i + 1, "Cold_Storage_A",
                    LocalDateTime.of(2024, 1, 1, 0, 0).plusHours(i), temperatures[i], 80.0));
        }
    }

    private HttpResponse<String> send(String method, String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + server.getPort() + path))
                .method(method, HttpRequest.BodyPublishers.noBody()).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
