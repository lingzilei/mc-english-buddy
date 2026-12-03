package dev.friendai.features.social;

import java.util.Locale;

/** The server's pacing preset for companion-initiated conversation. */
public enum ProactiveChatFrequency {
    QUIET(360, 480, 6),
    NORMAL(180, 300, 12),
    CHATTY(90, 180, 24);

    private final int minIntervalTicks;
    private final int maxIntervalTicks;
    private final int hourlyLimit;

    ProactiveChatFrequency(int minSeconds, int maxSeconds, int hourlyLimit) {
        this.minIntervalTicks = minSeconds * 20;
        this.maxIntervalTicks = maxSeconds * 20;
        this.hourlyLimit = hourlyLimit;
    }

    public int minIntervalTicks() {
        return minIntervalTicks;
    }

    public int maxIntervalTicks() {
        return maxIntervalTicks;
    }

    public int hourlyLimit() {
        return hourlyLimit;
    }

    public String configValue() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static ProactiveChatFrequency fromName(String stored) {
        if (stored == null) {
            return null;
        }
        return switch (stored.strip().toLowerCase(Locale.ROOT)) {
            case "quiet" -> QUIET;
            case "normal" -> NORMAL;
            case "chatty" -> CHATTY;
            default -> null;
        };
    }

    public static ProactiveChatFrequency parse(String stored) {
        ProactiveChatFrequency frequency = fromName(stored);
        return frequency == null ? CHATTY : frequency;
    }
}
