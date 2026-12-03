package dev.friendai.client.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import dev.friendai.agent.turn.LiveVoiceTurn;
import dev.friendai.testutil.MockHttpServer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LiveBridgeClientTest {
    private final MicCapture mic = new MicCapture();

    @org.junit.jupiter.api.AfterEach
    void clearHud() {
        mic.close();
        VoiceState.releaseLiveMicrophone();
        VoiceState.clearLiveDisconnect();
        VoiceState.set(VoiceState.Kind.IDLE, null);
    }

    @Test
    void waitsForConfirmedReleaseAfterTheBrowserLeaseExpires() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            var muted = new AtomicBoolean();
            var client = new LiveBridgeClient(server.baseUri(), "test-control-token", mic, muted::set);
            server.enqueue(409, "{\"error\":\"arm_browser_first\",\"mic_released\":false}");
            for (int attempt = 0; attempt < 40; attempt++) {
                server.enqueue(200, "{\"phase\":\"error\",\"requested\":false,\"mic_released\":false}");
            }
            client.open(0);
            assertTrue(muted.get());
            for (int step = 0; step < 40; step++) {
                client.tick(step * 400L);
                assertTrue(client.audioMayStillBeActive(), "Expiry alone cannot confer mic ownership");
                Thread.sleep(10);
            }
            for (int attempt = 0; attempt < 5; attempt++) {
                server.enqueue(200, "{\"phase\":\"idle\",\"requested\":false,\"mic_released\":true}");
            }
            for (int step = 40; step < 160 && client.audioMayStillBeActive(); step++) {
                client.tick(step * 400L);
                Thread.sleep(10);
            }
            assertFalse(client.audioMayStillBeActive());
            assertFalse(muted.get());
        }
    }

    @Test
    void cloudCaptionIsShownOnlyDuringTheLiveSession() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            var client = new LiveBridgeClient(server.baseUri(), "test-control-token", mic, ignored -> {});
            server.enqueue(200, """
                    {"phase":"connecting","requested":true,"generation":3,"mic_released":false}
                    """);
            server.enqueue(200, """
                    {"phase":"live","requested":true,"generation":3,"mic_released":false,"caption":"Ready?"}
                    """);
            client.open(0);
            for (int attempt = 0; attempt < 120 && VoiceState.current().partial() == null; attempt++) {
                client.tick(1000);
                Thread.sleep(10);
            }
            assertEquals("Ready?", VoiceState.current().partial());
            assertNull(VoiceState.current().childCaption(), "older bridges do not supply a player line");
            assertTrue(VoiceState.liveOwnsMicrophone(), "the local wake listener is gated for this state");
            VoiceState.set(VoiceState.Kind.SENT, null);
            assertEquals(VoiceState.Kind.LIVE, VoiceState.current().kind(), "late local status cannot hide Live");
            assertEquals("Ready?", VoiceState.current().partial());
            server.enqueue(200, """
                    {"phase":"idle","requested":false,"generation":3,"mic_released":true,"caption":"Stale"}
                    """);
            client.close();
            for (int attempt = 0; attempt < 120 && client.audioMayStillBeActive(); attempt++) {
                client.tick(1000);
                Thread.sleep(10);
            }
            assertEquals(VoiceState.Kind.IDLE, VoiceState.current().kind());
            assertNull(VoiceState.current().partial());
        }
    }

    @Test
    void playerAndCompanionCaptionsUpdateIndependentlyAndEndWithLive() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            var client = new LiveBridgeClient(
                    server.baseUri(),
                    "test-control-token",
                    mic,
                    (held, live) -> {},
                    () -> 600,
                    (text, duringLive, playback) -> {});
            server.enqueue(200, """
                    {"phase":"live","requested":true,"generation":3,"mic_released":false,
                    "caption":"Ready?","child_caption":"Let's build a house."}
                    """);
            client.open(0);
            await(() -> {
                client.tick(0);
                return client.isLive();
            });
            var firstChild = VoiceState.current().childCaption();
            assertNotNull(firstChild, "first Live response should display the player caption");
            assertEquals("Let's build a house.", firstChild.text());
            assertEquals("Ready?", VoiceState.current().partial());

            server.enqueue(200, """
                    {"phase":"live","requested":true,"generation":3,"mic_released":false,
                    "caption":"","child_caption":"Let's build a house."}
                    """);
            await(() -> {
                client.tick(300);
                return VoiceState.current().partial() == null;
            });
            assertEquals(
                    "Let's build a house.", VoiceState.current().childCaption().text());

            server.enqueue(200, """
                    {"phase":"live","requested":true,"generation":3,"mic_released":false,"caption":"Good idea!"}
                    """);
            await(() -> {
                client.tick(600);
                return "Good idea!".equals(VoiceState.current().partial());
            });
            var fading = VoiceState.current().childCaption();
            assertEquals(
                    0.5f,
                    SpeechCaption.visibleLiveChild(true, fading, 1f, fading.hideAtMillis() - 300)
                            .alpha());
            assertNull(SpeechCaption.visibleLiveChild(false, fading, 1f, fading.hideAtMillis() - 300));
            assertNull(SpeechCaption.visibleLiveChild(true, fading, 1f, fading.hideAtMillis()));
            assertEquals("Good idea!", VoiceState.current().partial());

            server.enqueue(200, """
                    {"phase":"live","requested":true,"generation":3,"mic_released":false,
                    "caption":"Good idea!","child_caption":"Use oak."}
                    """);
            await(() -> {
                client.tick(900);
                var child = VoiceState.current().childCaption();
                return child != null && "Use oak.".equals(child.text());
            });
            server.enqueue(200, """
                    {"phase":"idle","requested":false,"generation":3,"mic_released":true,
                    "caption":"Stale","child_caption":"Stale player text"}
                    """);
            client.close();
            assertNull(VoiceState.current().childCaption());
            await(() -> {
                client.tick(900);
                return !client.audioMayStillBeActive();
            });
            assertEquals(VoiceState.Kind.IDLE, VoiceState.current().kind());
            assertNull(VoiceState.current().childCaption());
        }
    }

    @Test
    void aLateIdleStatusDoesNotReplaceTheLocalRecordingHud() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            var client = new LiveBridgeClient(server.baseUri(), "test-control-token", mic, ignored -> {});
            server.enqueue(200, """
                    {"phase":"live","requested":true,"generation":3,"mic_released":false}
                    """);
            client.open(0);
            await(() -> {
                client.tick(0);
                return client.isLive();
            });
            server.enqueue(200, """
                    {"phase":"stopping","requested":false,"generation":3,"mic_released":true}
                    """);
            server.enqueue(200, """
                    {"phase":"idle","requested":false,"generation":3,"mic_released":true}
                    """);
            client.close();
            await(() -> {
                client.tick(0);
                return !client.audioMayStillBeActive();
            });
            VoiceState.set(VoiceState.Kind.RECORDING, null);
            VoiceState.setPartial("let's find a village");
            await(() -> {
                client.tick(300);
                return !client.engaged();
            });
            assertEquals(VoiceState.Kind.RECORDING, VoiceState.current().kind());
            assertEquals("let's find a village", VoiceState.current().partial());
        }
    }

    @Test
    void publishesGameplayContextOnlyDuringTheConfirmedLiveGeneration() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            var client = new LiveBridgeClient(server.baseUri(), "test-control-token", mic, ignored -> {});
            client.publishGameContext("idle");
            server.enqueue(200, """
                    {"phase":"connecting","requested":true,"generation":7,"mic_released":false}
                    """);
            server.enqueue(200, """
                    {"phase":"live","requested":true,"generation":7,"mic_released":false}
                    """);
            client.open(0);
            client.publishGameContext("connecting");
            for (int attempt = 0; attempt < 120 && !client.isLive(); attempt++) {
                client.tick(300);
                Thread.sleep(10);
            }
            assertTrue(client.isLive());

            server.enqueue(503, "unavailable");
            client.publishGameContext("Health: 14/20.");
            for (int attempt = 0; attempt < 120 && server.requests().size() < 3; attempt++) {
                Thread.sleep(10);
            }
            assertEquals(3, server.requests().size(), "A live snapshot should reach the bridge");
            var request = server.requests().get(2);
            assertEquals("POST", request.method());
            assertEquals("/game-context", request.path());
            assertEquals("Bearer test-control-token", request.header("Authorization"));
            var context = JsonParser.parseString(request.body()).getAsJsonObject();
            assertEquals(7, context.get("generation").getAsInt());
            assertEquals(1, context.get("sequence").getAsInt());
            assertEquals("Health: 14/20.", context.get("summary").getAsString());
            assertTrue(client.isLive(), "A failed context update must not stop voice");

            server.enqueue(200, """
                    {"phase":"idle","requested":false,"generation":7,"mic_released":true}
                    """);
            client.close();
            client.publishGameContext("stopping");
            for (int attempt = 0; attempt < 120 && client.audioMayStillBeActive(); attempt++) {
                client.tick(300);
                Thread.sleep(10);
            }
            assertFalse(client.audioMayStillBeActive());
            assertEquals(
                    1,
                    server.requests().stream()
                            .filter(r -> r.path().equals("/game-context"))
                            .count());
        }
    }

    @Test
    void supervisorOnlyTakesAndReturnsForTheConfirmedLease() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            var client = new LiveBridgeClient(server.baseUri(), "test-control-token", mic, ignored -> {});
            var taken = new ArrayList<LiveSupervisorRequest>();
            client.takeSupervisor(0, taken::add);
            server.enqueue(200, """
                    {"phase":"connecting","requested":true,"generation":7,"mic_released":false}
                    """);
            server.enqueue(200, """
                    {"phase":"live","requested":true,"generation":7,"mic_released":false}
                    """);
            client.open(0);
            client.takeSupervisor(0, taken::add);
            await(() -> {
                client.tick(300);
                return client.isLive();
            });
            server.enqueue(200, """
                    {"request":{"id":"item_game_17","text":"跟着我","context":[{"role":"assistant","text":"Let's go to the cave."}]}}
                    """);
            await(() -> {
                client.takeSupervisor(300, taken::add);
                return !taken.isEmpty();
            });
            assertEquals(3, server.requests().size());
            var take = server.requests().getLast();
            assertEquals("POST", take.method());
            assertEquals("/supervisor-take", take.path());
            assertEquals("Bearer test-control-token", take.header("Authorization"));
            assertEquals(
                    7,
                    JsonParser.parseString(take.body())
                            .getAsJsonObject()
                            .get("generation")
                            .getAsInt());
            assertEquals("跟着我", taken.getFirst().text());
            assertEquals(
                    List.of(new LiveVoiceTurn.Line("assistant", "Let's go to the cave.")),
                    taken.getFirst().turn().context());

            server.enqueue(200, "{\"accepted\":true}");
            taken.getFirst().turn().respond(new LiveVoiceTurn.Result(true, "Following you."));
            await(() -> server.requests().size() == 4);
            var reply = server.requests().getLast();
            assertEquals("/supervisor-result", reply.path());
            assertEquals("Bearer test-control-token", reply.header("Authorization"));
            assertEquals(JsonParser.parseString("""
                    {"generation":7,"id":"item_game_17","status":"completed","text":"Following you."}
                    """), JsonParser.parseString(reply.body()));

            server.enqueue(200, """
                    {"phase":"idle","requested":false,"generation":7,"mic_released":true}
                    """);
            client.close();
            assertFalse(taken.getFirst().leaseIsCurrent().getAsBoolean());
            client.takeSupervisor(600, taken::add);
            await(() -> server.requests().size() >= 5);
            assertEquals(
                    List.of("/control", "/status", "/supervisor-take", "/supervisor-result", "/control"),
                    server.requests().stream()
                            .map(MockHttpServer.RecordedRequest::path)
                            .toList());
        }
    }

    @Test
    void closingLiveDiscardsARequestAlreadyInFlight() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            var client = new LiveBridgeClient(server.baseUri(), "test-control-token", mic, ignored -> {});
            var taken = new ArrayList<LiveSupervisorRequest>();
            server.enqueue(200, """
                    {"phase":"live","requested":true,"generation":9,"mic_released":false}
                    """);
            client.open(0);
            await(() -> {
                client.tick(0);
                return client.isLive();
            });
            server.enqueueDelayed(200, """
                    {"request":{"id":"item_old","text":"Stop.","context":[]}}
                    """.getBytes(StandardCharsets.UTF_8), 250);
            client.takeSupervisor(0, taken::add);
            await(() -> server.requests().size() == 2);
            server.enqueue(200, """
                    {"phase":"idle","requested":false,"generation":9,"mic_released":true}
                    """);
            client.close();
            await(() -> {
                client.tick(0);
                return !client.audioMayStillBeActive();
            });
            Thread.sleep(300);
            client.takeSupervisor(300, taken::add);
            assertEquals(List.of(), taken);
            assertEquals(3, server.requests().size());
        }
    }

    private record Said(String text, boolean duringLive, boolean liveHeldAudio) {}

    @Test
    void closingLiveRevokesRemindersWhileTheBrowserStillHoldsTheMicrophone() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            record PlaybackState(boolean audioHeld, boolean live) {}
            var states = new ArrayList<PlaybackState>();
            var client = new LiveBridgeClient(
                    server.baseUri(),
                    "test-control-token",
                    mic,
                    (audioHeld, live) -> states.add(new PlaybackState(audioHeld, live)),
                    () -> 600,
                    (text, duringLive, playback) -> {});
            server.enqueue(200, liveStatus("null"));
            client.open(0);
            await(() -> {
                client.tick(0);
                return client.isLive();
            });
            assertEquals(new PlaybackState(true, true), states.getLast());

            server.enqueue(200, closingStatus(false, "null"));
            client.close();

            assertEquals(new PlaybackState(true, false), states.getLast());
            assertTrue(client.audioMayStillBeActive());
        }
    }

    private LiveBridgeClient announcingClient(MockHttpServer server, AtomicBoolean muted, List<Said> said)
            throws InterruptedException {
        var client = new LiveBridgeClient(
                server.baseUri(),
                "test-control-token",
                mic,
                (audioHeld, live) -> muted.set(audioHeld),
                () -> 600,
                (text, duringLive, playback) -> said.add(new Said(text, duringLive, muted.get())));
        server.enqueue(200, liveStatus("null"));
        client.open(0);
        await(() -> {
            client.tick(0);
            return client.isLive();
        });
        return client;
    }

    private static String liveStatus(String announcement) {
        return """
                {"phase":"live","requested":true,"generation":3,"mic_released":false,"announcement":%s}
                """.formatted(announcement);
    }

    private static String closingStatus(boolean released, String announcement) {
        return """
                {"phase":"%s","requested":false,"generation":3,"mic_released":%s,"announcement":%s}
                """.formatted(released ? "idle" : "stopping", released, announcement);
    }

    private static String announcement(long sequence, String kind, String text, boolean last, long remainingMillis) {
        return """
                {"sequence":%d,"kind":"%s","text":"%s","final":%s,"remaining_ms":%d}
                """.formatted(sequence, kind, text, last, remainingMillis);
    }

    /**
     * Queues the bridge's next replies and polls at {@code now} until the client has sent the requests they answer.
     * A status that ends Live makes the client send its own stop request at once, so both replies are queued first.
     */
    private static void answerNextPoll(MockHttpServer server, LiveBridgeClient client, long now, String... bodies)
            throws InterruptedException {
        int sent = server.requests().size();
        for (String body : bodies) server.enqueue(200, body);
        await(() -> {
            client.tick(now);
            return server.requests().size() >= sent + bodies.length;
        });
    }

    @Test
    void speaksEachAnnouncementNumberOnceAndCountsAgainAfterABridgeRestart() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            var said = new ArrayList<Said>();
            var client = announcingClient(server, new AtomicBoolean(), said);
            answerNextPoll(
                    server, client, 300, liveStatus(announcement(5, "quiet_reminder", "Still there?", false, 18_000)));
            answerNextPoll(
                    server, client, 600, liveStatus(announcement(5, "quiet_reminder", "Still there?", false, 17_700)));
            answerNextPoll(
                    server,
                    client,
                    900,
                    liveStatus(announcement(6, "quiet_reminder", "Are you there?", false, 18_000)));
            // A restarted bridge numbers from 1 again; a lower number cannot come from the bridge that sent 6.
            answerNextPoll(
                    server,
                    client,
                    1_200,
                    liveStatus(announcement(1, "quiet_reminder", "Hello again?", false, 18_000)));
            answerNextPoll(
                    server,
                    client,
                    1_500,
                    liveStatus(announcement(1, "quiet_reminder", "Hello again?", false, 17_700)));
            // The client polls again only after it has applied the previous reply.
            answerNextPoll(server, client, 1_800, liveStatus("null"));
            assertEquals(
                    List.of("Still there?", "Are you there?", "Hello again?"),
                    said.stream().map(Said::text).toList());
        }
    }

    @Test
    void aQuietReminderSpeaksWhileLiveStillHoldsTheAudio() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            var muted = new AtomicBoolean();
            var said = new ArrayList<Said>();
            var client = announcingClient(server, muted, said);
            answerNextPoll(server, client, 300, liveStatus("{\"sequence\":\"soon\"}"));
            answerNextPoll(
                    server,
                    client,
                    600,
                    liveStatus(announcement(2, "quiet_reminder", "Dots, are you there?", false, 18_000)));
            await(() -> {
                client.tick(600);
                return !said.isEmpty();
            });
            assertEquals(List.of(new Said("Dots, are you there?", true, true)), said);
            assertTrue(client.isLive(), "a malformed announcement must not end Live");
            assertTrue(muted.get(), "the reminder plays while Live still holds the microphone and the audio");

            server.enqueue(
                    200, closingStatus(false, announcement(3, "quiet_reminder", "Late reminder", false, 18_000)));
            client.close();
            answerNextPoll(server, client, 900, closingStatus(true, "null"));
            await(() -> {
                client.tick(900);
                return !client.audioMayStillBeActive();
            });
            assertEquals(1, said.size(), "after the game closed Live a reminder has nobody to ask");
        }
    }

    @Test
    void aClosingNoticeWaitsForTheReleasedMicrophone() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            var muted = new AtomicBoolean();
            var said = new ArrayList<Said>();
            var client = announcingClient(server, muted, said);
            String notice = announcement(7, "closed_quiet", "Live is off now.", true, 20_000);
            // The bridge closes first; the game's own stop request is answered while the browser still holds the mic.
            answerNextPoll(server, client, 300, closingStatus(false, notice), closingStatus(false, notice));
            answerNextPoll(server, client, 600, closingStatus(false, notice));
            assertEquals(List.of(), said, "nothing may play before the browser releases the microphone");
            answerNextPoll(server, client, 900, closingStatus(true, notice));
            await(() -> {
                client.tick(900);
                return !said.isEmpty();
            });
            assertEquals(List.of(new Said("Live is off now.", false, false)), said);
        }
    }

    @Test
    void aClosingNoticeIsDroppedWhenTheMicrophoneIsNotReleasedInTime() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            var muted = new AtomicBoolean();
            var said = new ArrayList<Said>();
            var client = announcingClient(server, muted, said);
            String notice = announcement(8, "closed_failed", "Live could not continue.", true, 1_000);
            answerNextPoll(server, client, 300, closingStatus(false, notice), closingStatus(false, notice));
            answerNextPoll(server, client, 1_400, closingStatus(false, notice));
            answerNextPoll(server, client, 1_700, closingStatus(true, "null"));
            await(() -> {
                client.tick(1_700);
                return !muted.get();
            });
            client.tick(2_000);
            assertEquals(List.of(), said, "a notice the bridge no longer shows is not read late");
        }
    }

    /**
     * A bridge that stops answering while a closing notice waits: after about ten seconds the client gives the game
     * its audio back on its own, but that is not the bridge releasing the browser's microphone, so the notice is
     * dropped. {@link #aClosingNoticeWaitsForTheReleasedMicrophone} is the explicit-release control.
     */
    @Test
    void aClosingNoticeIsDroppedWhenTheBridgeIsLostBeforeReleasingTheMicrophone() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            var muted = new AtomicBoolean();
            var said = new ArrayList<Said>();
            var client = announcingClient(server, muted, said);
            String notice = announcement(9, "closed_quiet", "Live is off now.", true, 20_000);
            answerNextPoll(server, client, 300, closingStatus(false, notice), closingStatus(false, notice));
            for (int failure = 0; failure < 100; failure++) server.enqueue(503, "unavailable");
            long now = 600;
            for (int step = 0; step < 80 && client.audioMayStillBeActive(); step++, now += 300) {
                client.tick(now);
                Thread.sleep(12);
            }
            assertFalse(client.audioMayStillBeActive(), "the local fallback gives the game its audio back");
            for (int step = 0; step < 5; step++, now += 300) {
                client.tick(now);
                Thread.sleep(12);
            }
            assertTrue(now < 20_300, "the notice's own deadline has not passed, so only the fix can drop it");
            assertEquals(List.of(), said, "a lost bridge is not a released microphone");
        }
    }

    @Test
    void anAnnouncementOfAnUnknownKindIsSpokenByItsFinalFlag() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            var muted = new AtomicBoolean();
            var said = new ArrayList<Said>();
            var client = announcingClient(server, muted, said);
            String notice = announcement(4, "closed_for_a_reason_added_later", "Live stopped.", true, 20_000);
            answerNextPoll(server, client, 300, closingStatus(false, notice), closingStatus(true, notice));
            await(() -> {
                client.tick(600);
                return !said.isEmpty();
            });
            assertEquals(List.of(new Said("Live stopped.", false, false)), said);
        }
    }

    private static final String LOST_PAGE_NOTICE = "The voice page closed, so Live is off now.";

    /** What the bridge shows once the page lost its lease: no request, a free microphone and a closing notice. */
    private static String lostPageStatus(String micRelease) {
        return """
                {"phase":"idle","requested":false,"generation":3,"mic_released":true,"mic_release":"%s",\
                "close_reason":"browser_lost","announcement":%s}
                """.formatted(micRelease, announcement(12, "closed_disconnected", LOST_PAGE_NOTICE, true, 20_000));
    }

    /**
     * The page either reported its own release before it went ({@code confirmed}) or vanished and the bridge took its
     * lease back eight seconds later ({@code lease_expired}). Either way the game reads the notice after release.
     */
    @ParameterizedTest
    @ValueSource(strings = {"confirmed", "lease_expired"})
    void aLostPageNoticeIsReadOnceTheBridgeShowsTheMicrophoneFree(String micRelease) throws InterruptedException {
        try (var server = new MockHttpServer()) {
            var muted = new AtomicBoolean();
            var said = new ArrayList<Said>();
            var client = announcingClient(server, muted, said);
            answerNextPoll(server, client, 300, lostPageStatus(micRelease));
            await(() -> {
                client.tick(600);
                return !said.isEmpty();
            });
            assertEquals(List.of(new Said(LOST_PAGE_NOTICE, false, false)), said);
            assertFalse(client.audioMayStillBeActive());
        }
    }

    /**
     * The bridge takes a lost page's lease back on whichever request arrives first. When that is the game's own
     * renewal, the answer is a conflict without the notice, so the game reads the status once to find it.
     */
    @Test
    void aLostPageNoticeIsReadWhenTheGamesRenewalFindsTheLeaseTakenBack() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            var said = new ArrayList<Said>();
            var client = announcingClient(server, new AtomicBoolean(), said);
            int sent = server.requests().size();
            server.enqueue(409, "{\"error\":\"expired_request\",\"mic_released\":true}");
            server.enqueue(200, lostPageStatus("lease_expired"));
            await(() -> {
                client.tick(2_000);
                return !said.isEmpty();
            });
            var requests = server.requests().subList(sent, server.requests().size());
            assertEquals(
                    List.of("/control", "/status"),
                    requests.stream().map(MockHttpServer.RecordedRequest::path).toList());
            assertEquals(
                    3,
                    JsonParser.parseString(requests.getFirst().body())
                            .getAsJsonObject()
                            .get("generation")
                            .getAsInt());
            assertEquals(List.of(new Said(LOST_PAGE_NOTICE, false, false)), said);
            assertFalse(client.audioMayStillBeActive());
        }
    }

    /** After a taken-back lease, Share pressed twice asks for a fresh generation and nothing of the old one interferes. */
    @Test
    void reopeningAfterATakenBackLeaseStartsAFreshGeneration() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            var muted = new AtomicBoolean();
            var said = new ArrayList<Said>();
            var client = announcingClient(server, muted, said);
            server.enqueue(409, "{\"error\":\"expired_request\",\"mic_released\":true}");
            server.enqueue(200, lostPageStatus("lease_expired"));
            await(() -> {
                client.tick(2_000);
                return !said.isEmpty();
            });

            int sent = server.requests().size();
            server.enqueue(200, """
                    {"phase":"connecting","requested":true,"generation":4,"mic_released":false,"announcement":null}
                    """);
            client.open(3_000);
            await(() -> {
                client.tick(3_000);
                return server.requests().size() > sent;
            });
            var reopen =
                    JsonParser.parseString(server.requests().get(sent).body()).getAsJsonObject();
            assertEquals("/control", server.requests().get(sent).path());
            assertFalse(reopen.has("generation"), "a new session is asked for, not the old one renewed");

            answerNextPoll(server, client, 3_300, """
                    {"phase":"live","requested":true,"generation":4,"mic_released":false,"announcement":%s}
                    """.formatted(
                            announcement(13, "quiet_reminder", "Are you still there?", false, 18_000)));
            await(() -> {
                client.tick(3_300);
                return said.size() == 2;
            });
            assertTrue(client.isLive());
            assertTrue(muted.get());
            assertEquals(new Said("Are you still there?", true, true), said.get(1));
        }
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        for (int attempt = 0; attempt < 120; attempt++) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(10);
        }
        assertTrue(condition.getAsBoolean(), "Timed out waiting for the loopback bridge");
    }

    @Test
    void malformedStatusThenRepeatedStatusFailuresReleaseAudioAndPermitReopen() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            var muted = new AtomicBoolean();
            var client = new LiveBridgeClient(server.baseUri(), "test-control-token", mic, muted::set);
            server.enqueue(200, """
                    {"phase":"live","requested":true,"generation":3,"mic_released":false}
                    """);
            server.enqueue(200, "{junk");
            for (int failure = 0; failure < 100; failure++) server.enqueue(503, "unavailable");
            client.open(0);
            for (int step = 0; step < 140 && client.audioMayStillBeActive(); step++) {
                client.tick(step * 300L);
                Thread.sleep(12);
            }
            assertFalse(client.audioMayStillBeActive(), "an unrecoverable lease must release the local mic");
            assertFalse(muted.get());
            assertEquals(
                    "friendai.voice.hud.live_unavailable",
                    VoiceState.current().message().key());
            var notice = VoiceState.liveDisconnect();
            assertEquals(
                    "friendai.voice.hud.live_disconnected", notice.message().key());
            client.tick(100_000);
            org.junit.jupiter.api.Assertions.assertSame(notice, VoiceState.liveDisconnect());
            client.open(100_000);
            assertTrue(client.engaged());
            assertTrue(muted.get());
        }
    }

    @Test
    void explicitConflictKeepsTheMicReservedAndTheWaitVisible() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            var client = new LiveBridgeClient(server.baseUri(), "test-control-token", mic, ignored -> {});
            for (int i = 0; i < 120; i++) {
                server.enqueue(409, "{\"error\":\"arm_browser_first\",\"mic_released\":false}");
            }
            client.open(0);
            for (int step = 0; step < 70; step++) {
                client.tick(step * 400L);
                Thread.sleep(10);
            }
            assertTrue(client.audioMayStillBeActive(), "explicit refusal is a bridge reply");
            assertEquals(VoiceState.Kind.LIVE_STOPPING, VoiceState.current().kind());
            assertTrue(server.requests().size() > 5, "the bridge kept replying throughout the wait");
        }
    }

    @Test
    void aConflictWithoutAnErrorCodeCannotConfirmMicrophoneRelease() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            var client = new LiveBridgeClient(server.baseUri(), "test-control-token", mic, ignored -> {});
            server.enqueue(409, "{\"mic_released\":true}");
            server.enqueueDelayed(200, """
                    {"phase":"idle","requested":false,"mic_released":true}
                    """.getBytes(StandardCharsets.UTF_8), 250);
            client.open(0);
            await(() -> {
                client.tick(0);
                return server.requests().size() == 2 || !client.audioMayStillBeActive();
            });
            assertTrue(client.audioMayStillBeActive(), "an unrelated 409 cannot confirm release");
            await(() -> {
                client.tick(0);
                return !client.audioMayStillBeActive();
            });
        }
    }

    @Test
    void rejectsAMultibyteStatusOverTheReceiveLimit() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            var client = new LiveBridgeClient(server.baseUri(), "test-control-token", mic, ignored -> {});
            server.enqueue(200, """
                    {"phase":"live","requested":true,"generation":3,"mic_released":false,"caption":"%s"}
                    """.formatted("界".repeat(1400)));
            server.enqueue(409, "{\"error\":\"stop_failed\",\"mic_released\":false}");
            client.open(0);
            for (int step = 0; step < 100 && server.requests().size() < 2; step++) {
                client.tick(300);
                Thread.sleep(10);
            }
            assertTrue(server.requests().size() >= 2, "the bridge status was processed");
            assertFalse(client.isLive(), "the oversized UTF-8 body cannot set Live");
            assertNull(VoiceState.current().partial(), "no caption can come from the oversized response");
        }
    }
}
