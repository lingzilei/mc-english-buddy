package dev.friendai.client.tts;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.speech.VoiceErrors;
import dev.friendai.foundation.text.UserMessage;
import org.junit.jupiter.api.Test;

class SpeechErrorNoticeTest {
    @Test
    void successiveOfflineSentencesDoNotKeepTheNetworkNoticeOpen() {
        var notices = new SpeechErrorNotice();
        var networkFailure = UserMessage.of(VoiceErrors.TRY_AGAIN);

        assertTrue(notices.admit(networkFailure, 100));
        assertFalse(notices.admit(networkFailure, 300));
        assertFalse(notices.admit(networkFailure, 5_100));
        assertTrue(notices.admit(networkFailure, 10_100));
    }

    @Test
    void anUnrelatedErrorCanStillReplaceTheNotice() {
        var notices = new SpeechErrorNotice();
        var noVoice = UserMessage.of("friendai.voice.tts.error.no_voice");
        var auth = UserMessage.of("friendai.voice.tts.error.auth");

        assertTrue(notices.admit(noVoice, 100));
        assertFalse(notices.admit(noVoice, 300));
        assertTrue(notices.admit(auth, 500));
    }
}
