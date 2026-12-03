package dev.friendai.client.config;

import static dev.friendai.client.config.SettingsWidgets.booleanOption;
import static dev.friendai.client.config.SettingsWidgets.stringOption;
import static dev.friendai.client.config.SettingsWidgets.tr;

import dev.friendai.infrastructure.config.ClientConfig.TtsSection;
import dev.isxander.yacl3.api.Option;
import dev.isxander.yacl3.api.OptionDescription;
import dev.isxander.yacl3.api.controller.DoubleSliderControllerBuilder;
import dev.isxander.yacl3.api.controller.IntegerFieldControllerBuilder;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** The synthesis timing and spatial options bound to the client's voice settings draft. */
final class VoiceOutputSettings {
    private static final TtsSection DEFAULTS = new TtsSection();

    private VoiceOutputSettings() {}

    static List<Option<?>> captions(TtsSection tts) {
        return List.of(
                booleanOption(
                        "friendai.config.voice.tts.captions",
                        "friendai.config.voice.tts.captions.tooltip",
                        DEFAULTS.captions,
                        () -> tts.captions,
                        value -> tts.captions = value),
                integerOption(
                        "friendai.config.voice.tts.caption_linger_ms",
                        "friendai.config.voice.tts.caption_linger_ms.tooltip",
                        DEFAULTS.captionLingerMillis,
                        0,
                        TtsSection.MAX_CAPTION_LINGER_MILLIS,
                        () -> tts.captionLingerMillis,
                        value -> tts.captionLingerMillis = value),
                integerOption(
                        "friendai.config.voice.tts.caption_fade_ms",
                        "friendai.config.voice.tts.caption_fade_ms.tooltip",
                        DEFAULTS.captionFadeMillis,
                        0,
                        TtsSection.MAX_CAPTION_FADE_MILLIS,
                        () -> tts.captionFadeMillis,
                        value -> tts.captionFadeMillis = value),
                booleanOption(
                        "friendai.config.voice.tts.caption_speaker_label",
                        "friendai.config.voice.tts.caption_speaker_label.tooltip",
                        DEFAULTS.captionSpeakerLabel,
                        () -> tts.captionSpeakerLabel,
                        value -> tts.captionSpeakerLabel = value),
                stringOption(
                        "friendai.config.voice.tts.caption_speaker_color",
                        "friendai.config.voice.tts.caption_speaker_color.tooltip",
                        () -> tts.captionSpeakerColor,
                        DEFAULTS.captionSpeakerColor,
                        value -> tts.captionSpeakerColor = value),
                stringOption(
                        "friendai.config.voice.tts.caption_companion_color",
                        "friendai.config.voice.tts.caption_companion_color.tooltip",
                        () -> tts.captionCompanionColor,
                        DEFAULTS.captionCompanionColor,
                        value -> tts.captionCompanionColor = value),
                stringOption(
                        "friendai.config.voice.tts.caption_player_color",
                        "friendai.config.voice.tts.caption_player_color.tooltip",
                        () -> tts.captionPlayerColor,
                        DEFAULTS.captionPlayerColor,
                        value -> tts.captionPlayerColor = value));
    }

    static List<Option<?>> spatial(TtsSection tts) {
        return List.of(
                booleanOption(
                        "friendai.config.voice.tts.spatial",
                        "friendai.config.voice.tts.spatial.tooltip",
                        DEFAULTS.spatial,
                        () -> tts.spatial,
                        value -> tts.spatial = value),
                integerOption(
                        "friendai.config.voice.tts.spatial_range",
                        "friendai.config.voice.tts.spatial_range.tooltip",
                        DEFAULTS.spatialRange,
                        TtsSection.MIN_SPATIAL_RANGE,
                        TtsSection.MAX_SPATIAL_RANGE,
                        () -> tts.spatialRange,
                        value -> tts.spatialRange = value),
                Option.<Double>createBuilder()
                        .name(tr("friendai.config.voice.tts.spatial_min_volume"))
                        .description(OptionDescription.of(tr("friendai.config.voice.tts.spatial_min_volume.tooltip")))
                        .binding(
                                DEFAULTS.spatialMinVolume,
                                () -> tts.spatialMinVolume,
                                value -> tts.spatialMinVolume = value)
                        .controller(o -> DoubleSliderControllerBuilder.create(o)
                                .range(TtsSection.MIN_SPATIAL_VOLUME, 1.0)
                                .step(0.01))
                        .build());
    }

    private static Option<Integer> integerOption(
            String name,
            String tooltip,
            int defaultValue,
            int min,
            int max,
            Supplier<Integer> getter,
            Consumer<Integer> setter) {
        return Option.<Integer>createBuilder()
                .name(tr(name))
                .description(OptionDescription.of(tr(tooltip)))
                .binding(defaultValue, getter, setter)
                .controller(o -> IntegerFieldControllerBuilder.create(o).range(min, max))
                .build();
    }
}
