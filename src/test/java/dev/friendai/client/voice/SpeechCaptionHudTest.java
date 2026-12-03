package dev.friendai.client.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

class SpeechCaptionHudTest {
    @Test
    void currentAndUpdatedBridgeWarningsUseTheLocalNetworkStatus() {
        var warning = Component.translatable("friendai.voice.hud.live_weak_network");
        assertEquals(
                warning,
                SpeechCaptionHud.companionCaption("Network is weak. Hold V to talk to Max.（网络不好，按住 V 说话）", true));
        assertEquals(warning, SpeechCaptionHud.companionCaption("网络较差", true));
    }

    @Test
    void companionSpeechKeepsItsWords() {
        String speech = "The network is weak. Let's wait here.";
        assertEquals(Component.literal(speech), SpeechCaptionHud.companionCaption(speech, true));
        speech = "网络较差";
        assertEquals(Component.literal(speech), SpeechCaptionHud.companionCaption(speech, false));
    }
}
