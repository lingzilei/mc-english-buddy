package dev.friendai.features.social;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.social.Happening.Kind;
import org.junit.jupiter.api.Test;

class ConversationCadenceTest {
    @Test
    void bothSpeakersResetTheEightSecondQuietWindowAndIdleNeedsAMinute() {
        var pace = new ConversationCadence();
        var frequency = ProactiveChatFrequency.CHATTY;
        assertFalse(pace.maySpeak(frequency, 0, null, false));

        pace.ownerSpoke(4_000);
        assertFalse(pace.maySpeak(frequency, 4_159, Kind.ADVANCEMENT, false));
        assertTrue(pace.maySpeak(frequency, 4_160, Kind.ADVANCEMENT, false));
        pace.companionSpoke(5_000);
        assertFalse(pace.maySpeak(frequency, 5_159, Kind.LOW_HEALTH, true));
        assertTrue(pace.maySpeak(frequency, 5_160, Kind.LOW_HEALTH, true));
        assertFalse(pace.maySpeak(frequency, 6_199, null, false));
        assertTrue(pace.maySpeak(frequency, 6_200, null, false));
    }

    @Test
    void intervalsAndEnabledTriggersDependOnFrequency() {
        assertEquals(7_200, ProactiveChatFrequency.QUIET.minIntervalTicks());
        assertEquals(9_600, ProactiveChatFrequency.QUIET.maxIntervalTicks());
        assertEquals(6, ProactiveChatFrequency.QUIET.hourlyLimit());
        assertEquals(3_600, ProactiveChatFrequency.NORMAL.minIntervalTicks());
        assertEquals(6_000, ProactiveChatFrequency.NORMAL.maxIntervalTicks());
        assertEquals(12, ProactiveChatFrequency.NORMAL.hourlyLimit());
        assertEquals(1_800, ProactiveChatFrequency.CHATTY.minIntervalTicks());
        assertEquals(3_600, ProactiveChatFrequency.CHATTY.maxIntervalTicks());
        assertEquals(24, ProactiveChatFrequency.CHATTY.hourlyLimit());
        for (var frequency : ProactiveChatFrequency.values()) {
            var pace = new ConversationCadence();
            assertFalse(pace.maySpeak(frequency, 0, null, false));
            assertFalse(pace.maySpeak(frequency, frequency.minIntervalTicks() - 1, null, false));
            assertEquals(
                    frequency != ProactiveChatFrequency.QUIET,
                    pace.maySpeak(frequency, frequency.maxIntervalTicks(), null, false));
            assertEquals(frequency != ProactiveChatFrequency.QUIET, pace.maySpeak(frequency, 10_000, Kind.DUSK, false));
            assertEquals(
                    frequency != ProactiveChatFrequency.QUIET, pace.maySpeak(frequency, 10_000, Kind.STRUCTURE, false));
            assertEquals(
                    frequency == ProactiveChatFrequency.CHATTY, pace.maySpeak(frequency, 10_000, Kind.IDLE, false));
            assertTrue(pace.maySpeak(frequency, 10_000, Kind.HUNGER, false));
        }
    }

    @Test
    void sameSituationHasItsOwnCooldownAndOnlyDangerCanSpeakInCombat() {
        var pace = new ConversationCadence();
        var frequency = ProactiveChatFrequency.CHATTY;
        assertFalse(pace.maySpeak(frequency, 0, Kind.DUSK, true));
        assertFalse(pace.maySpeak(frequency, 0, Kind.HUNGER, true));
        assertFalse(pace.maySpeak(frequency, 0, null, true));
        assertTrue(pace.maySpeak(frequency, 0, Kind.LOW_HEALTH, true));

        pace.recordAttempt(0, Kind.LOW_HEALTH);
        assertFalse(pace.maySpeak(frequency, 1_799, Kind.LOW_HEALTH, true));
        assertTrue(pace.maySpeak(frequency, 1_800, Kind.LOW_HEALTH, true));
        pace.recordAttempt(1_800, Kind.HUNGER);
        assertFalse(pace.maySpeak(frequency, 2_099, Kind.LOW_HEALTH, true));
        assertTrue(pace.maySpeak(frequency, 2_100, Kind.LOW_HEALTH, true));
        assertFalse(pace.maySpeak(frequency, 2_999, Kind.ADVANCEMENT, false));
        assertTrue(pace.maySpeak(frequency, 3_000, Kind.ADVANCEMENT, false));
        assertFalse(pace.maySpeak(frequency, 5_399, Kind.HUNGER, false));
        assertTrue(pace.maySpeak(frequency, 5_400, Kind.HUNGER, false));
    }

    @Test
    void evenSilentAttemptsExhaustEachRollingHourBudget() {
        for (var frequency : ProactiveChatFrequency.values()) {
            var pace = new ConversationCadence();
            for (int i = 0; i < frequency.hourlyLimit(); i++) {
                int tick = 1_800 * i;
                assertTrue(pace.maySpeak(frequency, tick, Kind.LOW_HEALTH, true));
                pace.recordAttempt(tick, Kind.LOW_HEALTH);
            }
            assertFalse(pace.maySpeak(frequency, 71_999, Kind.LOW_HEALTH, true));
            assertTrue(pace.maySpeak(frequency, 72_000, Kind.LOW_HEALTH, true));
        }
    }

    @Test
    void idleChatWaitsForWorkReportsAndAnOwnerReplyReenablesQuestions() {
        var pace = new ConversationCadence();
        var frequency = ProactiveChatFrequency.CHATTY;
        pace.maySpeak(frequency, 0, null, false);
        pace.workReported(4_000);
        assertFalse(pace.maySpeak(frequency, 4_199, null, false));
        assertTrue(pace.maySpeak(frequency, 4_200, null, false));

        pace.questionDelivered();
        pace.companionSpoke(4_201);
        assertFalse(pace.mayAskQuestion());
        pace.ownerSpoke(4_202);
        assertTrue(pace.mayAskQuestion());
    }
}
