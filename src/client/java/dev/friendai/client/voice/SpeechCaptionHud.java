package dev.friendai.client.voice;

import dev.friendai.client.FriendaiClient;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

/** Draws the current caption above the voice status panel. */
final class SpeechCaptionHud {
    private static final int SPOKEN_LINES = 4;
    private static final int LIVE_LINES = 2;
    private static final int STATUS_GAP = 5;

    private SpeechCaptionHud() {}

    static void render(
            GuiGraphicsExtractor graphics, Font font, VoiceState.Snapshot state, float statusAlpha, int statusTop) {
        String liveText = state.kind() == VoiceState.Kind.LIVE ? state.partial() : null;
        SpeechCaption.Visible line = SpeechCaption.visible(
                FriendaiClient.clientConfig().voice.tts.captions, liveText, statusAlpha, SpeechCaption.nowMillis());
        if (line == null || line.alpha() <= 0f) return;
        int available = Math.max(24, graphics.guiWidth() - 24);
        var lines = font.split(Component.literal(line.text()), available);
        int first = Math.max(0, lines.size() - (liveText != null ? LIVE_LINES : SPOKEN_LINES));
        int rowHeight = font.lineHeight + 4;
        int y = statusTop - STATUS_GAP - (lines.size() - first) * rowHeight;
        for (int index = first; index < lines.size(); index++) {
            var text = lines.get(index);
            int width = font.width(text);
            int x = (graphics.guiWidth() - width) / 2;
            graphics.fill(x - 4, y, x + width + 4, y + rowHeight, withAlpha(0xDD141920, line.alpha()));
            graphics.text(font, text, x, y + 2, withAlpha(0xFFFFFFFF, line.alpha()), false);
            y += rowHeight;
        }
    }

    private static int withAlpha(int argb, float factor) {
        float clamped = Math.max(0f, Math.min(1f, factor));
        int alpha = Math.round(((argb >>> 24) & 0xFF) * clamped);
        return (alpha << 24) | (argb & 0xFFFFFF);
    }
}
