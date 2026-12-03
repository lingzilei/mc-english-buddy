package dev.friendai.client.voice;

import dev.friendai.FriendaiMod;
import dev.friendai.client.FriendaiClient;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

/** Draws {@link SpeechCaption} where {@link VoiceHud} draws the Live caption; a shown Live caption takes the place. */
public final class SpeechCaptionHud {
    private static final int MAX_LINES = 4;
    /** Same baseline as the Live caption in {@link VoiceHud}: 44 above the bottom, its 18-high window and 5 gap. */
    private static final int BOTTOM_OFFSET = 44 + 18 + 5;

    private SpeechCaptionHud() {}

    public static void register() {
        HudElementRegistry.addLast(FriendaiMod.id("speech_caption"), SpeechCaptionHud::render);
    }

    /** The player's subtitle switch; Live captions in {@link VoiceHud} follow it too. */
    static boolean enabled() {
        var config = FriendaiClient.clientConfig();
        return config == null || config.voice.tts.captions;
    }

    private static void render(GuiGraphicsExtractor graphics, DeltaTracker delta) {
        if (!enabled()) return;
        VoiceState.Snapshot live = VoiceState.current();
        if (live.kind() == VoiceState.Kind.LIVE && live.partial() != null) return;
        SpeechCaption.Visible line = SpeechCaption.visible(System.currentTimeMillis());
        if (line == null || line.alpha() <= 0f) return;
        Font font = Minecraft.getInstance().font;
        int available = Math.max(24, graphics.guiWidth() - 24);
        var lines = font.split(Component.literal(line.text()), available);
        int first = Math.max(0, lines.size() - MAX_LINES);
        int rowHeight = font.lineHeight + 4;
        int y = graphics.guiHeight() - BOTTOM_OFFSET - (lines.size() - first) * rowHeight;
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
