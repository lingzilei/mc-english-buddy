package dev.friendai.client.voice;

import dev.friendai.client.FriendaiClient;
import dev.friendai.infrastructure.config.ClientConfig;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.server.level.ServerPlayer;

/**
 * The companion's and the player's Live subtitles drawn together in a real world, with the owner's own companion
 * in it. The pixels are the evidence: the name tag has its colour while it is on and is gone when it is off, and a
 * rename and a colour setting reach the screen. The pictures go to {@code build/client-gametest-shots} so a person
 * can look at them. In the package of the HUD because the Live subtitle state is package-private.
 */
public final class SpeechCaptionScreenshotTests implements FabricClientGameTest {
    private static final String COMPANION_SPEECH = "Look, a cave! 看，有个山洞！";
    private static final String PLAYER_SPEECH = "我要去挖矿";
    private static final int GOLD = 0xFFAA00;
    private static final int GRAY = 0xAAAAAA;
    private static final int GREEN = 0x55FF55;
    private static final int FADE_TICKS = 40;

    @Override
    public void runTest(ClientGameTestContext context) {
        Path shots = shotsDirectory(context.computeOnClient(mc -> mc.gameDirectory.toPath()));
        var configuration = FriendaiClient.runtime().configuration();
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            world.getServer().runOnServer(server -> {
                ServerPlayer owner = world.getConnection().getServerPlayer();
                ServerRuntimeRegistry.getOrCreate(server)
                        .companions()
                        .summon(owner)
                        .applyName("Max");
            });
            await(context, "the client sees Max", "Max");
            context.runOnClient(mc -> VoiceState.setLiveMicrophone(
                    VoiceState.Kind.LIVE,
                    COMPANION_SPEECH,
                    PLAYER_SPEECH,
                    ClientConfig.TtsSection.DEFAULT_CAPTION_FADE_MILLIS));
            context.waitTicks(FADE_TICKS);

            BufferedImage withName = capture(context, shots, "caption_name_on");
            require(count(withName, GOLD) > 0, "the name tag was not drawn in its colour");
            require(count(withName, GRAY) > 0, "the player's Live line was not drawn in its colour");

            update(context, tts -> tts.captionSpeakerLabel = false);
            BufferedImage withoutName = capture(context, shots, "caption_name_off");
            require(count(withoutName, GOLD) == 0, "the name tag is still drawn after it was switched off");

            world.getServer()
                    .runOnServer(server -> ServerRuntimeRegistry.getOrCreate(server)
                            .companions()
                            .find(world.getConnection().getServerPlayer().getUUID())
                            .orElseThrow()
                            .applyName("Nova"));
            update(context, tts -> {
                tts.captionSpeakerLabel = true;
                tts.captionSpeakerColor = "#55FF55";
            });
            await(context, "the client sees the new name", "Nova");
            BufferedImage renamed = capture(context, shots, "caption_renamed_green");
            require(count(renamed, GREEN) > 0, "the configured name colour did not reach the screen");
            require(count(renamed, GOLD) == 0, "the old name colour is still drawn after the setting changed");
        } finally {
            context.runOnClient(mc -> VoiceState.releaseLiveMicrophone());
            configuration.save(ClientConfig.defaults());
        }
        System.out.println("FRIENDAI_CAPTIONS PASS: name tag, rename and colours on screen; pictures in " + shots);
    }

    private static void update(
            ClientGameTestContext context, java.util.function.Consumer<ClientConfig.TtsSection> edit) {
        context.runOnClient(mc -> {
            ClientConfig config = FriendaiClient.clientConfig();
            edit.accept(config.voice.tts);
            FriendaiClient.runtime().configuration().save(config);
        });
        context.waitTicks(5);
    }

    private static void await(ClientGameTestContext context, String what, String name) {
        context.waitFor(mc -> name.equals(SpeechCaptionHud.companionName()), 400);
        System.out.println("FRIENDAI_CAPTIONS: " + what);
    }

    private static BufferedImage capture(ClientGameTestContext context, Path shots, String name) {
        Path file = context.takeScreenshot(
                TestScreenshotOptions.of(name).disableCounterPrefix().withDestinationDir(shots));
        System.out.println("FRIENDAI_SHOT: " + file.toAbsolutePath());
        try {
            return ImageIO.read(file.toFile());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** Pixels of exactly this colour in the lower middle of the picture, where the subtitles are. */
    private static int count(BufferedImage image, int rgb) {
        int count = 0;
        for (int y = image.getHeight() / 2; y < image.getHeight(); y++) {
            for (int x = image.getWidth() / 5; x < image.getWidth() * 4 / 5; x++) {
                if ((image.getRGB(x, y) & 0xFFFFFF) == rgb) count++;
            }
        }
        return count;
    }

    private static Path shotsDirectory(Path gameDirectory) {
        // Loom runs client GameTests in build/run/clientGameTest; the pictures belong in build/client-gametest-shots.
        Path gameDir = gameDirectory.toAbsolutePath().normalize();
        for (Path dir = gameDir; dir != null; dir = dir.getParent()) {
            Path name = dir.getFileName();
            if (name != null && name.toString().equals("build")) return dir.resolve("client-gametest-shots");
        }
        return gameDir.resolve("screenshots");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
