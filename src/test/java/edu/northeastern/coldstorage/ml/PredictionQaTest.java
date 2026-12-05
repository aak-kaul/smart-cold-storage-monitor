package edu.northeastern.coldstorage.ml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.northeastern.coldstorage.model.ComplianceStatus;
import edu.northeastern.coldstorage.model.Forecast;
import edu.northeastern.coldstorage.model.SensorReading;
import edu.northeastern.coldstorage.model.StorageUnit;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Phase 4 QA tests for FR2 (machine learning analytics): early-warning acceptance checks,
 * edge cases of the prediction models, and the parts of the prediction code that the Phase 3
 * tests did not reach (found with the Phase 4 coverage report).
 */
class PredictionQaTest {

    private static final ComplianceChecker CHECKER = new ComplianceChecker();

    // ---- Acceptance: the forecast warns BEFORE the room leaves the safe range (FR2 objective) ----

    @Test
    void linearModelWarnsBeforeASteadilyWarmingRoomLeavesTheSafeRange() {
        // Every reading so far is still COMPLIANT (2.0-4.0 C), but the room warms 0.2 C per reading.
        StorageUnit unit = unitWith(3.0, 3.2, 3.4, 3.6, 3.8, 4.0);
        assertEquals(ComplianceStatus.COMPLIANT, unit.getCurrentStatus());

        Forecast forecast = new TemperatureForecaster(CHECKER, new LinearRegressionPredictor(), 3)
                .forecast(unit).orElseThrow();

        assertEquals(4.6, forecast.predictedTemperature(), 1e-9);
        assertEquals(ComplianceStatus.WARNING, forecast.predictedStatus());
        assertTrue(forecast.isRiskPredicted(), "operators are warned before any unsafe reading arrives");
    }

    @Test
    void stableRoomIsNotFlaggedAsAtRisk() {
        StorageUnit unit = unitWith(3.0, 3.1, 2.9, 3.0, 3.1, 2.9);
        for (PredictionModel model : PredictionModel.values()) {
            Forecast forecast = new TemperatureForecaster(CHECKER, model.create(), 3).forecast(unit).orElseThrow();
            assertFalse(forecast.isRiskPredicted(), model + " should not raise a false alarm");
        }
    }

    @Test
    void movingAverageIsLessFooledByOneNoisySpikeThanLinearRegression() {
        List<Double> history = new ArrayList<>(List.of(3.0, 3.0, 3.0, 3.0, 3.0, 3.0, 3.0, 3.0, 3.0, 3.0, 3.0));
        history.add(15.0); // one faulty reading at the end
        double movingAverage = new MovingAveragePredictor().predict(history, 3);
        double linear = new LinearRegressionPredictor().predict(history, 3);
        assertEquals(5.0, movingAverage, 1e-9);
        assertTrue(linear > movingAverage, "the trend line over-reacts to the last spike");
    }

    // ---- Edge cases ----

    @Test
    void sharedValidationRejectsMissingHistoryAndBadSteps() {
        assertThrows(IllegalArgumentException.class, () -> TemperaturePredictor.validate(null, 1));
        assertThrows(IllegalArgumentException.class, () -> TemperaturePredictor.validate(List.of(), 1));
        assertThrows(IllegalArgumentException.class, () -> TemperaturePredictor.validate(List.of(3.0), 0));
        TemperaturePredictor.validate(List.of(3.0), 1); // valid input: no exception
    }

    @Test
    void modelsRejectBadInput() {
        for (PredictionModel model : PredictionModel.values()) {
            Predictor predictor = model.create();
            assertThrows(IllegalArgumentException.class, () -> predictor.predict(List.of(), 1));
            assertThrows(IllegalArgumentException.class, () -> predictor.predict(List.of(3.0, 3.5), 0));
        }
        assertThrows(IllegalArgumentException.class, () -> new MovingAveragePredictor(0));
    }

    @Test
    void customPredictorGetsTheDefaultMinimumHistory() {
        TemperaturePredictor lastValue = new TemperaturePredictor() {
            @Override
            public String getName() {
                return "Last value";
            }

            @Override
            public double predict(List<Double> history, int stepsAhead) {
                return history.get(history.size() - 1);
            }
        };
        assertEquals(1, lastValue.minimumHistory());
        PredictionService service = new PredictionService(lastValue, CHECKER, 5);
        service.recordAll(readings("Cold_Storage_A", 3.0, 4.5));
        assertEquals(4.5, service.predict("Cold_Storage_A", 1).getAsDouble(), 1e-9);
    }

    @Test
    void recordAllKeepsOnlyTheMostRecentHistory() {
        PredictionService service = new PredictionService(new MovingAveragePredictor(), CHECKER, 3);
        service.recordAll(readings("Cold_Storage_A", 1.0, 2.0, 3.0, 4.0, 5.0));
        assertEquals(3, service.getHistoryCount("Cold_Storage_A"));
        assertEquals(4.0, service.predict("Cold_Storage_A", 1).getAsDouble(), 1e-9); // average of 3, 4, 5
        assertEquals(ComplianceStatus.COMPLIANT, service.predictStatus("Cold_Storage_A", 1).orElseThrow());
    }

    @Test
    void modelsDescribeThemselvesAndCompareByWindow() {
        MovingAveragePredictor movingAverage = new MovingAveragePredictor(6);
        LinearRegressionPredictor linear = new LinearRegressionPredictor();

        assertEquals(6, movingAverage.getWindow());
        assertTrue(movingAverage.toString().contains("last 6 readings"));
        assertTrue(linear.toString().startsWith("Linear regression"));
        assertEquals(new MovingAveragePredictor(6), movingAverage);
        assertEquals(new MovingAveragePredictor(6).hashCode(), movingAverage.hashCode());
        assertNotEquals(new MovingAveragePredictor(4), movingAverage);
        assertEquals(new LinearRegressionPredictor(), linear);
        assertEquals(new LinearRegressionPredictor().hashCode(), linear.hashCode());
        assertNotEquals(linear, movingAverage);
    }

    @Test
    void modelChoicesHaveKeysAndDisplayNames() {
        assertEquals("linear", PredictionModel.LINEAR_REGRESSION.getKey());
        assertEquals("Moving average", PredictionModel.MOVING_AVERAGE.getDisplayName());
        assertEquals(PredictionModel.LINEAR_REGRESSION, PredictionModel.fromName("  Linear Regression "));
        assertThrows(IllegalArgumentException.class, () -> PredictionModel.fromName("neural-net"));
    }

    private static StorageUnit unitWith(double... temperatures) {
        StorageUnit unit = new StorageUnit("Cold_Storage_A");
        for (SensorReading r : readings("Cold_Storage_A", temperatures)) {
            unit.record(r, CHECKER.classify(r));
        }
        return unit;
    }

    private static List<SensorReading> readings(String room, double... temperatures) {
        List<SensorReading> list = new ArrayList<>();
        for (int i = 0; i < temperatures.length; i++) {
            list.add(new SensorReading(i + 1, room, LocalDateTime.of(2024, 1, 1, 0, 0).plusHours(i),
                    temperatures[i], 80.0));
        }
        return list;
    }
}
