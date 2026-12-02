package dev.friendai.client.voice;

import net.minecraft.client.player.LocalPlayer;

/** Reduces observable player hazards to fixed signals for an active real-time voice session. */
final class LiveGameAlerts {
    private static final float LOW_HEALTH_FRACTION = 0.30F;
    private static final long MIN_ALERT_INTERVAL_MS = 15_000;

    private boolean fireAnnounced;
    private boolean lowHealthAnnounced;
    private boolean hasAnnounced;
    private long lastAlertAt;

    String observe(LocalPlayer player, boolean live, long nowMillis) {
        if (!live || player == null || !player.isAlive() || player.isSpectator()) {
            reset();
            return null;
        }
        return observe(
                true, player.isOnFire() || player.isInLava(), player.getHealth(), player.getMaxHealth(), nowMillis);
    }

    String observe(boolean live, boolean burning, float health, float maxHealth, long nowMillis) {
        if (!live) {
            reset();
            return null;
        }

        boolean lowHealth = health > 0 && health < maxHealth * LOW_HEALTH_FRACTION;
        // A recovered hazard may be announced again, even if another hazard is still active.
        if (!burning) fireAnnounced = false;
        if (!lowHealth) lowHealthAnnounced = false;
        if (hasAnnounced && nowMillis - lastAlertAt < MIN_ALERT_INTERVAL_MS) return null;

        if (burning && !fireAnnounced) {
            fireAnnounced = true;
            return recordAlert("on_fire", nowMillis);
        }
        if (lowHealth && !lowHealthAnnounced) {
            lowHealthAnnounced = true;
            return recordAlert("low_health", nowMillis);
        }
        return null;
    }

    void reset() {
        fireAnnounced = false;
        lowHealthAnnounced = false;
        hasAnnounced = false;
    }

    private String recordAlert(String id, long nowMillis) {
        hasAnnounced = true;
        lastAlertAt = nowMillis;
        return id;
    }
}
