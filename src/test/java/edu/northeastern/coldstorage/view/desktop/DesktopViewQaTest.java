package edu.northeastern.coldstorage.view.desktop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import edu.northeastern.coldstorage.ml.ComplianceChecker;
import edu.northeastern.coldstorage.model.Alert;
import edu.northeastern.coldstorage.model.ComplianceStatus;
import edu.northeastern.coldstorage.model.SensorReading;
import edu.northeastern.coldstorage.model.StorageUnit;
import java.time.LocalDateTime;
import java.util.List;
import javax.swing.JLabel;
import javax.swing.JTable;
import org.junit.jupiter.api.Test;

/**
 * Phase 4 QA tests for the desktop dashboard (FR5 visual alarms, usability NFR: colour plus
 * text label). They need no screen, so they run on any machine, including headless CI.
 */
class DesktopViewQaTest {

    private final StatusCellRenderer renderer = new StatusCellRenderer();
    private final JTable table = new JTable();

    @Test
    void everyStatusShowsItsTextLabelAndTrafficLightColour() {
        for (ComplianceStatus status : ComplianceStatus.values()) {
            JLabel cell = render(status, false);
            assertEquals(status.getLabel(), cell.getText(), "status is readable without colour");
            assertEquals(StatusCellRenderer.backgroundFor(status), cell.getBackground());
        }
    }

    @Test
    void selectedRowKeepsTheTableSelectionColour() {
        JLabel cell = render(ComplianceStatus.NON_COMPLIANT, true);
        assertEquals("NON-COMPLIANT", cell.getText());
        assertNotEquals(StatusCellRenderer.RED, cell.getBackground());
    }

    @Test
    void missingAndPlainValuesAreShownAsText() {
        assertEquals("–", render(null, false).getText());
        JLabel plain = render("3.50", false);
        assertEquals("3.50", plain.getText());
        assertEquals(table.getBackground(), plain.getBackground());
    }

    @Test
    void roomTableShowsEveryStatisticColumn() {
        StorageUnit unit = new StorageUnit("Cold_Storage_A");
        ComplianceChecker checker = new ComplianceChecker();
        double[] temps = {2.0, 4.0, 6.0};
        for (int i = 0; i < temps.length; i++) {
            SensorReading r = new SensorReading(i, "Cold_Storage_A", LocalDateTime.of(2024, 1, 1, i, 0), temps[i], 80);
            unit.record(r, checker.classify(r));
        }
        RoomTableModel model = new RoomTableModel();
        model.setData(List.of(unit), List.of());

        assertEquals("4.00", model.getValueAt(0, 3)); // mean
        assertEquals("1.63", model.getValueAt(0, 4)); // population standard deviation
        assertEquals("2.00", model.getValueAt(0, 5)); // min
        assertEquals("6.00", model.getValueAt(0, 6)); // max
        assertThrows(IllegalArgumentException.class, () -> model.getValueAt(0, 99));
    }

    @Test
    void alertTableShowsRoomAndStatusColumns() {
        Alert alert = new Alert(new SensorReading(7, "Cold_Storage_B", LocalDateTime.of(2024, 1, 1, 0, 0), 9.0, 80),
                ComplianceStatus.NON_COMPLIANT);
        AlertTableModel model = new AlertTableModel();
        model.setAlerts(List.of(alert));

        assertEquals(5, model.getColumnCount());
        assertEquals("Cold_Storage_B", model.getValueAt(0, 1));
        assertEquals(ComplianceStatus.NON_COMPLIANT, model.getValueAt(0, AlertTableModel.STATUS_COLUMN));
        assertThrows(IllegalArgumentException.class, () -> model.getValueAt(0, 99));
    }

    private JLabel render(Object value, boolean selected) {
        return (JLabel) renderer.getTableCellRendererComponent(table, value, selected, false, 0, 0);
    }
}
