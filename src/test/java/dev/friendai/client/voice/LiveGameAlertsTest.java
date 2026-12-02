package dev.friendai.client.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class LiveGameAlertsTest {
    private final LiveGameAlerts alerts = new LiveGameAlerts();

    @Test
    void lowHealthTriggersOnlyBelowThirtyPercentAndRearmsWhenRecovered() {
        assertNull(alerts.observe(true, false, 6, 20, -1_000));
        assertEquals("low_health", alerts.observe(true, false, 5, 20, -900));
        assertNull(alerts.observe(true, false, 4, 20, 15_000));
        assertNull(alerts.observe(true, false, 8, 20, 15_100));
        assertEquals("low_health", alerts.observe(true, false, 5, 20, 15_200));
    }

    @Test
    void fireTakesPriorityAndSharesTheCooldownWithoutRepeating() {
        assertEquals("on_fire", alerts.observe(true, true, 4, 20, 0));
        assertNull(alerts.observe(true, true, 4, 20, 14_999));
        assertEquals("low_health", alerts.observe(true, true, 4, 20, 15_000));
        assertNull(alerts.observe(true, true, 4, 20, 31_000));
        assertNull(alerts.observe(true, false, 4, 20, 31_100));
        assertEquals("on_fire", alerts.observe(true, true, 4, 20, 31_200));
    }

    @Test
    void endingLiveOrChangingWorldAllowsTheCurrentHazardInTheNextSession() {
        assertEquals("on_fire", alerts.observe(true, true, 20, 20, 0));
        assertNull(alerts.observe(false, true, 20, 20, 500));
        assertEquals("on_fire", alerts.observe(true, true, 20, 20, 1_000));

        alerts.reset();
        assertEquals("on_fire", alerts.observe(true, true, 20, 20, 1_500));
    }
}
