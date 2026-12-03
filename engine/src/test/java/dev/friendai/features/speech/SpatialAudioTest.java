package dev.friendai.features.speech;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SpatialAudioTest {
    private static final double EPS = 1e-6;

    @Test
    void centerAheadIsBalancedAndAttenuated() {
        SpatialAudio.Mix mix = SpatialAudio.mix(0, 0, 0, 0, 0, 0, 10, 16);
        assertEquals(0.375 * Math.sqrt(0.5), mix.left(), EPS);
        assertEquals(0.375 * Math.sqrt(0.5), mix.right(), EPS);
        assertEquals(0.375, mix.level(), EPS);
        assertEquals(10, mix.distance(), EPS);
    }

    @Test
    void sourceToTheRightFavoursTheRightChannel() {
        // Facing south (yaw 0), the right hand points west (-X).
        SpatialAudio.Mix mix = SpatialAudio.mix(0, 0, 0, 0, -10, 0, 0, 16);
        assertEquals(0.0, mix.left(), EPS);
        assertEquals(0.375, mix.right(), EPS);
    }

    @Test
    void sourceToTheLeftFavoursTheLeftChannel() {
        SpatialAudio.Mix mix = SpatialAudio.mix(0, 0, 0, 0, 10, 0, 0, 16);
        assertEquals(0.375, mix.left(), EPS);
        assertEquals(0.0, mix.right(), EPS);
    }

    @Test
    void behindIsCentered() {
        SpatialAudio.Mix mix = SpatialAudio.mix(0, 0, 0, 0, 0, 0, -10, 16);
        assertEquals(0.375 * Math.sqrt(0.5), mix.left(), EPS);
        assertEquals(0.375 * Math.sqrt(0.5), mix.right(), EPS);
    }

    @Test
    void directlyAboveIsCentered() {
        SpatialAudio.Mix mix = SpatialAudio.mix(0, 0, 0, 0, 0, 10, 0, 16);
        assertEquals(0.375 * Math.sqrt(0.5), mix.left(), EPS);
        assertEquals(0.375 * Math.sqrt(0.5), mix.right(), EPS);
    }

    @Test
    void yawTurnsThePan() {
        // Facing west (yaw 90) puts the same western source ahead: centred.
        SpatialAudio.Mix mix = SpatialAudio.mix(0, 0, 0, 90, -10, 0, 0, 16);
        assertEquals(0.375 * Math.sqrt(0.5), mix.left(), EPS);
        assertEquals(0.375 * Math.sqrt(0.5), mix.right(), EPS);
    }

    @Test
    void atOrBeyondRangeIsSilent() {
        SpatialAudio.Mix at = SpatialAudio.mix(0, 0, 0, 0, 0, 0, 16, 16);
        assertEquals(0.0, at.left(), EPS);
        assertEquals(0.0, at.right(), EPS);
        assertEquals(0.0, at.level(), EPS);
        SpatialAudio.Mix beyond = SpatialAudio.mix(0, 0, 0, 0, 0, 0, 40, 16);
        assertEquals(0.0, beyond.left(), EPS);
        assertEquals(0.0, beyond.right(), EPS);
    }

    @Test
    void ownerReplyStillHasDirectionAndAudibleLevelBeforeThePhoneBlend() {
        SpatialAudio.Mix near = SpatialAudio.mix(0, 0, 0, 0, -11, 0, 0, 16, 0.35);
        assertEquals(0.0, near.left(), EPS);
        assertEquals(0.35, near.right(), EPS);
        assertEquals(0.35, near.level(), EPS);
    }

    @Test
    void ownerReplyBlendsIntoCentredFullLevelOverTheLastQuarterWithoutAJump() {
        double range = 64;
        double step = 0.01;
        // From one block out: at the listener itself the pan is undefined and starts centred.
        SpatialAudio.Mix previous = SpatialAudio.mix(0, 0, 0, 0, -1, 0, 0, range, 0.35);
        double blendStart = range * 0.75;
        for (double d = 1 + step; d <= range + 4; d += step) {
            // Due west while facing south: the source sits fully on the right before the blend.
            SpatialAudio.Mix mix = SpatialAudio.mix(0, 0, 0, 0, -d, 0, 0, range, 0.35);
            assertTrue(
                    Math.abs(mix.left() - previous.left()) < 0.01 && Math.abs(mix.right() - previous.right()) < 0.01,
                    "no jump in either channel at " + d + ": " + previous + " -> " + mix);
            if (d <= blendStart) {
                assertTrue(mix.level() <= previous.level() + EPS, "quieter with distance before the blend at " + d);
            } else {
                assertTrue(mix.level() >= previous.level() - EPS, "louder towards the phone sound at " + d);
                assertTrue(mix.left() >= previous.left() - EPS, "the pan returns to the centre at " + d);
            }
            previous = mix;
        }
        SpatialAudio.Mix edge = SpatialAudio.mix(0, 0, 0, 0, -range + 1e-6, 0, 0, range, 0.35);
        assertEquals(SpatialAudio.CENTER.left(), edge.left(), 1e-6);
        assertEquals(SpatialAudio.CENTER.level(), edge.level(), 1e-6);
        SpatialAudio.Mix beforeBlend = SpatialAudio.mix(0, 0, 0, 0, -blendStart, 0, 0, range, 0.35);
        assertEquals(0.0, beforeBlend.left(), EPS, "the nearer three quarters keep their direction");
        assertEquals(0.35, beforeBlend.level(), EPS);
    }

    @Test
    void ownerReplyBeyondTheDirectionalRangeIsCenteredAtFullLevel() {
        assertEquals(SpatialAudio.CENTER, SpatialAudio.mix(0, 0, 0, 0, -16, 0, 0, 16, 0.35));
        assertEquals(SpatialAudio.CENTER, SpatialAudio.mix(0, 0, 0, 0, -400, 0, 0, 16, 0.35));
    }

    @Test
    void zeroRangeMeansFullVolume() {
        SpatialAudio.Mix mix = SpatialAudio.mix(0, 0, 0, 0, 0, 0, 10, 0);
        assertEquals(Math.sqrt(0.5), mix.left(), EPS);
        assertEquals(Math.sqrt(0.5), mix.right(), EPS);
        assertEquals(1.0, mix.level(), EPS);
    }

    @Test
    void sourceAtTheListenerIsCenteredAtFullLevel() {
        SpatialAudio.Mix mix = SpatialAudio.mix(0, 0, 0, 0, 0, 0, 0, 16);
        assertEquals(0.0, mix.distance(), EPS);
        assertEquals(1.0, mix.level(), EPS);
        assertEquals(Math.sqrt(0.5), mix.left(), EPS);
        assertEquals(Math.sqrt(0.5), mix.right(), EPS);
    }

    @Test
    void leftAndRightNeverExceedOne() {
        SpatialAudio.Mix mix = SpatialAudio.mix(0, 0, 0, 0, -1, 0, 0, 16);
        assertTrue(mix.left() >= 0 && mix.left() <= 1);
        assertTrue(mix.right() >= 0 && mix.right() <= 1);
    }
}
