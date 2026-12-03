package dev.friendai.server.agent.chat;

import com.google.gson.JsonParseException;
import dev.friendai.FriendaiMod;
import dev.friendai.common.Components;
import dev.friendai.features.social.TopicBank;
import dev.friendai.foundation.text.UserMessage;
import java.io.IOException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;

/** Resolves composed companion speech in its configured language. */
final class CompanionTranslations {
    private static final Map<String, String> SHIPPED_LOCALES = Map.of(
            "en", "en_us",
            "de", "de_de",
            "es", "es_es",
            "fr", "fr_fr",
            "pt", "pt_br",
            "ru", "ru_ru",
            "uk", "uk_ua",
            "zh", "zh_cn");
    private static final Map<String, Map<String, String>> TRANSLATIONS = new ConcurrentHashMap<>();

    private CompanionTranslations() {}

    static Component resolve(UserMessage message, String personaLanguage) {
        if (personaLanguage != null && !personaLanguage.isBlank()) {
            String code = TopicBank.codeOf(personaLanguage);
            String locale = SHIPPED_LOCALES.get(
                    Locale.forLanguageTag(code.replace('_', '-')).getLanguage());
            if (locale != null) {
                var translations = TRANSLATIONS.computeIfAbsent(locale, CompanionTranslations::load);
                String template = translations.get(message.key());
                if (template != null) {
                    if (message.args().isEmpty()) return Component.literal(template);
                    Object[] args = message.args().stream()
                            .map(arg -> arg instanceof UserMessage nested
                                    ? resolve(nested, personaLanguage).getString()
                                    : arg)
                            .toArray();
                    return Component.literal(String.format(Locale.ROOT, template, args));
                }
            }
        }
        // Auto and unsupported persona languages keep the game's existing localization.
        return Components.of(message);
    }

    private static Map<String, String> load(String locale) {
        String resource = "/assets/friendai/lang/" + locale + ".json";
        try (var stream = CompanionTranslations.class.getResourceAsStream(resource)) {
            if (stream == null) {
                FriendaiMod.LOGGER.warn("Missing companion translation resource {}", resource);
                return Map.of();
            }
            var translations = new HashMap<String, String>();
            Language.loadFromJson(stream, translations::put);
            return Map.copyOf(translations);
        } catch (IOException | JsonParseException e) {
            FriendaiMod.LOGGER.warn("Could not load companion translations from {}", resource, e);
            return Map.of();
        }
    }
}
