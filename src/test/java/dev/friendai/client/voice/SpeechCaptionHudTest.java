package dev.friendai.client.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.client.voice.SpeechCaptionHud.CompanionLine;
import dev.friendai.client.voice.SpeechCaptionHud.Palette;
import dev.friendai.infrastructure.config.ClientConfig.TtsSection;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.StringSplitter;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.util.FormattedCharSequence;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SpeechCaptionHudTest {
    private static final String OLD_WARNING = "Network is weak. Hold V to talk to Max.（网络不好，按住 V 说话）";
    private static final int PANEL = 0x141920;
    /** Every character is one unit wide, so a row's width is its length. */
    private static final StringSplitter SPLITTER = new StringSplitter((codepoint, style) -> 1f);

    private final Palette palette = Palette.of(new TtsSection());
    private Language previous;

    @BeforeEach
    void useTheShippedEnglish() throws IOException {
        previous = Language.getInstance();
        Language.inject(shipped("en_us"));
    }

    @AfterEach
    void restoreTheLanguage() {
        Language.inject(previous);
    }

    @Test
    void theCompanionsSpeechStartsWithItsNameInADifferentColourFromTheWords() {
        CompanionLine line = SpeechCaptionHud.companionLine("Look, a cave!", false, "Max", palette);

        assertEquals("Max: ", line.label().getString());
        assertEquals("Look, a cave!", line.body().getString());
        assertNotEquals(palette.speaker(), palette.companion());
        assertEquals(
                palette.speaker() & 0xFFFFFF, line.label().getStyle().getColor().getValue());
        // The words take the colour the HUD draws the whole caption in, which is the companion colour.
        assertNull(line.body().getStyle().getColor());
    }

    @Test
    void renamingTheCompanionChangesTheLabelOnTheNextLine() {
        assertEquals(
                "Max: ",
                SpeechCaptionHud.companionLine("Hi", true, "Max", palette)
                        .label()
                        .getString());
        assertEquals(
                "Nova: ",
                SpeechCaptionHud.companionLine("Hi", true, "Nova", palette)
                        .label()
                        .getString());
    }

    @Test
    void aCompanionTheClientCannotSeeGetsTheGenericWordInsteadOfAGuessedName() {
        assertEquals(
                "Companion: ",
                SpeechCaptionHud.companionLine("Hi", false, null, palette)
                        .label()
                        .getString());
        assertEquals(
                "Companion: ",
                SpeechCaptionHud.companionLine("Hi", false, " ", palette)
                        .label()
                        .getString());
    }

    @Test
    void theChineseLabelUsesAFullWidthColonLikeTheLineOfTheChild() throws IOException {
        Language.inject(shipped("zh_cn"));
        assertEquals(
                "Max：",
                SpeechCaptionHud.companionLine("你好", false, "Max", palette)
                        .label()
                        .getString());
        assertEquals(
                "伙伴：",
                SpeechCaptionHud.companionLine("你好", false, null, palette)
                        .label()
                        .getString());
    }

    @Test
    void theNameCanBeSwitchedOff() {
        TtsSection tts = new TtsSection();
        tts.captionSpeakerLabel = false;
        assertNull(SpeechCaptionHud.companionLine("Hi", false, "Max", Palette.of(tts))
                .label());
    }

    @Test
    void theNetworkWarningIsNotSpeechAndCarriesNoName() {
        Component warning = Component.translatable("friendai.voice.hud.live_weak_network");
        for (String text : List.of(OLD_WARNING, "网络较差")) {
            CompanionLine line = SpeechCaptionHud.companionLine(text, true, "Max", palette);
            assertNull(line.label());
            assertEquals(warning, line.body());
        }
    }

    @Test
    void theSameWordsSpokenAreSpeechAndKeepTheirNameAndText() {
        String speech = "The network is weak. Let's wait here.";
        assertEquals(
                Component.literal(speech),
                SpeechCaptionHud.companionLine(speech, true, "Max", palette).body());
        CompanionLine spoken = SpeechCaptionHud.companionLine("网络较差", false, "Max", palette);
        assertEquals(Component.literal("网络较差"), spoken.body());
        assertEquals("Max: ", spoken.label().getString());
    }

    @Test
    void configuredColoursAreTheOnesTheHudUses() {
        TtsSection tts = new TtsSection();
        tts.captionSpeakerColor = "#112233";
        tts.captionCompanionColor = "#445566";
        tts.captionPlayerColor = "#778899";
        Palette custom = Palette.of(tts);

        assertEquals(0xFF112233, custom.speaker());
        assertEquals(0xFF445566, custom.companion());
        assertEquals(0xFF778899, custom.player());
        assertEquals(
                0x112233,
                SpeechCaptionHud.companionLine("Hi", false, "Max", custom)
                        .label()
                        .getStyle()
                        .getColor()
                        .getValue());
    }

    @Test
    void theChildLineIsDimmerThanTheCompanionsWordsAndStillReadableOnThePanel() {
        assertTrue(luminance(palette.player()) < luminance(palette.companion()));
        // WCAG AA for normal text; the panel is drawn at 87% over the game, so this is the best case.
        assertTrue(
                contrast(palette.player(), PANEL) >= 4.5, "child line contrast " + contrast(palette.player(), PANEL));
    }

    @Test
    void onlyTheFirstRowOfALongCaptionCarriesTheName() {
        CompanionLine line = SpeechCaptionHud.companionLine("one two three four five six", false, "Max", palette);
        List<String> rows = texts(SpeechCaptionHud.companionRows(SPLITTER, line, 16, 4));

        assertTrue(rows.size() > 1, rows.toString());
        assertTrue(rows.get(0).startsWith("Max: "), rows.toString());
        assertTrue(rows.subList(1, rows.size()).stream().noneMatch(row -> row.contains("Max")), rows.toString());
    }

    @Test
    void aCaptionCutToItsEndStillShowsWhoSpokeAndNeverStartsInsideAWord() {
        String words = "alpha beta gamma delta epsilon zeta eta theta iota kappa lambda mu";
        for (int width = 12; width <= 30; width++) {
            CompanionLine line = SpeechCaptionHud.companionLine(words, true, "Max", palette);
            List<FormattedText> shown = SpeechCaptionHud.companionRows(SPLITTER, line, width, 2);
            List<String> rows = texts(shown);

            assertEquals(2, rows.size(), "width " + width);
            assertTrue(rows.get(0).startsWith("Max: "), "width " + width + " " + rows);
            for (FormattedText row : shown) {
                assertTrue(SPLITTER.stringWidth(row) <= width, "width " + width + " " + rows);
            }
            String shownWords = rows.get(0).substring("Max: ".length()).strip() + " "
                    + rows.get(1).strip();
            assertTrue(words.endsWith(" " + shownWords), "width " + width + " shows " + shownWords);
        }
    }

    @Test
    void aCutOffCaptionWithoutSpacesKeepsItsEnd() {
        String words = "我要去挖矿然后去找钻石再回家吃饭睡觉";
        CompanionLine line = SpeechCaptionHud.companionLine(words, true, "Max", palette);
        List<String> rows = texts(SpeechCaptionHud.companionRows(SPLITTER, line, 10, 2));

        assertEquals(2, rows.size());
        assertTrue(rows.get(0).startsWith("Max: "), rows.toString());
        assertTrue(words.endsWith(rows.get(0).substring("Max: ".length()) + rows.get(1)), rows.toString());
    }

    @Test
    void withoutANameACutOffCaptionJustKeepsItsLastRows() {
        TtsSection tts = new TtsSection();
        tts.captionSpeakerLabel = false;
        CompanionLine line =
                SpeechCaptionHud.companionLine("one two three four five six", true, "Max", Palette.of(tts));
        List<String> rows = texts(SpeechCaptionHud.companionRows(SPLITTER, line, 10, 2));

        assertEquals(2, rows.size());
        assertTrue(rows.stream().noneMatch(row -> row.contains("Max")), rows.toString());
        assertTrue(rows.get(1).endsWith("six"), rows.toString());
    }

    private static List<String> texts(List<FormattedText> rows) {
        return rows.stream().map(FormattedText::getString).toList();
    }

    private static double luminance(int rgb) {
        double[] channels = new double[3];
        for (int i = 0; i < 3; i++) {
            double value = ((rgb >> (16 - 8 * i)) & 0xFF) / 255.0;
            channels[i] = value <= 0.03928 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2];
    }

    private static double contrast(int foreground, int background) {
        double a = luminance(foreground);
        double b = luminance(background);
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    /** The shipped translations, so the label tests read the real colon and generic word of each language. */
    private static Language shipped(String locale) throws IOException {
        Map<String, String> lines = new HashMap<>();
        try (InputStream stream =
                SpeechCaptionHudTest.class.getResourceAsStream("/assets/friendai/lang/" + locale + ".json")) {
            Language.loadFromJson(stream, lines::put);
        }
        return new Language() {
            @Override
            public String getOrDefault(String key, String fallback) {
                return lines.getOrDefault(key, fallback);
            }

            @Override
            public boolean has(String key) {
                return lines.containsKey(key);
            }

            @Override
            public boolean isDefaultRightToLeft() {
                return false;
            }

            @Override
            public FormattedCharSequence getVisualOrder(FormattedText text) {
                throw new UnsupportedOperationException("rows are not drawn in unit tests");
            }
        };
    }
}
