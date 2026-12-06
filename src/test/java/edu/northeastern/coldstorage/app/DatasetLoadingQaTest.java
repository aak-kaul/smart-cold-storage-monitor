package edu.northeastern.coldstorage.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.northeastern.coldstorage.data.ColdStorageDataReader;
import edu.northeastern.coldstorage.model.SensorReading;
import edu.northeastern.coldstorage.sensor.SensorSimulator;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Phase 4 QA tests for FR1: sensor data ingestion and real-time simulation,
 * plus throughput and concurrency checks. Owner: Togzhan Usseiin.
 *
 * <p>The D-01 and D-02 tests fail on the Phase 3 code and pass after the fixes
 * in {@link MonitoringSystem#loadReadings()}.
 */
class DatasetLoadingQaTest {

    private static final String HEADER = "id,room_id,noted_date,temp,humidity\n";

    @TempDir
    Path tempDir;

    private final ByteArrayOutputStream output = new ByteArrayOutputStream();

    private MonitoringSystem systemFor(String... args) {
        return new MonitoringSystem(AppOptions.parse(args),
                new PrintStream(output, true, StandardCharsets.UTF_8));
    }

    private String printed() {
        return output.toString(StandardCharsets.UTF_8);
    }

    private Path writeCsv(String name, String content) throws IOException {
        Path file = tempDir.resolve(name);
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    /** Builds a valid CSV with {@code perRoom} readings for each of three rooms. */
    private static String validCsv(int perRoom) {
        StringBuilder csv = new StringBuilder(HEADER);
        String[] rooms = {"Cold_Storage_A", "Cold_Storage_B", "Cold_Storage_C"};
        LocalDateTime start = LocalDateTime.of(2024, 1, 1, 0, 0);
        int id = 1;
        for (int i = 0; i < perRoom; i++) {
            for (String room : rooms) {
                csv.append(id++).append(',')
                        .append(room).append(',')
                        .append(start.plusHours(i).format(ColdStorageDataReader.TIMESTAMP_FORMAT)).append(',')
                        .append(3.0 + (i % 5) * 0.5).append(',')
                        .append("80.0\n");
            }
        }
        return csv.toString();
    }

    // ---------- D-01: dataset with no valid rows ----------

    @Test
    void datasetWithOnlyInvalidRowsGivesClearError() throws IOException {
        Path file = writeCsv("all_bad.csv", HEADER
                + "1,Cold_Storage_A,not-a-date,3.0,80.0\n"
                + "2,Cold_Storage_A,2024-01-01 01:00:00,abc,80.0\n");
        MonitoringSystem system = systemFor("--data=" + file);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, system::loadReadings);
        assertTrue(e.getMessage().contains("No valid readings"), e.getMessage());
        assertTrue(e.getMessage().contains("2 invalid rows skipped"), e.getMessage());
    }

    @Test
    void headerOnlyDatasetGivesClearError() throws IOException {
        Path file = writeCsv("header_only.csv", HEADER);
        MonitoringSystem system = systemFor("--data=" + file);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, system::loadReadings);
        assertTrue(e.getMessage().contains("No valid readings"), e.getMessage());
    }

    // ---------- D-02: mistyped --data path ----------

    @Test
    void mistypedDataPathNamesThePathAndBothPlacesChecked() {
        Path typo = tempDir.resolve("IoT_typo.csv");
        MonitoringSystem system = systemFor("--data=" + typo);

        IOException e = assertThrows(IOException.class, system::loadReadings);
        String message = e.getMessage();
        assertTrue(message.contains(typo.toAbsolutePath().toString()), message);
        assertTrue(message.contains("src/main/resources"), message);
        assertFalse(message.contains("on classpath"), message);
    }

    // ---------- FR1: CSV ingestion ----------

    @Test
    void csvFileOnDiskIsLoaded() throws IOException {
        Path file = writeCsv("small.csv", validCsv(10));

        List<SensorReading> readings = systemFor("--data=" + file).loadReadings();

        assertEquals(30, readings.size());
        assertTrue(printed().contains("Loaded 30 readings"), printed());
    }

    @Test
    void bundledIotDatasetLoadsCompletely() throws IOException {
        List<SensorReading> readings = systemFor("--data=IoT.csv").loadReadings();

        assertEquals(4977, readings.size());
        assertTrue(printed().contains("0 invalid rows skipped"), printed());
    }

    @Test
    void bundledHighFrequencyDatasetLoadsCompletely() throws IOException {
        List<SensorReading> readings = systemFor("--data=cold_storage_high_frequency.csv").loadReadings();

        assertEquals(10075, readings.size());
    }

    // ---------- FR1: live simulation, interval, concurrency ----------

    @Test
    void liveSimulationDeliversEveryReadingFromAllRoomThreads() throws Exception {
        Path file = writeCsv("live.csv", validCsv(20));
        MonitoringSystem system = systemFor("--data=" + file, "--interval=5");
        List<SensorReading> readings = system.loadReadings();

        SensorSimulator simulator = system.startSimulation(readings);
        simulator.awaitCompletion(10, TimeUnit.SECONDS);
        simulator.stop();

        // 3 sensor threads x 20 readings: nothing lost or counted twice.
        assertEquals(60, system.getController().buildReport().getTotalReadings());
    }

    @Test
    void simulationRespectsAdjustableInterval() throws Exception {
        Path file = writeCsv("interval.csv", validCsv(5));
        MonitoringSystem system = systemFor("--data=" + file, "--interval=50");
        List<SensorReading> readings = system.loadReadings();

        long start = System.nanoTime();
        SensorSimulator simulator = system.startSimulation(readings);
        simulator.awaitCompletion(10, TimeUnit.SECONDS);
        simulator.stop();
        long elapsedMillis = (System.nanoTime() - start) / 1_000_000;

        // 5 readings per sensor at 50 ms means at least 4 waits of 50 ms.
        assertTrue(elapsedMillis >= 150, "finished too fast: " + elapsedMillis + " ms");
        assertEquals(15, system.getController().buildReport().getTotalReadings());
    }

    // ---------- NFR: throughput ----------

    @Test
    void ingestionMeetsThroughputTarget() throws IOException {
        ColdStorageDataReader reader = new ColdStorageDataReader();

        long start = System.nanoTime();
        List<SensorReading> readings = reader.readFromResource("IoT.csv");
        double seconds = (System.nanoTime() - start) / 1e9;
        double perSecond = readings.size() / seconds;

        assertTrue(perSecond >= 100, "readings per second: " + perSecond);
    }
}
