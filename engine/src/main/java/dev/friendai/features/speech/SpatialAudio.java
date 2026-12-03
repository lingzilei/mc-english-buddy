package dev.friendai.features.speech;

/**
 * Turns listener/source geometry into per-ear gains. Yaw follows Minecraft conventions (0 = south,
 * 90 = west); front and back deliberately sound the same, so only the side and the distance matter.
 */
public final class SpatialAudio {
    private static final double SQRT_HALF = Math.sqrt(0.5);
    private static final double EPSILON = 1e-9;

    /** Both channels at centre and full distance level. */
    public static final Mix CENTER = new Mix(SQRT_HALF, SQRT_HALF, 1.0, 0.0);

    /**
     * Share of the range, at its far end, over which a direct owner reply blends into the centred full-level "phone"
     * sound it has beyond the range. Without it the level sat at its floor and jumped to full and centre at the edge;
     * a quarter (16 of the default 64 blocks, about three seconds of sprinting) keeps the change gradual while the
     * nearer three quarters keep their direction.
     */
    static final double PHONE_BLEND_SHARE = 0.25;

    private SpatialAudio() {}

    /** One listener-relative result: channel gains, the attenuation on its own, and the distance. */
    public record Mix(double left, double right, double level, double distance) {}

    public static Mix mix(
            double listenerX,
            double listenerY,
            double listenerZ,
            double yawDegrees,
            double sourceX,
            double sourceY,
            double sourceZ,
            double range) {
        return mix(listenerX, listenerY, listenerZ, yawDegrees, sourceX, sourceY, sourceZ, range, 0.0);
    }

    /** A positive minimum keeps a direct owner's reply audible after it leaves the directional range. */
    public static Mix mix(
            double listenerX,
            double listenerY,
            double listenerZ,
            double yawDegrees,
            double sourceX,
            double sourceY,
            double sourceZ,
            double range,
            double minimumLevel) {
        double dx = sourceX - listenerX;
        double dy = sourceY - listenerY;
        double dz = sourceZ - listenerZ;
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        double level = range <= 0 ? 1.0 : Math.max(0.0, Math.min(1.0, 1.0 - distance / range));
        if (level <= 0) {
            if (minimumLevel > 0.0) return CENTER;
            return new Mix(0.0, 0.0, 0.0, distance);
        }
        level = Math.max(level, minimumLevel);
        double horizontal = Math.hypot(dx, dz);
        double pan = 0.0;
        if (horizontal > EPSILON) {
            double yaw = Math.toRadians(yawDegrees);
            double rightX = -Math.cos(yaw);
            double rightZ = -Math.sin(yaw);
            pan = Math.max(-1.0, Math.min(1.0, (dx * rightX + dz * rightZ) / horizontal));
        }
        if (minimumLevel > 0.0) {
            double blendStart = range * (1.0 - PHONE_BLEND_SHARE);
            if (distance > blendStart) {
                double t = (distance - blendStart) / (range - blendStart);
                double phone = t * t * (3.0 - 2.0 * t); // smoothstep: no kink where the blend starts or ends
                level += (1.0 - level) * phone;
                pan *= 1.0 - phone;
            }
        }
        double angle = (pan + 1.0) * Math.PI / 4.0;
        return new Mix(Math.cos(angle) * level, Math.sin(angle) * level, level, distance);
    }
}
