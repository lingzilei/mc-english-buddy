package dev.friendai.client.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.testutil.MockHttpServer;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class LiveBridgeClientTest {
    @Test
    void waitsForConfirmedReleaseAfterTheBrowserLeaseExpires() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            var muted = new AtomicBoolean();
            var client = new LiveBridgeClient(server.baseUri(), "test-control-token", muted::set);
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
            var client = new LiveBridgeClient(server.baseUri(), "test-control-token", ignored -> {});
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
    void malformedStatusThenRepeatedStatusFailuresReleaseAudioAndPermitReopen() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            var muted = new AtomicBoolean();
            var client = new LiveBridgeClient(server.baseUri(), "test-control-token", muted::set);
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
}
