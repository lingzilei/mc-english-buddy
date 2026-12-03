package dev.friendai.features.social;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CoachRecheckTest {
    private static final long RECHECK = 24_000;

    @Test
    void aSilentLookAtUnchangedProgressIsSkippedUntilTheRecheck() {
        var recheck = new CoachRecheck<>("wood", 0);
        recheck.stayedSilent();

        assertTrue(recheck.skip("wood", 3_000, RECHECK), "nothing changed since a silent look");
        assertFalse(recheck.skip("wood, crafting table", 3_000, RECHECK), "new progress is worth a look");
        assertFalse(recheck.skip("wood", RECHECK, RECHECK), "after the recheck interval the guide asks again");
    }

    @Test
    void onlyAnExplicitlySilentLookCanSuppressAnotherRequest() {
        var recheck = new CoachRecheck<>("wood", 0);
        assertFalse(recheck.skip("wood", 3_000, RECHECK), "a failed or unfinished look cannot hold up the next one");
    }
}
