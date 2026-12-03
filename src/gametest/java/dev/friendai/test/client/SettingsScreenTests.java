package dev.friendai.test.client;

import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import com.mojang.blaze3d.platform.InputConstants;
import dev.friendai.client.FriendaiClient;
import dev.friendai.client.companion.session.CompanionClientSession;
import dev.friendai.client.config.FriendaiConfigScreen;
import dev.friendai.client.config.ModelCache;
import dev.friendai.client.ui.CompanionControlScreen;
import dev.friendai.client.ui.CompanionRequests;
import dev.friendai.features.speech.stt.SttPresets;
import dev.friendai.features.speech.tts.TtsPresets;
import dev.friendai.foundation.limits.RateLimiter;
import dev.friendai.infrastructure.config.ClientConfig;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.presentation.companion.CompanionSnapshot;
import dev.friendai.server.net.Operators;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import dev.friendai.testutil.MockHttpServer;
import dev.isxander.yacl3.api.ButtonOption;
import dev.isxander.yacl3.api.Option;
import dev.isxander.yacl3.api.utils.Dimension;
import dev.isxander.yacl3.gui.YACLScreen;
import dev.isxander.yacl3.gui.controllers.PopupControllerScreen;
import dev.isxander.yacl3.gui.controllers.dropdown.DropdownStringController;
import dev.isxander.yacl3.gui.controllers.dropdown.DropdownStringControllerElement;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.TabButton;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;

/** Real YACL screens in the isolated client-GameTest directory; never calls a paid service. */
public final class SettingsScreenTests implements FabricClientGameTest {
    /** Upper bound on the Tab presses one scenario may spend, so a focus bug fails instead of looping. */
    private static final int KEYBOARD_TAB_LIMIT = 32;

    /** The server-side access state the non-operator scenario must put back before its world closes. */
    private record AccessState(
            boolean operator, GameProfile singleplayerProfile, NameAndId player, RateLimiter controlLimiter) {}

    private final List<String> failures = new ArrayList<>();
    private int passed;
    private Path shotsDir;

    @Override
    public void runTest(ClientGameTestContext context) {
        shotsDir = resolveShotsDir(context.computeOnClient(mc -> mc.gameDirectory.toPath()));
        int originalScale = context.computeOnClient(mc -> mc.options.guiScale().get());
        for (String locale : List.of("en_us", "ru_ru", "de_de", "fr_fr", "es_es", "pt_br", "zh_cn", "uk_ua")) {
            var reload = context.computeOnClient(mc -> {
                mc.getLanguageManager().setSelected(locale);
                return mc.reloadResourcePacks();
            });
            context.waitFor(mc -> reload.isDone());
            reload.join();
            if (locale.equals("en_us")) {
                context.runOnClient(mc -> mc.setScreenAndShow(FriendaiConfigScreen.create(new TitleScreen())));
                context.waitTicks(2);
                capture(context, "settings_tab_en_us");
            }
            if (locale.equals("en_us")) {
                // Functional checks address options by translation key, so they do not depend on the
                // language; the per-locale loop above already covers every translation's layout.
                runCases(context);
            }
            check(context, "settings fit " + locale, c -> {
                c.runOnClient(mc -> {
                    mc.options.guiScale().set(4);
                    mc.setScreenAndShow(FriendaiConfigScreen.create(new TitleScreen()));
                });
                c.waitTicks(2);
                c.runOnClient(mc -> {
                    Screen screen = mc.gui.screen();
                    require(screen instanceof YACLScreen, "Expected Friendai settings for " + locale);
                    for (var child : screen.children()) {
                        if (child instanceof AbstractButton button && button.visible) {
                            int width = mc.font.width(button.getMessage());
                            require(
                                    width <= button.getWidth() - 4,
                                    locale + " button clipped: \""
                                            + button.getMessage().getString() + "\" needs " + width + "px, has "
                                            + button.getWidth());
                        }
                    }
                });
                if (locale.equals("en_us") || locale.equals("ru_ru")) {
                    capture(c, "settings_tab_" + locale + "_gui_scale_4");
                }
            });
            check(context, "companion menu fit " + locale, c -> {
                c.runOnClient(mc -> mc.setScreenAndShow(
                        new CompanionControlScreen(new TitleScreen(), new CompanionClientSession())));
                c.waitTicks(2);
                c.runOnClient(mc -> {
                    Screen menu = mc.gui.screen();
                    require(menu instanceof CompanionControlScreen, "Expected companion menu for " + locale);
                    java.util.List<String> railLabels = new java.util.ArrayList<>();
                    for (var child : menu.children()) {
                        if (child instanceof AbstractButton button
                                && button.visible
                                && button.getMessage().getString().length() > 0
                                && button.getHeight() < 24) {
                            railLabels.add(button.getMessage().getString());
                        }
                    }
                    require(
                            new java.util.HashSet<>(railLabels).size() == railLabels.size(),
                            locale + " companion rail repeats a label: " + railLabels);
                    require(
                            railLabels.contains(Component.translatable("friendai.menu.tab.feeling")
                                    .getString()),
                            locale + " companion rail is missing Feeling: " + railLabels);
                    for (var child : menu.children()) {
                        if (child instanceof AbstractButton button && button.visible) {
                            int width = mc.font.width(button.getMessage());
                            require(
                                    width <= button.getWidth() - 4,
                                    locale + " companion menu button clipped: \""
                                            + button.getMessage().getString() + "\" needs " + width + "px, has "
                                            + button.getWidth());
                        }
                    }
                });
                if (locale.equals("en_us") || locale.equals("ru_ru")) {
                    // A rebuild moves the rail for a frame or two; let it settle so the capture is one frame's truth.
                    c.waitTicks(4);
                    capture(c, "companion_menu_" + locale + "_gui_scale_4");
                }
            });
            context.setScreen(TitleScreen::new);
        }
        context.runOnClient(mc -> mc.options.guiScale().set(originalScale));
        // TODO 49.6: the operator-only rail is a server decision, so prove it over a real connection.
        check(context, "companion menu hides the operator rail from a non-operator", c -> {
            try (TestSingleplayerContext world = c.worldBuilder().create()) {
                TestServerContext server = world.getServer();
                AccessState original = server.computeOnServer(s -> {
                    ServerPlayer player = world.getConnection().getServerPlayer();
                    return new AccessState(
                            s.getPlayerList().isOp(player.nameAndId()),
                            s.getSingleplayerProfile(),
                            player.nameAndId(),
                            ServerRuntimeRegistry.getOrCreate(s)
                                    .protocolConnections()
                                    .controlLimiter());
                });
                try {
                    server.runOnServer(s -> {
                        ServerPlayer player = world.getConnection().getServerPlayer();
                        s.getPlayerList().op(player.nameAndId());
                        require(Operators.isOperator(player), "operator precondition failed");
                        // The clock stays within one admission interval even if rendering slows down.
                        ServerRuntimeRegistry.getOrCreate(s)
                                .protocolConnections()
                                .setControlLimiterForTest(new RateLimiter(300, () -> 0));
                    });
                    c.waitFor(mc -> CompanionRequests.serverSupported(), 400);
                    c.runOnClient(mc -> mc.setScreenAndShow(
                            new CompanionControlScreen(new TitleScreen(), FriendaiClient.companionSession())));
                    waitForAccessSnapshot(c, world, true);
                    c.waitTicks(3);
                    c.runOnClient(mc -> {
                        Screen menu = mc.gui.screen();
                        require(menu instanceof CompanionControlScreen, "operator menu closed: " + menu);
                        require(showsButton(menu, "friendai.menu.tab.log"), "operator rail is missing Log");
                        require(showsButton(menu, "friendai.menu.tab.debug"), "operator rail is missing Debug");
                    });
                    // A LAN guest is not in the ops list and is not the singleplayer owner, so the
                    // server must answer with a snapshot that hides the operator group.
                    server.runOnServer(s -> {
                        ServerPlayer player = world.getConnection().getServerPlayer();
                        s.getPlayerList().deop(player.nameAndId());
                        s.setSingleplayerProfile(new GameProfile(UUID.randomUUID(), "friendai-non-operator"));
                        require(
                                !Commands.LEVEL_GAMEMASTERS.check(player.permissions()),
                                "permission level was not cleared");
                        require(!Operators.isOperator(player), "player still counts as an operator");
                    });
                    c.runOnClient(mc -> {
                        mc.setScreenAndShow(new TitleScreen());
                        mc.setScreenAndShow(
                                new CompanionControlScreen(new TitleScreen(), FriendaiClient.companionSession()));
                    });
                    waitForAccessSnapshot(c, world, false);
                    c.waitTicks(3);
                    c.runOnClient(mc -> {
                        Screen menu = mc.gui.screen();
                        require(menu instanceof CompanionControlScreen, "non-operator menu closed: " + menu);
                        require(!showsButton(menu, "friendai.menu.tab.log"), "Log is still on the non-operator rail");
                        require(
                                !showsButton(menu, "friendai.menu.tab.debug"),
                                "Debug is still on the non-operator rail");
                        require(
                                showsButton(menu, "friendai.menu.tab.feeling"),
                                "Feeling is missing from the non-operator rail");
                        require(
                                showsButtonLabel(menu, CommonComponents.GUI_DONE.getString()),
                                "Done is missing from the non-operator menu");
                        for (var child : menu.children()) {
                            if (child instanceof AbstractButton button && button.visible) {
                                int width = mc.font.width(button.getMessage());
                                require(
                                        width <= button.getWidth() - 4,
                                        "non-operator button clipped: \""
                                                + button.getMessage().getString() + "\" needs " + width + "px, has "
                                                + button.getWidth());
                            }
                        }
                        CompanionSnapshot snapshot = clientSnapshot();
                        require(snapshot != null, "the non-operator menu received no snapshot");
                        require(!snapshot.operator(), "snapshot still marks the client an operator");
                        require(snapshot.newLog().isEmpty(), "non-operator snapshot carries the log");
                        require(snapshot.perception().isEmpty(), "non-operator snapshot carries perception");
                        require(snapshot.toolNames().isEmpty(), "non-operator snapshot carries tool names");
                    });
                    capture(c, "companion_menu_non_operator");
                    require(c.tryClickScreenButton("gui.done"), "non-operator Done did not respond");
                    c.waitForScreen(TitleScreen.class);
                } finally {
                    server.runOnServer(s -> {
                        ServerRuntimeRegistry.getOrCreate(s)
                                .protocolConnections()
                                .setControlLimiterForTest(original.controlLimiter());
                        s.setSingleplayerProfile(original.singleplayerProfile());
                        if (original.operator()) s.getPlayerList().op(original.player());
                        else s.getPlayerList().deop(original.player());
                    });
                }
            }
        });
        if (!failures.isEmpty()) throw new AssertionError(String.join("\n", failures));
        System.out.println("FRIENDAI_SETTINGS: all " + passed
                + " scenarios passed (8 languages, GUI scale 4, non-operator menu in a real world)");
    }

    private void runCases(ClientGameTestContext context) {
        check(context, "a search that keeps only root options stays buildable", c -> {
            Screen[] before = new Screen[1];
            c.runOnClient(mc -> {
                mc.setScreenAndShow(FriendaiConfigScreen.create(new TitleScreen()));
                before[0] = mc.gui.screen();
                // "copy" matches the Logs category's root button only, so every other category it
                // reaches loses all its groups; one of them used to throw while the screen rebuilt.
                set("friendai.config.nav.search", "copy");
            });
            c.waitTicks(3);
            c.runOnClient(mc -> {
                require(mc.gui.screen() instanceof YACLScreen, "the search left the settings on " + mc.gui.screen());
                require(mc.gui.screen() != before[0], "the filtered rebuild never replaced the screen");
                set("friendai.config.nav.search", "");
            });
            c.waitTicks(3);
        });
        check(context, "click a suggested model with custom input allowed", c -> {
            c.runOnClient(mc -> {
                ModelCache.put("anthropic", List.of("deepseek-v4-pro", "deepseek-v4-flash"));
                mc.setScreenAndShow(FriendaiConfigScreen.create(new TitleScreen()));
                var widget = (DropdownStringControllerElement) option("friendai.config.model")
                        .controller()
                        .provideWidget(screen(), Dimension.ofInt(20, 200, 300, 20));
                set("friendai.config.model", "dee");
                widget.createDropdownWidget();
                var popup = widget.dropdownWidget();
                int top = 0;
                while (top < screenHeight(mc) && !popup.isMouseOver(100, top)) top++;
                require(top < screenHeight(mc), "suggestions have no clickable area");
                int index = widget.computeMatchingValues().indexOf("deepseek-v4-flash");
                require(index >= 0, "expected suggestion is missing");
                double y = top + index * popup.entryHeight() + popup.entryHeight() / 2.0;
                mc.gui.screen().mouseMoved(100, y);
                mc.gui.screen().mouseClicked(new MouseButtonEvent(100, y, new MouseButtonInfo(0, 0)), false);
                require(
                        option("friendai.config.model").pendingValue().equals("deepseek-v4-flash"),
                        "click did not select the suggestion; actual="
                                + option("friendai.config.model").pendingValue());
                screen().finishOrSave();
                require(server().profiles.get("main").model.equals("deepseek-v4-flash"), "clicked model did not save");
            });
        });
        check(context, "all ordinary fields persist", c -> {
            c.runOnClient(mc -> {
                Map<String, Object> edits = Map.ofEntries(
                        Map.entry("friendai.config.base_url", "http://localhost:12345/v1"),
                        Map.entry("friendai.config.api_key", "test-key"),
                        Map.entry("friendai.config.model", "test-model"),
                        Map.entry("friendai.config.temperature", 1.2),
                        Map.entry("friendai.config.max_tokens", 2048),
                        Map.entry("friendai.config.companion.name", "Tester"),
                        Map.entry("friendai.config.companion.description", "Test description"),
                        Map.entry("friendai.config.companion.language", "en"),
                        Map.entry("friendai.config.companion.hint_language", "zh"),
                        Map.entry("friendai.config.companion.respawn_delay", 11),
                        Map.entry("friendai.config.companion.respawn_timeout", 42),
                        Map.entry("friendai.config.companion.respawn_threat_radius", 18),
                        Map.entry("friendai.config.skills.enabled", false),
                        Map.entry("friendai.config.skills.approval", false),
                        Map.entry("friendai.config.skills.budget", 3200),
                        Map.entry("friendai.config.skills.hourly", 9),
                        Map.entry("friendai.config.agent.planner", "secondary"),
                        Map.entry("friendai.config.agent.planner_retries", 3),
                        Map.entry("friendai.config.chat.prefix", "!"),
                        Map.entry("friendai.config.chat.respond_to_name", false),
                        Map.entry("friendai.config.chat.listen_all", true),
                        Map.entry("friendai.config.chat.guests_enabled", false),
                        Map.entry("friendai.config.chat.hearing_radius", 256),
                        Map.entry("friendai.config.chat.proactive_chat_frequency", "normal"),
                        Map.entry("friendai.config.chat.guest_cooldown_seconds", 9),
                        Map.entry("friendai.config.memory.enabled", false),
                        Map.entry("friendai.config.memory.max_fact_chars", 240),
                        Map.entry("friendai.config.memory.max_facts_per_player", 35),
                        Map.entry("friendai.config.memory.max_world_facts", 90),
                        Map.entry("friendai.config.voice.enabled", false),
                        Map.entry("friendai.config.voice.language", "ru"),
                        Map.entry("friendai.config.voice.max_record", 60),
                        Map.entry("friendai.config.voice.tts.enabled", true),
                        Map.entry("friendai.config.voice.tts.speech_emotions", false),
                        Map.entry("friendai.config.voice.tts.caption_linger_ms", 2200),
                        Map.entry("friendai.config.voice.tts.caption_fade_ms", 600),
                        Map.entry("friendai.config.voice.tts.caption_speaker_label", false),
                        Map.entry("friendai.config.voice.tts.caption_speaker_color", "#112233"),
                        Map.entry("friendai.config.voice.tts.caption_companion_color", "#445566"),
                        Map.entry("friendai.config.voice.tts.caption_player_color", "#778899"),
                        Map.entry("friendai.config.voice.tts.volume", 0.4),
                        Map.entry("friendai.config.voice.tts.max_chars", 180),
                        Map.entry("friendai.config.voice.tts.speed", 1.3),
                        Map.entry("friendai.config.voice.tts.spatial", false),
                        Map.entry("friendai.config.voice.tts.spatial_range", 36),
                        Map.entry("friendai.config.voice.tts.spatial_min_volume", 0.42),
                        Map.entry("friendai.config.voice.tts.speak_guests", true));
                edits.forEach(SettingsScreenTests::set);
                screen().finishOrSave();
                // Reopen from the persisted files, rather than inspecting the old widgets.
                mc.setScreenAndShow(FriendaiConfigScreen.create(new TitleScreen()));
                edits.forEach((key, value) -> {
                    if (!key.equals("friendai.config.api_key")) {
                        require(option(key).pendingValue().equals(value), "round trip failed: " + key);
                    }
                });
                require(server().profiles.get("main").apiKey.equals("test-key"), "masked key was not saved");
            });
        });
        check(context, "dropdown lifecycle", c -> {
            c.runOnClient(mc -> {
                YACLScreen screen = screen();
                var widget = (DropdownStringControllerElement) option("friendai.config.model")
                        .controller()
                        .provideWidget(screen, Dimension.ofInt(20, 60, 200, 20));
                set("friendai.config.model", "dropdown-test");
                widget.createDropdownWidget();
                require(mc.gui.screen() instanceof PopupControllerScreen, "dropdown did not open");
                mc.gui.screen().onClose();
                require(mc.gui.screen() == screen, "dropdown did not return to settings");
                set("friendai.config.chat.prefix", "#");
                screen.finishOrSave();
                require(server().chat.prefix.equals("#"), "save after dropdown failed");
            });
        });
        check(context, "edits survive voice rebuild", c -> {
            c.runOnClient(mc -> {
                set("friendai.config.companion.name", "Pending companion");
                set("friendai.config.chat.hearing_radius", 48);
                set("friendai.config.memory.max_world_facts", 75);
                set("friendai.config.voice.max_record", 45);
                set("friendai.config.voice.stt.provider", "openai");
            });
            c.waitTicks(2);
            c.runOnClient(mc -> {
                require(
                        option("friendai.config.companion.name").pendingValue().equals("Pending companion"),
                        "companion draft was lost");
                require(
                        option("friendai.config.chat.hearing_radius")
                                .pendingValue()
                                .equals(48),
                        "chat draft was lost");
                require(
                        option("friendai.config.memory.max_world_facts")
                                .pendingValue()
                                .equals(75),
                        "memory draft was lost");
                require(screen().pendingChanges(), "rebuild disabled Save for unsaved edits");
                screen().finishOrSave();
                require(server().companion.name.equals("Pending companion"), "rebuilt values were not saved");
                require(FriendaiClient.clientConfig().voice.stt.maxRecordSec == 45, "voice field was not saved");
            });
        });
        check(context, "cloud fields save without reveal", c -> {
            c.runOnClient(mc -> set("friendai.config.voice.stt.provider", "openai"));
            c.waitTicks(2);
            c.runOnClient(mc -> {
                set("friendai.config.voice.field.key", "test-key");
                set("friendai.config.voice.field.model", "draft-stt-model");
                set("friendai.config.voice.stt.keywords", "Max, obsidian");
                set("friendai.config.voice.stt.prompt", "A child playing Minecraft.");
                screen().finishOrSave();
                var saved = FriendaiClient.clientConfig().voice.stt.cloud.get("openai");
                require("test-key".equals(saved.apiKey), "cloud key reverted on Save");
                require("draft-stt-model".equals(saved.model), "cloud model reverted on Save");
                var stt = FriendaiClient.clientConfig().voice.stt;
                require(stt.keywords.equals("Max, obsidian"), "custom recognition keywords reverted on Save");
                require(stt.prompt.equals("A child playing Minecraft."), "recognition context reverted on Save");
            });
        });
        check(context, "OpenAI Realtime has a selectable Cedar default", c -> {
            c.runOnClient(mc -> set("friendai.config.voice.tts.provider", "openai_realtime"));
            c.waitTicks(2);
            c.runOnClient(mc -> {
                require(
                        option("friendai.config.voice.field.voice")
                                .pendingValue()
                                .equals("cedar"),
                        "Realtime voice must start at Cedar");
                set("friendai.config.voice.field.voice", "marin");
                screen().finishOrSave();
                var saved = FriendaiClient.clientConfig().voice.tts;
                require(saved.provider.equals("openai_realtime"), "Realtime provider did not save");
                require(saved.cloud.get("openai_realtime").voice.equals("marin"), "Realtime voice did not save");
            });
        });
        check(context, "LLM rebuild keeps voice and other tabs", c -> {
            c.runOnClient(mc -> {
                set("friendai.config.voice.max_record", 55);
                set("friendai.config.chat.prefix", "!");
                set("friendai.config.model", "draft-model");
                button("friendai.config.api_key.show");
            });
            c.waitTicks(2);
            c.runOnClient(mc -> {
                require(
                        option("friendai.config.voice.max_record")
                                .pendingValue()
                                .equals(55),
                        "voice draft was lost");
                require(option("friendai.config.chat.prefix").pendingValue().equals("!"), "chat draft was lost");
                require(option("friendai.config.model").pendingValue().equals("draft-model"), "model draft was lost");
            });
        });
        check(context, "profile selection reloads its fields", c -> {
            c.runOnClient(mc -> {
                set("friendai.config.model", "edited-main");
                set("friendai.config.profile", "secondary");
            });
            c.waitTicks(2);
            c.runOnClient(mc -> {
                require(
                        option("friendai.config.model").pendingValue().equals("secondary-model"),
                        "profile fields did not switch");
                set("friendai.config.profile", "main");
            });
            c.waitTicks(2);
            c.runOnClient(mc -> require(
                    option("friendai.config.model").pendingValue().equals("edited-main"),
                    "leaving a profile lost its edits"));
        });
        check(context, "coach settings survive export and import", c -> {
            c.runOnClient(mc -> {
                var configuration = FriendaiClient.runtime().configuration();
                ServerConfig config = server();
                config.coach.enabled = false;
                config.coach.profile = "secondary";
                configuration.saveServer(config);
                mc.setScreenAndShow(FriendaiConfigScreen.create(new TitleScreen()));
                set("friendai.config.nav.transfer_path", "coach-settings-test-" + UUID.randomUUID() + ".json");
                button("friendai.config.nav.export");

                config.coach.enabled = true;
                config.coach.profile = null;
                configuration.saveServer(config);
                mc.setScreenAndShow(FriendaiConfigScreen.create(new TitleScreen()));
                button("friendai.config.nav.import");
                require(server().coach.enabled, "import wrote settings before Save");
            });
            c.waitTicks(2);
            c.runOnClient(mc -> {
                require(screen().pendingChanges(), "the imported settings could not be saved");
                screen().finishOrSave();
                require(!server().coach.enabled, "the imported coach switch was lost");
                require("secondary".equals(server().coach.profile), "the imported coach profile was lost");
            });
        });
        check(context, "renaming the coach profile keeps it independent of the active model", c -> {
            c.runOnClient(mc -> {
                ServerConfig config = server();
                config.coach.profile = "secondary";
                config.activeProfile = "secondary";
                FriendaiClient.runtime().configuration().saveServer(config);
                mc.setScreenAndShow(FriendaiConfigScreen.create(new TitleScreen()));
                set("friendai.config.nav.profile_name", "guide");
                button("friendai.config.nav.profile_rename");
            });
            c.waitTicks(2);
            c.runOnClient(mc -> {
                require(screen().pendingChanges(), "the renamed profile could not be saved");
                set("friendai.config.profile", "main");
            });
            c.waitTicks(2);
            c.runOnClient(mc -> {
                screen().finishOrSave();
                ServerConfig config = server();
                require("main".equals(config.activeProfile), "the work model did not switch back");
                require("guide".equals(config.coach.profile), "the coach did not keep its renamed profile");
                require("secondary-model".equals(config.profiles.get("guide").model), "the renamed model changed");
            });
        });
        check(context, "documentation returns to editable settings", c -> {
            c.runOnClient(mc -> set("friendai.config.voice.tts.provider", "elevenlabs"));
            c.waitTicks(2);
            c.runOnClient(mc -> {
                button("friendai.config.voice.tts.docs");
                require(mc.gui.screen() instanceof ConfirmLinkScreen, "documentation confirmation missing");
            });
            require(
                    c.tryClickScreenButton("gui.cancel") || c.tryClickScreenButton("gui.no"),
                    "documentation Cancel missing");
            c.waitTicks(2);
            c.runOnClient(mc -> {
                set("friendai.config.chat.prefix", "docs");
                screen().finishOrSave();
                require(server().chat.prefix.equals("docs"), "return from documentation closed the session");
            });
        });
        check(context, "save twice", c -> {
            c.runOnClient(mc -> {
                set("friendai.config.chat.prefix", "first");
                screen().finishOrSave();
            });
            c.waitTicks(2);
            c.runOnClient(mc -> {
                set("friendai.config.chat.prefix", "second");
                screen().finishOrSave();
                require(server().chat.prefix.equals("second"), "second Save failed");
            });
        });
        check(context, "cancel after rebuild", c -> {
            c.runOnClient(mc -> {
                set("friendai.config.chat.prefix", "discard-me");
                set("friendai.config.voice.stt.provider", "openai");
            });
            c.waitTicks(2);
            c.runOnClient(mc -> {
                screen().onClose();
                require(server().chat.prefix.equals("@"), "Cancel persisted server edits");
                require(
                        FriendaiClient.clientConfig().voice.stt.provider.equals("local"),
                        "Cancel published voice edits");
            });
        });
        check(context, "reset and undo across rebuilds", c -> {
            c.runOnClient(mc -> {
                set("friendai.config.companion.description", "Saved description");
                set("friendai.config.chat.proactive_chat_frequency", "quiet");
                set("friendai.config.voice.max_record", 50);
                screen().finishOrSave();
                set("friendai.config.chat.prefix", "unsaved");
                button("friendai.config.api_key.show");
            });
            c.waitTicks(2);
            c.runOnClient(mc -> {
                screen().undo();
                require(
                        option("friendai.config.chat.prefix").pendingValue().equals("@"),
                        "Undo kept prior-screen edits");
                require(
                        option("friendai.config.voice.max_record")
                                .pendingValue()
                                .equals(50),
                        "Undo discarded saved edits");
                option("friendai.config.companion.description").requestSetDefault();
                option("friendai.config.chat.proactive_chat_frequency").requestSetDefault();
                option("friendai.config.voice.max_record").requestSetDefault();
                screen().finishOrSave();
                require(
                        server().companion.description.equals(new ServerConfig.CompanionSection().description),
                        "description reset used the saved value as default");
                require(server().chat.proactiveChatFrequency.equals("chatty"), "proactive chat frequency reset failed");
                require(FriendaiClient.clientConfig().voice.stt.maxRecordSec == 30, "numeric reset failed");
            });
        });
        check(context, "voice selection and active tab survive rebuild", c -> {
            c.runOnClient(mc -> {
                screen().tabManager
                        .setCurrentTab(screen().tabNavigationBar.getTabs().getLast(), false);
                set("friendai.config.voice.model", "tiny");
            });
            c.waitTicks(2);
            c.runOnClient(mc -> {
                require(
                        screen().tabManager.getCurrentTab()
                                == screen().tabNavigationBar.getTabs().getLast(),
                        "voice selection switched tabs");
                require(
                        option("friendai.config.voice.model").pendingValue().equals("tiny"),
                        "Whisper selection reverted");
                set("friendai.config.voice.tts.local.voice", "en_US-lessac-medium");
            });
            c.waitTicks(2);
            c.runOnClient(mc -> {
                require(
                        option("friendai.config.voice.tts.local.voice")
                                .pendingValue()
                                .equals("en_US-lessac-medium"),
                        "local voice selection reverted");
                screen().finishOrSave();
                require(
                        FriendaiClient.clientConfig().voice.stt.local.model.equals("tiny"),
                        "Whisper model was not saved");
            });
        });
        check(context, "audio device selections and reset", c -> {
            c.runOnClient(mc -> {
                for (String key : List.of("friendai.config.voice.device", "friendai.config.voice.tts.output_device")) {
                    var values = ((DropdownStringController) option(key).controller()).getAllowedValues();
                    set(key, values.getLast());
                }
                // Headless runners can expose only the system default. Done closes the screen if nothing changed.
                if (screen().pendingChanges()) screen().finishOrSave();
                for (String key : List.of("friendai.config.voice.device", "friendai.config.voice.tts.output_device")) {
                    var values = ((DropdownStringController) option(key).controller()).getAllowedValues();
                    require(option(key).pendingValue().equals(values.getLast()), "device selection did not save");
                    option(key).requestSetDefault();
                }
                if (screen().pendingChanges()) screen().finishOrSave();
                require(
                        FriendaiClient.clientConfig().voice.stt.inputDevice == null,
                        "input default stored its translated label");
                require(
                        FriendaiClient.clientConfig().voice.tts.outputDevice == null,
                        "output default stored its translated label");
            });
        });
        check(context, "reset audio device preferences without physical devices", c -> {
            c.runOnClient(mc -> {
                var config = ClientConfig.defaults();
                config.voice.stt.inputDevice = "Disconnected test microphone";
                config.voice.tts.outputDevice = "Disconnected test speakers";
                FriendaiClient.runtime().configuration().save(config);
                var parent = new TitleScreen();
                mc.setScreenAndShow(FriendaiConfigScreen.create(parent));

                for (String key : List.of("friendai.config.voice.device", "friendai.config.voice.tts.output_device")) {
                    option(key).requestSetDefault();
                }
                require(screen().pendingChanges(), "resetting saved audio preferences must enable Save");
                screen().finishOrSave();
                require(FriendaiClient.clientConfig().voice.stt.inputDevice == null, "saved input was not reset");
                require(FriendaiClient.clientConfig().voice.tts.outputDevice == null, "saved output was not reset");
            });
        });
        check(context, "copying an edited key keeps Save enabled", c -> {
            c.runOnClient(mc -> set("friendai.config.voice.stt.provider", "openai"));
            c.waitTicks(2);
            c.runOnClient(mc -> {
                screen().finishOrSave();
                set("friendai.config.voice.field.key", "copy-only-key");
                String clipboard = mc.keyboardHandler.getClipboard();
                try {
                    button("friendai.config.voice.field.key.copy");
                    require(screen().pendingChanges(), "Copy consumed the only pending edit");
                    screen().finishOrSave();
                    require(
                            "copy-only-key"
                                    .equals(FriendaiClient.clientConfig()
                                            .voice
                                            .stt
                                            .cloud
                                            .get("openai")
                                            .apiKey),
                            "copied key was not saved");
                } finally {
                    mc.keyboardHandler.setClipboard(clipboard);
                }
            });
        });
        check(context, "cloud reveal and copy preserve pending key", c -> {
            c.runOnClient(mc -> set("friendai.config.voice.stt.provider", "openai"));
            c.waitTicks(2);
            c.runOnClient(mc -> {
                set("friendai.config.voice.field.key", "pending-test-key");
                button("friendai.config.voice.field.key.show");
            });
            c.waitTicks(2);
            c.runOnClient(mc -> {
                require(
                        option("friendai.config.voice.field.key").pendingValue().equals("pending-test-key"),
                        "reveal lost the key");
                String clipboard = mc.keyboardHandler.getClipboard();
                try {
                    button("friendai.config.voice.field.key.copy");
                    require(mc.keyboardHandler.getClipboard().equals("pending-test-key"), "copy used a stale key");
                } finally {
                    mc.keyboardHandler.setClipboard(clipboard);
                }
                set("friendai.config.voice.stt.provider", "groq");
            });
            c.waitTicks(2);
            c.runOnClient(mc -> set("friendai.config.voice.stt.provider", "openai"));
            c.waitTicks(2);
            c.runOnClient(mc -> {
                require(
                        option("friendai.config.voice.field.key").pendingValue().equals("pending-test-key"),
                        "provider round trip lost the key");
                screen().finishOrSave();
                require(
                        !"pending-test-key"
                                .equals(FriendaiClient.clientConfig()
                                        .voice
                                        .stt
                                        .cloud
                                        .get("groq")
                                        .apiKey),
                        "switching providers copied the key");
            });
        });
        check(context, "LLM model loading preserves edits made during request", c -> {
            try (var http = new MockHttpServer()) {
                http.enqueueDelayed(
                        200, "{\"data\":[{\"id\":\"listed-model\"}]}".getBytes(StandardCharsets.UTF_8), 500);
                configureLlm(c, http);
                YACLScreen previous = c.computeOnClient(mc -> {
                    button("friendai.config.load_models");
                    set("friendai.config.chat.prefix", "during-request");
                    set("friendai.config.model", "typed-after-request");
                    return screen();
                });
                c.waitFor(mc -> mc.gui.screen() != previous);
                c.runOnClient(mc -> {
                    require(
                            option("friendai.config.chat.prefix").pendingValue().equals("during-request"),
                            "model fetch lost other tabs");
                    require(
                            option("friendai.config.model").pendingValue().equals("typed-after-request"),
                            "model fetch reverted later typing");
                    require(
                            ((DropdownStringController)
                                            option("friendai.config.model").controller())
                                    .getAllowedValues()
                                    .contains("listed-model"),
                            "loaded models were not shown");
                    require(
                            http.requests().getFirst().header("Authorization").equals("Bearer pending-llm-key"),
                            "fetch used saved credentials");
                });
            }
        });
        check(context, "LLM connection test uses pending values", c -> {
            try (var http = new MockHttpServer()) {
                http.enqueue(200, "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}");
                configureLlm(c, http);
                c.runOnClient(mc -> button("friendai.config.test_connection"));
                c.waitFor(mc -> !http.requests().isEmpty());
                var request = http.requests().getFirst();
                require(request.path().equals("/chat/completions"), "wrong connection endpoint");
                require(
                        JsonParser.parseString(request.body())
                                .getAsJsonObject()
                                .get("model")
                                .getAsString()
                                .equals("pending-llm-model"),
                        "connection test used the saved model");
                c.runOnClient(mc -> require(
                        server().profiles.get("main").apiKey.isEmpty(), "connection test persisted credentials"));
            }
        });
        check(context, "LLM connection test validates pending reasoning and output budget", c -> {
            try (var http = new MockHttpServer()) {
                http.enqueue(200, "{\"content\":[{\"type\":\"text\",\"text\":\"ok\"}],\"stop_reason\":\"end_turn\"}");
                c.runOnClient(mc -> {
                    var configuration = FriendaiClient.runtime().configuration();
                    var config = server();
                    var profile = config.profiles.get("main");
                    profile.provider = "anthropic";
                    profile.model = "claude-sonnet-5-5";
                    profile.reasoningEffort = "medium";
                    profile.apiKey = "";
                    profile.baseUrl = http.baseUrl();
                    configuration.saveServer(config);
                    mc.setScreenAndShow(FriendaiConfigScreen.create(new TitleScreen()));
                    set("friendai.config.api_key", "pending-llm-key");
                    set("friendai.config.max_tokens", 64);
                    button("friendai.config.test_connection");
                });
                c.waitFor(mc -> !http.requests().isEmpty());
                var request = http.requests().getFirst();
                require(request.path().equals("/messages"), "wrong connection endpoint");
                var body = JsonParser.parseString(request.body()).getAsJsonObject();
                require(
                        body.get("max_tokens").getAsInt()
                                == dev.friendai.agent.llm.protocol.AnthropicMessagesProtocol.MIN_ADAPTIVE_MAX_TOKENS,
                        "connection test sent an output cap below the saved profile's minimum");
                require(
                        body.has("output_config")
                                && body.getAsJsonObject("output_config")
                                        .get("effort")
                                        .getAsString()
                                        .equals("medium"),
                        "connection test lost the profile's reasoning effort");
                c.runOnClient(mc -> require(
                        server().profiles.get("main").apiKey.isEmpty(), "connection test persisted credentials"));
            }
        });
        check(context, "voice test uses unsaved synthesis settings", c -> {
            try (var http = new MockHttpServer()) {
                // An error response prevents actual playback and still captures the resolved draft.
                http.enqueue(400, "{\"error\":{\"message\":\"test response\"}}");
                c.runOnClient(mc -> set("friendai.config.voice.tts.provider", "openai"));
                c.waitTicks(2);
                c.runOnClient(mc -> {
                    set("friendai.config.voice.field.key", "pending-tts-key");
                    set("friendai.config.voice.field.model", "pending-tts-model");
                    set("friendai.config.voice.field.voice", "nova");
                    set("friendai.config.voice.field.base_url", http.baseUrl());
                    button("friendai.config.voice.tts.test");
                });
                c.waitFor(mc -> !http.requests().isEmpty());
                var request = http.requests().getFirst();
                var body = JsonParser.parseString(request.body()).getAsJsonObject();
                require(request.path().equals("/audio/speech"), "wrong synthesis test endpoint");
                require(body.get("model").getAsString().equals("pending-tts-model"), "voice test used saved model");
                require(body.get("voice").getAsString().equals("nova"), "voice test used saved voice");
                c.runOnClient(mc -> require(
                        FriendaiClient.clientConfig().voice.tts.provider.equals("local"),
                        "voice test published settings"));
            }
        });
        check(context, "async model loading leaves documentation open", c -> {
            try (var http = new MockHttpServer()) {
                http.enqueueDelayed(200, "{\"data\":[{\"id\":\"modal-model\"}]}".getBytes(StandardCharsets.UTF_8), 500);
                c.runOnClient(mc -> set("friendai.config.voice.tts.provider", "openai"));
                c.waitTicks(2);
                configureLlm(c, http);
                c.runOnClient(mc -> {
                    button("friendai.config.load_models");
                    screen().tabManager
                            .setCurrentTab(screen().tabNavigationBar.getTabs().getLast(), false);
                    button("friendai.config.voice.tts.docs");
                });
                c.waitFor(mc -> !http.requests().isEmpty());
                c.waitTicks(20);
                c.runOnClient(mc ->
                        require(mc.gui.screen() instanceof ConfirmLinkScreen, "model fetch dismissed documentation"));
                require(
                        c.tryClickScreenButton("gui.cancel") || c.tryClickScreenButton("gui.no"),
                        "documentation Cancel missing");
                c.waitTicks(3);
                c.runOnClient(mc -> {
                    require(
                            ((DropdownStringController)
                                            option("friendai.config.model").controller())
                                    .getAllowedValues()
                                    .contains("modal-model"),
                            "model list was not refreshed on return");
                    set("friendai.config.chat.prefix", "after-docs");
                    screen().finishOrSave();
                    require(server().chat.prefix.equals("after-docs"), "documentation return was stale");
                });
            }
        });
        List<String> llmProviders = context.computeOnClient(mc ->
                ((DropdownStringController) option("friendai.config.provider").controller()).getAllowedValues());
        for (String id : llmProviders) {
            check(context, "LLM provider " + id, c -> {
                c.runOnClient(mc -> set("friendai.config.provider", id));
                c.waitTicks(2);
                c.runOnClient(mc -> {
                    require(option("friendai.config.provider").pendingValue().equals(id), "LLM switch reverted");
                    screen().finishOrSave();
                    require(server().profiles.get("main").provider.equals(id), "LLM provider was not saved");
                });
            });
        }
        for (String id : SttPresets.ids()) {
            check(context, "recognition provider " + id, c -> {
                c.runOnClient(mc -> set("friendai.config.voice.stt.provider", id));
                c.waitTicks(2);
                c.runOnClient(mc -> {
                    require(
                            option("friendai.config.voice.stt.provider")
                                    .pendingValue()
                                    .equals(id),
                            "wrong STT provider");
                    if (!id.equals("local")) set("friendai.config.voice.field.key", "test-" + id);
                    if (id.equals("openai") || id.equals("groq") || id.equals("deepgram")) {
                        set("friendai.config.voice.field.model", "stt-model-" + id);
                    }
                    if (!id.equals("yandex") && !id.equals("local")) {
                        set("friendai.config.voice.field.base_url", "http://localhost:12345/stt");
                    }
                    if (id.equals("yandex")) {
                        set("friendai.config.voice.field.folder_id", "test-stt-folder");
                    }
                    set("friendai.config.voice.max_record", 40);
                    screen().finishOrSave();
                    require(FriendaiClient.clientConfig().voice.stt.provider.equals(id), "provider not saved");
                    if (!id.equals("local")) {
                        require(
                                ("test-" + id)
                                        .equals(FriendaiClient.clientConfig()
                                                .voice
                                                .stt
                                                .cloud
                                                .get(id)
                                                .apiKey),
                                "provider key not saved");
                        var saved =
                                FriendaiClient.clientConfig().voice.stt.cloud.get(id);
                        if (id.equals("yandex")) {
                            require("test-stt-folder".equals(saved.folderId), "STT folder not saved");
                        } else {
                            if (id.equals("openai") || id.equals("groq") || id.equals("deepgram")) {
                                require(("stt-model-" + id).equals(saved.model), "STT model not saved");
                            }
                            require("http://localhost:12345/stt".equals(saved.baseUrl), "STT base URL not saved");
                        }
                    }
                });
            });
        }
        for (String id : TtsPresets.ids()) {
            check(context, "synthesis provider " + id, c -> {
                c.runOnClient(mc -> set("friendai.config.voice.tts.provider", id));
                c.waitTicks(2);
                c.runOnClient(mc -> {
                    require(
                            option("friendai.config.voice.tts.provider")
                                    .pendingValue()
                                    .equals(id),
                            "wrong TTS provider");
                    if (!id.equals("local")) set("friendai.config.voice.field.key", "test-" + id);
                    set("friendai.config.voice.tts.speed", 1.1);
                    if (id.equals("openai") || id.equals("elevenlabs")) {
                        set("friendai.config.voice.field.model", "tts-model-" + id);
                    }
                    if (id.equals("openai")) {
                        set("friendai.config.voice.field.voice", "nova");
                        set("friendai.config.voice.field.base_url", "http://localhost:12345/tts");
                    } else if (id.equals("elevenlabs")) {
                        set("friendai.config.voice.field.voice_id", "test-voice-id");
                    } else if (id.equals("yandex")) {
                        set("friendai.config.voice.field.voice", "filipp");
                        set("friendai.config.voice.field.folder_id", "test-tts-folder");
                        set("friendai.config.voice.field.language", "ru-RU");
                    }
                    set("friendai.config.voice.tts.volume", 0.5);
                    screen().finishOrSave();
                    require(FriendaiClient.clientConfig().voice.tts.provider.equals(id), "provider not saved");
                    if (!id.equals("local")) {
                        require(
                                ("test-" + id)
                                        .equals(FriendaiClient.clientConfig()
                                                .voice
                                                .tts
                                                .cloud
                                                .get(id)
                                                .apiKey),
                                "provider key not saved");
                        var saved =
                                FriendaiClient.clientConfig().voice.tts.cloud.get(id);
                        require(saved.speed == 1.1, "cloud speed not saved");
                        switch (id) {
                            case "openai" -> {
                                require("tts-model-openai".equals(saved.model), "OpenAI TTS model not saved");
                                require("nova".equals(saved.voice), "OpenAI TTS voice not saved");
                                require("http://localhost:12345/tts".equals(saved.baseUrl), "OpenAI TTS URL not saved");
                            }
                            case "elevenlabs" ->
                                require("test-voice-id".equals(saved.voice), "ElevenLabs voice ID not saved");
                            case "yandex" -> {
                                require("filipp".equals(saved.voice), "Yandex voice not saved");
                                require("test-tts-folder".equals(saved.folderId), "TTS folder not saved");
                                require("ru-RU".equals(saved.language), "TTS language not saved");
                            }
                        }
                    }
                });
            });
        }
        check(context, "keyboard navigation without a mouse", c -> {
            c.waitForScreen(YACLScreen.class);
            require(
                    c.computeOnClient(mc -> screen().config.categories().size()) >= 2,
                    "the settings need two categories to prove a keyboard switch");
            // Tab must reach a new widget on every press and must never drop focus while widgets remain.
            GuiEventListener focused = c.computeOnClient(mc -> deepestFocus(screen()));
            List<GuiEventListener> visited = new ArrayList<>();
            for (int press = 1; press <= KEYBOARD_TAB_LIMIT; press++) {
                focused = pressTab(c, press, focused);
                if (visited.contains(focused)) {
                    require(
                            focused == visited.getFirst(),
                            "Tab press " + press + " repeated " + describe(focused) + " before the cycle ended");
                    break;
                }
                visited.add(focused);
            }
            require(visited.size() >= 3, "Tab visited only " + visited.size() + " settings widgets");
            // The tab bar is one of those stops, so the same key must reach it from anywhere in the body.
            for (int press = 1; press <= KEYBOARD_TAB_LIMIT && !(focused instanceof TabButton); press++) {
                focused = pressTab(c, press, focused);
            }
            require(focused instanceof TabButton, "Tab never reached the settings tab bar");
            // The bar selects the category of the tab button it focuses, so an arrow key switches it.
            int before = c.computeOnClient(mc -> selectedCategory());
            c.getInput().pressKey(InputConstants.KEY_RIGHT);
            int after = c.computeOnClient(mc -> selectedCategory());
            require(after != before, "Right arrow left category " + before + " selected");
            // Escape leaves the editor and returns to the screen that opened it.
            c.getInput().pressKey(InputConstants.KEY_ESCAPE);
            c.waitForScreen(TitleScreen.class);
            c.runOnClient(mc ->
                    require(mc.gui.screen() instanceof TitleScreen, "Escape left the settings on " + mc.gui.screen()));
        });
    }

    private void check(ClientGameTestContext context, String name, Consumer<ClientGameTestContext> test) {
        try {
            context.runOnClient(mc -> {
                mc.setScreenAndShow(new TitleScreen());
                var configuration = FriendaiClient.runtime().configuration();
                configuration.save(ClientConfig.defaults());
                ServerConfig config = ServerConfig.defaults();
                config.profiles.get("main").apiKey = "";
                var secondary = new ServerConfig.ProfileConfig();
                secondary.model = "secondary-model";
                secondary.apiKey = "";
                config.profiles.put("secondary", secondary);
                configuration.saveServer(config);
                mc.setScreenAndShow(FriendaiConfigScreen.create(mc.gui.screen()));
            });
            test.accept(context);
            passed++;
            System.out.println("FRIENDAI_SETTINGS PASS: " + name);
        } catch (Throwable error) {
            failures.add(name + ": " + error);
            System.err.println("FRIENDAI_SETTINGS FAIL: " + name + ": " + error);
        }
    }

    /** Saves the current screen so a layout can be inspected without a manual client session. */
    private void capture(ClientGameTestContext context, String name) {
        Path file = context.takeScreenshot(
                TestScreenshotOptions.of(name).disableCounterPrefix().withDestinationDir(shotsDir));
        System.out.println("FRIENDAI_SHOT: " + file.toAbsolutePath());
    }

    private static Path resolveShotsDir(Path gameDirectory) {
        // Loom runs client GameTests in build/run/clientGameTest; the shots belong in build/client-gametest-shots.
        Path gameDir = gameDirectory.toAbsolutePath().normalize();
        for (Path dir = gameDir; dir != null; dir = dir.getParent()) {
            Path name = dir.getFileName();
            if (name != null && name.toString().equals("build")) {
                return dir.resolve("client-gametest-shots");
            }
        }
        return gameDir.resolve("screenshots");
    }

    private static YACLScreen screen() {
        if (!(Minecraft.getInstance().gui.screen() instanceof YACLScreen screen)) {
            throw new AssertionError("Expected Friendai settings, got "
                    + Minecraft.getInstance().gui.screen());
        }
        return screen;
    }

    private static Option<?> option(String key) {
        return screen().config.categories().stream()
                .flatMap(category -> category.groups().stream())
                .flatMap(group -> group.options().stream())
                .filter(option -> option.name().getContents() instanceof TranslatableContents text
                        && text.getKey().equals(key))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing option " + key));
    }

    @SuppressWarnings("unchecked")
    private static <T> void set(String key, T value) {
        ((Option<T>) option(key)).requestSet(value);
    }

    private static void button(String key) {
        ButtonOption button = (ButtonOption) option(key);
        button.action().accept(screen(), button);
    }

    private static ServerConfig server() {
        return FriendaiClient.runtime().configuration().loadServer();
    }

    private static void configureLlm(ClientGameTestContext context, MockHttpServer http) {
        context.runOnClient(mc -> {
            set("friendai.config.provider", "openai_compat");
            set("friendai.config.base_url", http.baseUrl());
            set("friendai.config.api_key", "pending-llm-key");
            set("friendai.config.model", "pending-llm-model");
        });
        context.waitTicks(2);
    }

    /** Labels a failed wait with the role and subscription state observed at the other end of the connection. */
    private static void waitForAccessSnapshot(
            ClientGameTestContext context, TestSingleplayerContext world, boolean operator) {
        try {
            context.waitFor(mc -> clientSnapshot() != null && clientSnapshot().operator() == operator, 200);
        } catch (AssertionError timeout) {
            String serverState = world.getServer().computeOnServer(server -> {
                var player = world.getConnection().getServerPlayer();
                var runtime = ServerRuntimeRegistry.getOrCreate(server);
                return "server operator=" + Operators.isOperator(player)
                        + ", subscribed="
                        + runtime.sessions().debug().subscribers().contains(player.getUUID())
                        + ", tick=" + server.getTickCount();
            });
            throw new AssertionError("No menu snapshot with operator=" + operator + " (" + serverState + ")", timeout);
        }
    }

    /** The snapshot the connected client accepted last, or null before the first one arrives. */
    private static CompanionSnapshot clientSnapshot() {
        return FriendaiClient.companionSession().viewState().snapshot().orElse(null);
    }

    /** Whether a visible button on the screen shows the text for this translation key. */
    private static boolean showsButton(Screen screen, String translationKey) {
        return showsButtonLabel(screen, Component.translatable(translationKey).getString());
    }

    private static boolean showsButtonLabel(Screen screen, String label) {
        for (GuiEventListener child : screen.children()) {
            if (child instanceof AbstractButton button
                    && button.visible
                    && button.getMessage().getString().equals(label)) {
                return true;
            }
        }
        return false;
    }

    /** Deepest widget holding keyboard focus on the screen, or null when nothing is focused. */
    private static GuiEventListener deepestFocus(Screen screen) {
        GuiEventListener focused = screen.getFocused();
        for (int depth = 0; depth < 16; depth++) {
            if (!(focused instanceof ContainerEventHandler container)) {
                return focused;
            }
            GuiEventListener child = container.getFocused();
            if (child == null) {
                return focused;
            }
            focused = child;
        }
        return focused;
    }

    /**
     * Sends one Tab through the real keyboard handler and returns the widget that holds focus afterwards. Fails
     * when focus vanished or did not move, which is what a keyboard-only player would notice.
     */
    private static GuiEventListener pressTab(ClientGameTestContext context, int press, GuiEventListener before) {
        context.getInput().pressKey(InputConstants.KEY_TAB);
        GuiEventListener after = context.computeOnClient(mc -> deepestFocus(screen()));
        require(after != null, "Tab press " + press + " left the settings without a focused widget");
        require(after != before, "Tab press " + press + " kept focus on " + describe(before));
        return after;
    }

    private static String describe(GuiEventListener widget) {
        return widget == null ? "nothing" : widget.getClass().getSimpleName();
    }

    /** Index of the category the tab bar has selected, or -1 when the bar does not own the current tab. */
    private static int selectedCategory() {
        YACLScreen yacl = screen();
        return yacl.tabNavigationBar.getTabs().indexOf(yacl.tabManager.getCurrentTab());
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static int screenHeight(Minecraft mc) {
        return mc.getWindow().getGuiScaledHeight();
    }
}
