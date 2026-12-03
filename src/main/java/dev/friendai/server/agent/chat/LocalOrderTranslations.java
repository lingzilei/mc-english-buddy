package dev.friendai.server.agent.chat;

import com.google.gson.JsonParseException;
import dev.friendai.FriendaiMod;
import dev.friendai.features.social.TopicBank;
import java.io.IOException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;

/** Resolves a plain-text acknowledgment independently of the player's UI language. */
final class LocalOrderTranslations {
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

    private LocalOrderTranslations() {}

    static String resolve(String key, String personaLanguage) {
        if (personaLanguage != null && !personaLanguage.isBlank()) {
            String code = TopicBank.codeOf(personaLanguage);
            String locale = SHIPPED_LOCALES.get(
                    Locale.forLanguageTag(code.replace('_', '-')).getLanguage());
            if (locale != null) {
                String translated = TRANSLATIONS
                        .computeIfAbsent(locale, LocalOrderTranslations::load)
                        .get(key);
                if (translated != null) {
                    return translated;
                }
            }
        }
        // Auto and unsupported persona languages keep the game's existing localization.
        return Component.translatable(key).getString();
    }

    private static Map<String, String> load(String locale) {
        String resource = "/assets/friendai/lang/" + locale + ".json";
        try (var stream = LocalOrderTranslations.class.getResourceAsStream(resource)) {
            if (stream == null) {
                FriendaiMod.LOGGER.warn("Missing local order translation resource {}", resource);
                return Map.of();
            }
            var translations = new HashMap<String, String>();
            Language.loadFromJson(stream, translations::put);
            return Map.copyOf(translations);
        } catch (IOException | JsonParseException e) {
            FriendaiMod.LOGGER.warn("Could not load local order translations from {}", resource, e);
            return Map.of();
        }
    }
}
