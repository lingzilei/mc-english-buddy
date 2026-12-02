package dev.friendai.client.tts;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.session.ClientSessionId;
import dev.friendai.protocol.speech.CompanionSpeechStreamView;
import dev.friendai.protocol.speech.CompanionSpeechView;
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
            SpeechRuntime.setExternalPlaybackActive(true);
            assertFalse(SpeechRuntime.allowsLocalPlayback());

            SpeechRuntime.onCompanionSpeech(
                    session, new CompanionSpeechView("Buddy", "Look over here.", owner, companion, 10));
            SpeechRuntime.onCompanionStreamSentence(
                    session,
                    new CompanionSpeechStreamView("Buddy", "Try this path.", owner, companion, 10, 1, 1, 0, true));
            assertFalse(SpeechRuntime.isSpeaking());

            SpeechRuntime.setExternalPlaybackActive(false);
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
            SpeechRuntime.setExternalPlaybackActive(true);
            SpeechRuntime.onDisconnect(previous);
            SpeechRuntime.setExternalPlaybackActive(true);
            SpeechRuntime.onConnect(next);

            assertTrue(SpeechRuntime.allowsLocalPlayback());
            assertFalse(SpeechRuntime.isSpeaking());
        } finally {
            SpeechRuntime.onDisconnect(previous);
            SpeechRuntime.onDisconnect(next);
        }
    }
}
