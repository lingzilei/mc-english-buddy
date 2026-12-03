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

    private static final int INTERVAL = 3_000;

    @Test
    void coachingWaitsOneIntervalThenRepeatsOnlyEveryInterval() {
        var pace = new ConversationCadence();
        var frequency = ProactiveChatFrequency.CHATTY;
        assertFalse(pace.mayCoach(frequency, 0, INTERVAL, 12, false), "the first look waits one interval");
        assertFalse(pace.mayCoach(frequency, INTERVAL - 1, INTERVAL, 12, false));
        assertTrue(pace.mayCoach(frequency, INTERVAL, INTERVAL, 12, false));
        pace.recordCoach(INTERVAL);
        assertFalse(pace.mayCoach(frequency, 2 * INTERVAL - 1, INTERVAL, 12, false));
        assertTrue(pace.mayCoach(frequency, 2 * INTERVAL, INTERVAL, 12, false));
    }

    @Test
    void aLookThatCannotStartWaitsAnIntervalAndLeavesSmallTalkAlone() {
        var pace = new ConversationCadence();
        var frequency = ProactiveChatFrequency.CHATTY;
        assertFalse(pace.maySpeak(frequency, 0, null, false));
        pace.mayCoach(frequency, 0, INTERVAL, 12, false);
        assertTrue(pace.mayCoach(frequency, INTERVAL, INTERVAL, 12, false));
        pace.coachSkipped(INTERVAL);
        assertFalse(pace.mayCoach(frequency, INTERVAL + 20, INTERVAL, 12, false), "no look is due after a skip");
        assertTrue(pace.maySpeak(frequency, 3_600, null, false), "small talk keeps its own pace");
        assertTrue(
                pace.mayCoach(frequency, 2 * INTERVAL, INTERVAL, 12, false), "the next look comes an interval later");
    }

    @Test
    void dangerOrAnyoneSpeakingRecentlyPostponesCoaching() {
        var pace = new ConversationCadence();
        var frequency = ProactiveChatFrequency.CHATTY;
        pace.mayCoach(frequency, 0, INTERVAL, 12, false);
        assertFalse(pace.mayCoach(frequency, INTERVAL, INTERVAL, 12, true), "danger comes first");

        pace.ownerSpoke(INTERVAL);
        assertFalse(
                pace.mayCoach(frequency, INTERVAL + ConversationCadence.COACH_QUIET_TICKS - 1, INTERVAL, 12, false));
        assertTrue(pace.mayCoach(frequency, INTERVAL + ConversationCadence.COACH_QUIET_TICKS, INTERVAL, 12, false));

        pace.companionSpoke(2 * INTERVAL);
        assertFalse(pace.mayCoach(frequency, 2 * INTERVAL + 1, INTERVAL, 12, false), "the companion just spoke");
        pace.workReported(3 * INTERVAL);
        assertFalse(pace.mayCoach(frequency, 3 * INTERVAL + 1, INTERVAL, 12, false), "work was just reported");
    }

    @Test
    void coachingNeverStacksOnAnotherOpening() {
        var pace = new ConversationCadence();
        var frequency = ProactiveChatFrequency.CHATTY;
        pace.mayCoach(frequency, 0, INTERVAL, 12, false);
        pace.recordAttempt(INTERVAL, Kind.ADVANCEMENT);
        assertFalse(pace.mayCoach(frequency, INTERVAL + 1_199, INTERVAL, 12, false), "news was just raised");
        assertTrue(pace.mayCoach(frequency, INTERVAL + 1_200, INTERVAL, 12, false));
        pace.recordCoach(INTERVAL + 1_200);
        assertFalse(
                pace.maySpeak(frequency, INTERVAL + 1_300, Kind.ADVANCEMENT, false),
                "a coaching line also holds back the next news");
        assertTrue(pace.maySpeak(frequency, INTERVAL + 2_400, Kind.ADVANCEMENT, false), "one news gap later");
        assertTrue(pace.maySpeak(frequency, INTERVAL + 1_300, Kind.LOW_HEALTH, false), "danger never waits for a look");
    }

    @Test
    void aLookHoldsSmallTalkOneNewsGapButDoesNotRestartItsInterval() {
        var pace = new ConversationCadence();
        var frequency = ProactiveChatFrequency.CHATTY;
        assertFalse(pace.maySpeak(frequency, 0, null, false));
        pace.recordCoach(4_000);
        assertFalse(pace.maySpeak(frequency, 5_199, null, false), "small talk waits one news gap after a look");
        assertTrue(pace.maySpeak(frequency, 5_200, null, false), "and then keeps its own interval");
    }

    @Test
    void coachingHasItsOwnHourlyCapAndSharesTheProactiveCap() {
        var pace = new ConversationCadence();
        var frequency = ProactiveChatFrequency.CHATTY;
        long tick = 0;
        pace.mayCoach(frequency, tick, INTERVAL, 2, false);
        for (int i = 0; i < 2; i++) {
            tick += INTERVAL;
            assertTrue(pace.mayCoach(frequency, tick, INTERVAL, 2, false), "look " + i);
            pace.recordCoach(tick);
        }
        assertFalse(pace.mayCoach(frequency, tick + INTERVAL, INTERVAL, 2, false), "two looks an hour at most");
        assertTrue(pace.mayCoach(frequency, INTERVAL + 72_000, INTERVAL, 2, false), "the hour rolls over");
        assertFalse(pace.mayCoach(frequency, INTERVAL + 72_000, INTERVAL, 0, false), "a zero cap is off");

        var shared = new ConversationCadence();
        var quiet = ProactiveChatFrequency.QUIET;
        shared.mayCoach(quiet, 0, INTERVAL, 60, false);
        for (int i = 1; i <= quiet.hourlyLimit(); i++) shared.recordAttempt(i * 1_200L, Kind.HUNGER);
        assertFalse(
                shared.mayCoach(quiet, quiet.hourlyLimit() * 1_200L + INTERVAL, INTERVAL, 60, false),
                "the shared proactive cap also binds the guide");
    }
}
