package server.admin;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;

import common.admin.Limit;
import common.signaling.SignalException;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.TreeMap;

class AdminPolicyTest {
    @Test
    void imageReaderValidatesBothLogoFormatsAndRejectsInvalidDimensions() throws Exception {
        for (String format : java.util.List.of("png", "jpeg")) {
            for (int width : new int[] {1600, 1601}) {
                var image = new java.awt.image.BufferedImage(width, 8, java.awt.image.BufferedImage.TYPE_INT_RGB);
                var out = new java.io.ByteArrayOutputStream();
                assertTrue(javax.imageio.ImageIO.write(image, format, out));
                var patch = new JsonObject();
                patch.addProperty("logo", java.util.Base64.getEncoder().encodeToString(out.toByteArray()));
                if (width == 1600) AdminPolicy.validate(patch);
                else assertEquals("INVALID_IMAGE", assertThrows(SignalException.class,
                        () -> AdminPolicy.validate(patch)).code());
            }
        }
        assertThrows(SignalException.class, () -> AdminPolicy.checkImage("YWJj"));
    }

    @Test
    void rejectUnsafeSettingsAndInvalidMaintenanceWindows() throws Exception {
        var patch = new JsonObject();
        patch.addProperty("mode", "BLOCK");
        assertThrows(SignalException.class, () -> AdminPolicy.validate(patch));
        patch.addProperty("notice", "Nâng cấp");
        patch.addProperty("start", "2027-01-31T21:00:00Z");
        patch.addProperty("end", "2027-01-31T20:00:00Z");
        assertThrows(SignalException.class, () -> AdminPolicy.validate(patch));
        patch.addProperty("end", "2027-01-31T22:00:00Z");
        for (var k : Limit.values()) {
            patch.addProperty(k.name(), k.max + 1);
            assertThrows(SignalException.class, () -> AdminPolicy.validate(patch));
            patch.addProperty(k.name(), k.initial);
        }
        AdminPolicy.validate(patch);
        patch.addProperty("admin", true);
        assertThrows(SignalException.class, () -> AdminPolicy.validate(patch));
    }

    @Test
    void growthIncludesEmptyPeriodsAndMondayWeeksAcrossYearBoundary() {
        var days = new TreeMap<LocalDate, Long>();
        var today = LocalDate.parse("2027-01-01");
        days.put(today, 7L);
        days.put(today.minusDays(4), 9L);
        days.put(today.minusDays(5), 11L);
        var weeks = Dashboard.series(days, today, "WEEK");
        assertEquals(16, weeks.get(7).getAsJsonObject().get("count").getAsInt());
        assertEquals(11, weeks.get(6).getAsJsonObject().get("count").getAsInt());
        for (var unit : java.util.List.of("MONTH", "YEAR")) {
            var periods = Dashboard.series(days, today, unit);
            assertEquals(7, periods.get(7).getAsJsonObject().get("count").getAsInt());
            assertEquals(20, periods.get(6).getAsJsonObject().get("count").getAsInt());
            assertEquals(0, periods.get(5).getAsJsonObject().get("count").getAsInt());
        }
    }
}
