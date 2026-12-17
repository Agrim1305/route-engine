package routeengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PlantedBugsTest {
    @Test
    void onlyAFailingTestCountsAsCatchingABug() {
        assertTrue(PlantedBugs.caught(1, "[ERROR] Tests run: 6, Failures: 2, Errors: 0, Skipped: 0"));
        assertTrue(PlantedBugs.caught(1, "[ERROR] Tests run: 6, Failures: 0, Errors: 1, Skipped: 0"));
        assertFalse(PlantedBugs.caught(0, "Tests run: 6, Failures: 0, Errors: 0, Skipped: 0"));
        assertFalse(PlantedBugs.caught(1, "[ERROR] COMPILATION ERROR"), "a typo in the bug is not a catch");
        assertFalse(PlantedBugs.caught(1, "[ERROR] Could not resolve dependencies"));
    }

    @Test
    void refusesToPlantABugWhoseTargetHasMovedOrIsAmbiguous() {
        assertEquals("int b = 2;", PlantedBugs.plant("int b = 1;", "= 1;", "= 2;"));
        assertThrows(IllegalStateException.class, () -> PlantedBugs.plant("a", "x", "y"));
        assertThrows(IllegalStateException.class, () -> PlantedBugs.plant("x x", "x", "y"));
    }
}
