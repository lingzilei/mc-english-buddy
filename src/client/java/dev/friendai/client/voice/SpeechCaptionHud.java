package dev.friendai.client.voice;

import dev.friendai.client.FriendaiClient;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.infrastructure.config.ClientConfig.TtsSection;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.StringSplitter;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;

/** Draws the current caption above the voice status panel. */
final class SpeechCaptionHud {
    private static final int SPOKEN_LINES = 4;
    private static final int LIVE_LINES = 2;
    private static final int STATUS_GAP = 5;

    private SpeechCaptionHud() {}

    /** The configured subtitle colours as opaque ARGB, and whether the companion's name leads its line. */
    record Palette(boolean speakerLabel, int speaker, int companion, int player) {
        static Palette of(TtsSection tts) {
            return new Palette(
                    tts.captionSpeakerLabel,
                    argb(tts.captionSpeakerColor),
                    argb(tts.captionCompanionColor),
                    argb(tts.captionPlayerColor));
        }

        // The configuration is validated when it is loaded and again when it is saved, so this is always a colour.
        private static int argb(String color) {
            return 0xFF000000 | TtsSection.parseColor(color).orElseThrow();
        }
    }

    /** What the companion says. The label names the speaker and is null for a line that is not speech. */
    record CompanionLine(Component label, Component body) {}

    static void render(
            GuiGraphicsExtractor graphics, Font font, VoiceState.Snapshot state, float statusAlpha, int statusTop) {
        TtsSection tts = FriendaiClient.clientConfig().voice.tts;
        String liveText = state.kind() == VoiceState.Kind.LIVE ? state.partial() : null;
        long now = SpeechCaption.nowMillis();
        SpeechCaption.Visible line = SpeechCaption.visible(tts.captions, liveText, statusAlpha, now);
        SpeechCaption.Visible child =
                SpeechCaption.visibleLiveChild(tts.captions, state.childCaption(), statusAlpha, now);
        boolean showLine = line != null && line.alpha() > 0f;
        boolean showChild = child != null && child.alpha() > 0f;
        if (!showLine && !showChild) return;
        Palette palette = Palette.of(tts);
        StringSplitter splitter = font.getSplitter();
        int available = Math.max(24, graphics.guiWidth() - 24);
        int top = statusTop - STATUS_GAP;
        if (showLine) {
            boolean live = liveText != null;
            CompanionLine caption =
                    companionLine(line.text(), live, palette.speakerLabel() ? companionName() : null, palette);
            List<FormattedText> rows = companionRows(splitter, caption, available, live ? LIVE_LINES : SPOKEN_LINES);
            top = draw(graphics, font, rows, top, palette.companion(), line.alpha());
        }
        if (showChild) {
            List<FormattedText> rows = splitter.splitLines(
                    Component.translatable("friendai.voice.hud.live_child_caption", child.text()),
                    available,
                    Style.EMPTY);
            draw(graphics, font, rows.subList(0, Math.min(1, rows.size())), top, palette.player(), child.alpha());
        }
    }

    static CompanionLine companionLine(String text, boolean live, String companionName, Palette palette) {
        // Installed bridges carry the warning in the caption text. Accept the old and updated wire text.
        if (live && (text.equals("Network is weak. Hold V to talk to Max.（网络不好，按住 V 说话）") || text.equals("网络较差"))) {
            return new CompanionLine(null, Component.translatable("friendai.voice.hud.live_weak_network"));
        }
        Component label = palette.speakerLabel() ? speakerLabel(companionName, palette.speaker()) : null;
        return new CompanionLine(label, Component.literal(text));
    }

    /** "Name: " in the label colour. A companion the client cannot see has no known name, so a generic word stands in. */
    private static Component speakerLabel(String companionName, int argb) {
        Object name = companionName == null || companionName.isBlank()
                ? Component.translatable("friendai.voice.hud.companion_fallback")
                : companionName.strip();
        return Component.translatable("friendai.voice.hud.companion_speaker", name)
                .withStyle(Style.EMPTY.withColor(argb & 0xFFFFFF));
    }

    /** The name of the owner's companion as it is shown above its head, or null while the client cannot see it. */
    static String companionName() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) return null;
        CompanionEntity companion = LiveGameObservations.ownedCompanion(minecraft.level, minecraft.player);
        return companion == null || companion.getCustomName() == null
                ? null
                : companion.getCustomName().getString();
    }

    /**
     * The rows of a companion caption, at most {@code maxRows}; an over-long caption keeps its end. Only the first
     * row carries the label, so when that row is cut off the label is put back in front of the first row still shown:
     * the speaker is never lost, at the price of a few leading words of that row.
     */
    static List<FormattedText> companionRows(StringSplitter splitter, CompanionLine line, int width, int maxRows) {
        if (line.label() == null) {
            return tail(splitter.splitLines(line.body(), width, Style.EMPTY), maxRows);
        }
        List<FormattedText> rows =
                splitter.splitLines(FormattedText.composite(line.label(), line.body()), width, Style.EMPTY);
        if (rows.size() <= maxRows) return rows;
        List<FormattedText> shown =
                new ArrayList<>(tail(splitter.splitLines(line.body(), width, Style.EMPTY), maxRows));
        String first = shown.get(0).getString();
        int room = width - (int) Math.ceil(splitter.stringWidth(line.label()));
        String kept = splitter.plainTailByWidth(first, room, Style.EMPTY);
        boolean insideWord = kept.length() < first.length()
                && !Character.isWhitespace(first.charAt(first.length() - kept.length() - 1));
        if (insideWord && kept.indexOf(' ') >= 0) kept = kept.substring(kept.indexOf(' ') + 1);
        shown.set(0, FormattedText.composite(line.label(), FormattedText.of(kept.stripLeading())));
        return shown;
    }

    private static List<FormattedText> tail(List<FormattedText> rows, int count) {
        return rows.subList(Math.max(0, rows.size() - count), rows.size());
    }

    private static int draw(
            GuiGraphicsExtractor graphics, Font font, List<FormattedText> rows, int bottom, int color, float alpha) {
        int rowHeight = font.lineHeight + 4;
        int top = bottom - rows.size() * rowHeight;
        int y = top;
        for (FormattedText row : rows) {
            var text = Language.getInstance().getVisualOrder(row);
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
