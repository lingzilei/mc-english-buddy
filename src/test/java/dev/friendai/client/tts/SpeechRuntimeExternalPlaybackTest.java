package dev.friendai.client.tts;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.session.ClientSessionId;
import dev.friendai.infrastructure.config.ClientConfig;
import dev.friendai.protocol.speech.CompanionSpeechStreamView;
import dev.friendai.protocol.speech.CompanionSpeechView;
import dev.friendai.testutil.MockHttpServer;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SpeechRuntimeExternalPlaybackTest {
    @Test
    void suppressesCompleteAndStreamedRepliesUntilExternalPlaybackEnds() {
        ClientSessionId session = ClientSessionId.create();
        UUID owner = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID companion = UUID.fromString("00000000-0000-0000-0000-000000000002");
        SpeechRuntime.onConnect(session);
        try {
            assertTrue(SpeechRuntime.allowsLocalPlayback());
            SpeechRuntime.setLivePlaybackState(true, true);
            assertFalse(SpeechRuntime.allowsLocalPlayback());

            SpeechRuntime.onCompanionSpeech(
                    session, new CompanionSpeechView("Buddy", "Look over here.", owner, companion, 10));
            SpeechRuntime.onCompanionStreamSentence(
                    session,
                    new CompanionSpeechStreamView("Buddy", "Try this path.", owner, companion, 10, 1, 1, 0, true));
            assertFalse(SpeechRuntime.isSpeaking());

            SpeechRuntime.setLivePlaybackState(false, false);
            assertTrue(SpeechRuntime.allowsLocalPlayback());
            assertFalse(SpeechRuntime.isSpeaking(), "Muted replies must not be queued to play after the switch");
        } finally {
            SpeechRuntime.onDisconnect(session);
        }
    }

    @Test
    void leavingTheWorldDoesNotMuteItsSuccessor() {
        ClientSessionId previous = ClientSessionId.create();
        ClientSessionId next = ClientSessionId.create();
        SpeechRuntime.onConnect(previous);
        try {
            SpeechRuntime.setLivePlaybackState(true, true);
            SpeechRuntime.onDisconnect(previous);
            SpeechRuntime.setLivePlaybackState(true, true);
            SpeechRuntime.onConnect(next);

            assertTrue(SpeechRuntime.allowsLocalPlayback());
            assertFalse(SpeechRuntime.isSpeaking());
        } finally {
            SpeechRuntime.onDisconnect(previous);
            SpeechRuntime.onDisconnect(next);
        }
    }

    @Test
    void stoppingLiveCancelsReminderSynthesisBeforeTheMicrophoneIsReleased() throws InterruptedException {
        try (var server = new MockHttpServer()) {
            ClientSessionId session = ClientSessionId.create();
            var cfg = new ClientConfig.TtsSection();
            cfg.enabled = true;
            cfg.provider = "openai";
            var cloud = new ClientConfig.CloudSettings();
            cloud.apiKey = "test-key";
            cloud.baseUrl = server.baseUrl() + "/v1";
            cfg.cloud.put(cfg.provider, cloud);
            server.enqueueDelayed(200, new byte[0], 15_000);
            SpeechRuntime.onConnect(session);
            try {
                SpeechRuntime.setLivePlaybackState(true, true);
                SpeechRuntime.speakCentered("Are you there?", true, cfg, "en_us", null);
                for (int attempt = 0; attempt < 200 && server.requests().isEmpty(); attempt++) {
                    Thread.sleep(10);
                }
                assertFalse(server.requests().isEmpty(), "The reminder has started a real synthesis request");
                assertTrue(SpeechRuntime.isSpeaking());

                SpeechRuntime.setLivePlaybackState(true, false);

                assertFalse(SpeechRuntime.allowsLocalPlayback(), "The microphone is still held");
                assertFalse(SpeechRuntime.isSpeaking(), "Stopping Live must discard the pending reminder immediately");
            } finally {
                SpeechRuntime.onDisconnect(session);
            }
        }
    }
}
