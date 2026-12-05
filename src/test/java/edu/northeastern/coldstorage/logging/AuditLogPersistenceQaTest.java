package edu.northeastern.coldstorage.logging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.northeastern.coldstorage.app.AppOptions;
import edu.northeastern.coldstorage.ml.PredictionModel;
import edu.northeastern.coldstorage.sensor.SensorType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Phase 4 QA tests for FR6 (security and audit logging) and the run options: the audit-log
 * persistence defect found in system testing (D-03) and option paths the Phase 3 tests missed.
 */
class AuditLogPersistenceQaTest {

    @TempDir
    Path dir;

    private AuditLogger logger;

    @BeforeEach
    void setUp() {
        logger = AuditLogger.getInstance();
        logger.reset();
    }

    @AfterEach
    void tearDown() {
        logger.reset();
    }

    @Test
    void startingAgainKeepsTheRecordsOfEarlierRuns() throws IOException {
        // Defect D-03: each start used to overwrite logs/audit.log, destroying earlier records.
        Path file = dir.resolve("audit.log");

        logger.writeTo(file);
        logger.log(AuditLogger.SYSTEM, "run 1 started");
        logger.log(AuditLogger.OPERATOR_ACTION, "Silence alarm by web: Alarm silenced");
        logger.reset(); // the program ends

        logger.writeTo(file); // the program starts again
        logger.log(AuditLogger.SYSTEM, "run 2 started");
        logger.close();

        List<String> lines = Files.readAllLines(file);
        assertEquals(3, lines.size());
        assertTrue(lines.get(0).contains("run 1 started"));
        assertTrue(lines.get(1).contains("Silence alarm by web"));
        assertTrue(lines.get(2).contains("run 2 started"));
    }

    @Test
    void eachRunStartsItsOwnHashChain() throws IOException {
        Path file = dir.resolve("audit.log");
        logger.writeTo(file);
        logger.log(AuditLogger.SYSTEM, "run 1 started");
        logger.reset();
        logger.writeTo(file);
        logger.log(AuditLogger.SYSTEM, "run 2 started");
        logger.close();

        List<String> lines = Files.readAllLines(file);
        for (String line : lines) {
            assertTrue(line.startsWith("#1 |"), "sequence restarts per run: " + line);
            assertTrue(line.contains("prev=" + AuditEntry.GENESIS_HASH.substring(0, 12)), line);
        }
        assertTrue(logger.verifyIntegrity());
    }

    @Test
    void existingFileContentIsNeverTruncated() throws IOException {
        Path file = dir.resolve("audit.log");
        Files.writeString(file, "earlier record that must survive\n");

        logger.writeTo(file);
        logger.log(AuditLogger.SYSTEM, "started");
        logger.close();

        List<String> lines = Files.readAllLines(file);
        assertEquals("earlier record that must survive", lines.get(0));
        assertEquals(2, lines.size());
    }

    @Test
    void createsTheLogFolderWhenItIsMissing() throws IOException {
        Path file = dir.resolve("logs").resolve("audit.log");
        logger.writeTo(file);
        logger.log(AuditLogger.SYSTEM, "started");
        logger.close();
        assertTrue(Files.exists(file));
    }

    @Test
    void defaultOptionsMatchAnEmptyCommandLine() {
        AppOptions defaults = AppOptions.defaults();
        AppOptions parsed = AppOptions.parse(new String[0]);
        assertEquals(AppOptions.Mode.BATCH, defaults.getMode());
        assertEquals(parsed.getData(), defaults.getData());
        assertEquals(parsed.getIntervalMillis(), defaults.getIntervalMillis());
        assertEquals(PredictionModel.MOVING_AVERAGE, defaults.getPredictionModel());
        assertEquals(8080, defaults.getPort());
    }

    @Test
    void optionNamesAreCaseInsensitiveWhereDocumented() {
        AppOptions options = AppOptions.parse(new String[] {"--mode=WEB", "--sensor=csv-replay", "--predictor=linear"});
        assertEquals(AppOptions.Mode.WEB, options.getMode());
        assertEquals(SensorType.CSV_REPLAY, options.getSensorType());
        assertEquals(PredictionModel.LINEAR_REGRESSION, options.getPredictionModel());
    }
}
