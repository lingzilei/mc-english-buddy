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
        boolean enabled = FriendaiClient.clientConfig().voice.tts.captions;
        long now = SpeechCaption.nowMillis();
        SpeechCaption.Visible line = SpeechCaption.visible(enabled, liveText, statusAlpha, now);
        int top = statusTop - STATUS_GAP;
        if (line != null && line.alpha() > 0f) {
            top = draw(
                    graphics,
                    font,
                    companionCaption(line.text(), liveText != null),
                    top,
                    liveText != null ? LIVE_LINES : SPOKEN_LINES,
                    true,
                    0xFFFFFFFF,
                    line.alpha());
        }
        SpeechCaption.Visible child = SpeechCaption.visibleLiveChild(enabled, state.childCaption(), statusAlpha, now);
        if (child != null && child.alpha() > 0f) {
            draw(
                    graphics,
                    font,
                    Component.translatable("friendai.voice.hud.live_child_caption", child.text()),
                    top,
                    1,
                    false,
                    0xFFD0D0D0,
                    child.alpha());
        }
    }

    static Component companionCaption(String text, boolean live) {
        // Installed bridges carry the warning in the caption text. Accept the old and updated wire text.
        if (live && (text.equals("Network is weak. Hold V to talk to Max.（网络不好，按住 V 说话）") || text.equals("网络较差"))) {
            return Component.translatable("friendai.voice.hud.live_weak_network");
        }
        return Component.literal(text);
    }

    private static int draw(
            GuiGraphicsExtractor graphics,
            Font font,
            Component caption,
            int bottom,
            int maxLines,
            boolean keepTail,
            int color,
            float alpha) {
        int available = Math.max(24, graphics.guiWidth() - 24);
        var lines = font.split(caption, available);
        int count = Math.min(maxLines, lines.size());
        int first = keepTail ? lines.size() - count : 0;
        int rowHeight = font.lineHeight + 4;
        int top = bottom - count * rowHeight;
        int y = top;
        for (int index = first; index < first + count; index++) {
            var text = lines.get(index);
            int width = font.width(text);
            int x = (graphics.guiWidth() - width) / 2;
            graphics.fill(x - 4, y, x + width + 4, y + rowHeight, withAlpha(0xDD141920, alpha));
            graphics.text(font, text, x, y + 2, withAlpha(color, alpha), false);
            y += rowHeight;
        }
        return top;
    }

    private static int withAlpha(int argb, float factor) {
        float clamped = Math.max(0f, Math.min(1f, factor));
        int alpha = Math.round(((argb >>> 24) & 0xFF) * clamped);
        return (alpha << 24) | (argb & 0xFFFFFF);
    }
}
