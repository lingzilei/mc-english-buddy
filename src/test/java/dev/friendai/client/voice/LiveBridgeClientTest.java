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
            var client = new LiveBridgeClient(server.baseUri(), "test-control-token", mic, ignored -> {}, () -> 600);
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
