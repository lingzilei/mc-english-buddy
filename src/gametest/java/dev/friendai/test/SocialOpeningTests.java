package dev.friendai.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionLifeData;
import dev.friendai.entity.CompanionManager;
import dev.friendai.features.interaction.minecraft.task.WaitTask;
import dev.friendai.features.memory.CompanionDescription;
import dev.friendai.features.memory.CompanionProfile;
import dev.friendai.features.memory.OwnerProfile;
import dev.friendai.features.navigation.minecraft.task.StayTask;
import dev.friendai.features.social.TopicBank;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.testutil.MockHttpServer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.Vec3;

/** The companion may start a line about what happened, with no tools and no invented work. */
public class SocialOpeningTests {
    private static final String DAYLIGHT = "friendai-gametest:social_daylight";

    private static final class Script implements LlmGateway {
        final List<List<Message>> requests = Collections.synchronizedList(new ArrayList<>());
        final List<Integer> toolCounts = Collections.synchronizedList(new ArrayList<>());
        final List<String> systemPrompts = Collections.synchronizedList(new ArrayList<>());

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            systemPrompts.add(system);
            requests.add(new ArrayList<>(messages));
            toolCounts.add(tools.size());
            return CompletableFuture.completedFuture(
                    new LlmResponse("I am back.", List.of(), StopReason.END, new Usage(0, 0)));
        }
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600, environment = DAYLIGHT)
    public void aJournalEntryReachesTheOwnerAsOneToollessLine(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "social", 2, 2, 2, true).player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);
        runtime.memory()
                .book(owner.getUUID())
                .recordHappening(
                        owner.getUUID(),
                        new dev.friendai.foundation.social.Happening(
                                dev.friendai.foundation.social.Happening.Kind.DEATH,
                                dev.friendai.foundation.social.Happening.Importance.HIGH,
                                (int) h.getLevel().getGameTime(),
                                "death:1",
                                "you died to a creeper"));

        h.succeedWhen(() -> {
            boolean seen = false;
            synchronized (script.requests) {
                for (int i = 0; i < script.requests.size(); i++) {
                    String text = script.requests.get(i).toString();
                    if (text.contains("[event] social") && text.contains("creeper")) {
                        seen = true;
                        h.assertValueEqual(script.toolCounts.get(i), 0, "a social opening must offer no tools");
                    }
                }
            }
            h.assertTrue(seen, "the journal entry should have reached the owner as one line");
        });
    }

    @GameTest(maxTicks = 300, environment = DAYLIGHT)
    public void anAdvancementLandsInTheJournal(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "social", 2, 2, 2, true).player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionManager.get(h.getLevel().getServer()).summon(owner);
        var holder = runtime.server()
                .getAdvancements()
                .get(net.minecraft.resources.Identifier.withDefaultNamespace("story/mine_stone"));
        h.assertTrue(holder != null, "the root advancement must exist");
        String criterion = holder.value().criteria().keySet().iterator().next();

        boolean awarded = owner.getAdvancements().award(holder, criterion);

        h.assertTrue(awarded, "the advancement should have been awarded");
        h.succeedWhen(() -> {
            boolean recorded =
                    runtime
                            .memory()
                            .book(owner.getUUID())
                            .journal(owner.getUUID())
                            .recent(compatibilityLimit())
                            .stream()
                            .anyMatch(entry -> entry.key().startsWith("advancement:"));
            h.assertTrue(recorded, "an announced advancement must reach the owner's journal");
        });
    }

    private static int compatibilityLimit() {
        return 12;
    }

    private static void setOwnerLanguage(ServerRuntime runtime, java.util.UUID owner, String language) {
        var book = runtime.memory().book(owner);
        // setOwnerLanguage only edits an existing record, and a mock player may not have one yet.
        book.ensurePlayer(owner, "social-owner");
        book.setOwnerLanguage(owner, language);
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900, environment = DAYLIGHT)
    public void aDeathOpensOneToollessLine(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        h.setBlock(new BlockPos(8, 2, 8), Blocks.BED.red().defaultBlockState());
        h.setBlock(
                new BlockPos(8, 2, 7),
                Blocks.BED.red().defaultBlockState().setValue(BlockStateProperties.BED_PART, BedPart.HEAD));
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "social", 2, 2, 2, true).player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        runtime.companionLife()
                .setRespawnPoint(
                        owner.getUUID(),
                        new CompanionLifeData.RespawnPoint(
                                h.getLevel().dimension(), h.absolutePos(new BlockPos(8, 2, 8))));
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);

        companion.hurtServer(h.getLevel(), h.getLevel().damageSources().genericKill(), 1000.0f);

        h.succeedWhen(() -> {
            boolean seen = false;
            synchronized (script.requests) {
                for (int i = 0; i < script.requests.size(); i++) {
                    String text = script.requests.get(i).toString();
                    if (text.contains("[event] social")) {
                        seen = true;
                        h.assertValueEqual(script.toolCounts.get(i), 0, "a social opening must offer no tools");
                    }
                }
            }
            h.assertTrue(seen, "the companion should have said one line about its death");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 3500, environment = DAYLIGHT)
    public void aJournaledCompanionDeathDoesNotRepeatFromCarryFallback(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "social", 2, 2, 2, true).player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);
        long tick = h.getLevel().getGameTime();
        runtime.memory()
                .book(owner.getUUID())
                .recordHappening(
                        owner.getUUID(),
                        new dev.friendai.foundation.social.Happening(
                                dev.friendai.foundation.social.Happening.Kind.DEATH,
                                dev.friendai.foundation.social.Happening.Importance.NORMAL,
                                (int) tick,
                                "mydeath:" + tick,
                                "I died to a zombie"));
        dev.friendai.entity.CompanionCarryData.get(h.getLevel().getServer())
                .record(
                        owner.getUUID(),
                        new net.minecraft.nbt.CompoundTag(),
                        new dev.friendai.features.survival.DeathRecord("overworld", 3, 2, 2, "entity", "zombie", tick));

        long[] firstOpeningAt = {-1};
        h.succeedWhen(() -> {
            int count = openingsAbout(socialOpenings(script), "You (the companion) died to a zombie");
            if (count > 0 && firstOpeningAt[0] < 0) {
                firstOpeningAt[0] = h.getLevel().getGameTime();
            }
            h.assertTrue(
                    firstOpeningAt[0] >= 0 && h.getLevel().getGameTime() - firstOpeningAt[0] >= 3000,
                    "wait through the cadence window after the first death line");
            h.assertValueEqual(count, 1, "the journaled death should be delivered once; carry data must not repeat it");
        });
    }

    /**
     * One owner death is said once, and only where it can be heard: beside the companion it raises a single line, while
     * the same death next to a companion that stands far above the owner raises nothing at all.
     */
    /** The journal entry the death hook writes, without needing a body the test harness can actually kill. */
    private static void death(ServerRuntime runtime, ServerPlayer owner, net.minecraft.server.level.ServerLevel level) {
        runtime.memory()
                .book(owner.getUUID())
                .recordHappening(
                        owner.getUUID(),
                        new dev.friendai.foundation.social.Happening(
                                dev.friendai.foundation.social.Happening.Kind.DEATH,
                                dev.friendai.foundation.social.Happening.Importance.HIGH,
                                (int) level.getGameTime(),
                                "death:" + level.getGameTime(),
                                "you died"));
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600, environment = DAYLIGHT)
    public void anOwnerDeathSpeaksOnceOnlyInEarshot(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        GameTestSupport.platformAt(h, 200, 8);
        var level = h.getLevel();
        ServerRuntime runtime = GameTestSupport.runtime(level.getServer());
        CompanionManager manager = CompanionManager.get(level.getServer());
        int hearing = runtime.config().chat.hearingRadius;

        ServerPlayer nearOwner =
                GameTestSupport.onlinePlayer(h, "social-near", 2, 2, 2, true).player();
        setOwnerLanguage(runtime, nearOwner.getUUID(), "English");
        Script nearScript = new Script();
        runtime.sessions().setGatewayOverride(nearOwner.getUUID(), nearScript);
        CompanionEntity nearCompanion = manager.summon(nearOwner);

        ServerPlayer farOwner =
                GameTestSupport.onlinePlayer(h, "social-far", 6, 2, 6, true).player();
        setOwnerLanguage(runtime, farOwner.getUUID(), "English");
        Script farScript = new Script();
        runtime.sessions().setGatewayOverride(farOwner.getUUID(), farScript);
        CompanionEntity farCompanion = manager.summon(farOwner);
        // Earshot is a plain distance, so far above the companion is out of it. Two hundred blocks beat the widest
        // hearingRadius the config allows (64) instead of poking at the shared config other tests read.
        Vec3 highGround = h.absoluteVec(new Vec3(6, 201, 6));
        farOwner.teleportTo(highGround.x, highGround.y, highGround.z);

        h.assertTrue(
                nearOwner.distanceTo(nearCompanion) <= hearing,
                "precondition: the near owner is in earshot, distance " + nearOwner.distanceTo(nearCompanion));
        h.assertTrue(
                farOwner.distanceTo(farCompanion) > hearing,
                "precondition: the far owner is out of earshot, distance " + farOwner.distanceTo(farCompanion));
        // A joined test player rejects lethal damage in this harness, so the death reaches the journal the same way
        // the ServerLivingEntityEvents hook writes it; what this test proves is the director's earshot rule.
        death(runtime, nearOwner, level);
        death(runtime, farOwner, level);

        h.runAfterDelay(300, () -> {
            List<String> near = socialOpenings(nearScript);
            h.assertValueEqual(near.size(), 1, "one death must speak exactly once, openings: " + near);
            h.assertValueEqual(openingsAbout(near, "Your owner died"), 1, "the line must be about the death: " + near);
            List<String> far = socialOpenings(farScript);
            h.assertValueEqual(far.size(), 0, "a death out of earshot must stay silent, openings: " + far);
            h.succeed();
        });
    }

    /**
     * A threat keeps the line back: with a hostile mob holding the companion while the owner dies, nothing is said;
     * when the threat is gone the held death is spoken once.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400, environment = DAYLIGHT)
    public void noUrgentLineWhileAZombieIsOnTheOwner(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var level = h.getLevel();
        ServerRuntime runtime = GameTestSupport.runtime(level.getServer());
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "social-threat", 2, 2, 2, true).player();
        runtime.memory().book(owner.getUUID()).ensurePlayer(owner.getUUID(), "social-threat");
        runtime.memory().book(owner.getUUID()).setOwnerLanguage(owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionEntity companion = CompanionManager.get(level.getServer()).summon(owner);

        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 3, 2, 2);
        zombie.setNoAi(true);
        zombie.setPersistenceRequired();
        // 26.3 has no setInvulnerable on a mob: enough health keeps the threat standing for the whole window.
        zombie.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH)
                .setBaseValue(500.0);
        zombie.setHealth(500.0f);
        boolean[] threatened = {true};
        h.onEachTick(() -> {
            if (!threatened[0] || !zombie.isAlive()) {
                return;
            }
            // The director asks whether the companion is still busy with a threat. Re-point it every tick so the
            // creature standing on the owner keeps holding the line for the whole window, whatever the goals do.
            companion.setTarget(zombie);
        });
        companion.setTarget(zombie);
        h.assertTrue(
                owner.distanceTo(companion) <= runtime.config().chat.hearingRadius,
                "precondition: the owner is in earshot");
        // The harness cannot land lethal damage on a joined player, so seed the journal entry the death hook writes;
        // what this test proves is that a threat holds the line back and the release speaks it once.
        death(runtime, owner, level);

        h.runAfterDelay(120, () -> {
            h.assertTrue(companion.getTarget() != null, "precondition: the threat must still hold the companion");
            h.assertValueEqual(
                    openingsAbout(socialOpenings(script), "Your owner died"),
                    0,
                    "no line while a threat is on the owner, openings: " + socialOpenings(script));
            threatened[0] = false;
            zombie.discard();
            companion.setTarget(null);
            h.assertTrue(
                    owner.distanceTo(companion) <= runtime.config().chat.hearingRadius,
                    "precondition: the owner is back in earshot, distance " + owner.distanceTo(companion));
            h.runAfterDelay(120, () -> {
                h.assertValueEqual(
                        openingsAbout(socialOpenings(script), "Your owner died"),
                        1,
                        "the held line must be spoken once the threat is gone, openings: " + socialOpenings(script));
                h.succeed();
            });
        });
    }

    /**
     * Finishing a task is not news: a short task that succeeds through the coordinator adds no journal happening and
     * raises no line about it. A self-raised subject may still arrive — the director's own opener, not a task report.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300, environment = DAYLIGHT)
    public void aNormalTaskFinishProducesNoSocialLine(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "social", 2, 2, 2, true).player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        Set<String> journalBefore = journalKeys(runtime, owner);

        companion.executionCoordinator().start(new WaitTask(20), "wait");
        h.runAfterDelay(10, () -> {
            h.assertTrue(
                    "wait".equals(companion.executionCoordinator().currentToolName()),
                    "precondition: the wait task must be running, current "
                            + companion.executionCoordinator().currentToolName());
            h.runAfterDelay(110, () -> {
                h.assertTrue(
                        !"wait".equals(companion.executionCoordinator().currentToolName()),
                        "precondition: the wait task must have finished");
                h.assertValueEqual(journalKeys(runtime, owner), journalBefore, "a finished task is not a happening");
                List<String> openings = socialOpenings(script);
                for (String opening : openings) {
                    h.assertTrue(
                            opening.contains("Topic:") && !opening.contains("Happenings:"),
                            "a finished task must not be raised as a happening: " + opening);
                }
                h.succeed();
            });
        });
    }

    /**
     * "Clear this sand away" ended after one block with a question: the director's own opener arrived in the same
     * batch as the task's report, and a batch that carries an opening has no tools. The report now gets a turn of its
     * own, because no opening is posted for ten seconds after work was reported.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300, environment = DAYLIGHT)
    public void noOpeningLandsBesideAFreshWorkReport(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "social", 2, 2, 2, true).player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        companion.executionCoordinator().start(new WaitTask(20), "wait");
        h.runAfterDelay(140, () -> {
            h.assertTrue(
                    !"wait".equals(companion.executionCoordinator().currentToolName()),
                    "precondition: the wait task must have finished");
            h.assertTrue(
                    socialOpenings(script).isEmpty(),
                    "no opening within ten seconds of a work report: " + socialOpenings(script));
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1100, environment = DAYLIGHT)
    public void advancementFactWaitsUntilAnOwnerJobFinishes(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "social", 2, 2, 2, true).player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        runtime.memory()
                .book(owner.getUUID())
                .recordHappening(
                        owner.getUUID(),
                        new dev.friendai.foundation.social.Happening(
                                dev.friendai.foundation.social.Happening.Kind.ADVANCEMENT,
                                dev.friendai.foundation.social.Happening.Importance.HIGH,
                                (int) h.getLevel().getGameTime(),
                                "advancement:busy-low",
                                "you discovered a small cave"));
        companion.executionCoordinator().start(new WaitTask(600), "wait");

        h.runAfterDelay(160, () -> {
            h.assertTrue(
                    "wait".equals(companion.executionCoordinator().currentToolName()),
                    "precondition: the owner job is still active");
            h.assertTrue(
                    socialOpenings(script).isEmpty(),
                    "advancement facts and ambient topics stay quiet during an owner job");
            h.assertTrue(
                    journalKeys(runtime, owner).contains("advancement:busy-low"),
                    "a deferred fact remains in the journal");
            h.runAfterDelay(
                    600,
                    () -> h.succeedWhen(() -> {
                        h.assertTrue(
                                !"wait".equals(companion.executionCoordinator().currentToolName()),
                                "the owner job should have finished");
                        h.assertValueEqual(
                                openingsAbout(socialOpenings(script), "Your owner discovered a small cave"),
                                1,
                                "the retained fact is spoken once after the job finishes");
                    }));
        });
    }

    @GameTest(
            structure = GameTestArenas.ARENA_16,
            maxTicks = 2400,
            environment = "friendai-gametest:social_reply_cooldown")
    public void importantFactBypassesDeferredAdvancement(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "social", 2, 2, 2, true).player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        runtime.config().brain.cooldownMs = 0;
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        runtime.memory()
                .book(owner.getUUID())
                .recordHappening(
                        owner.getUUID(),
                        new dev.friendai.foundation.social.Happening(
                                dev.friendai.foundation.social.Happening.Kind.ADVANCEMENT,
                                dev.friendai.foundation.social.Happening.Importance.HIGH,
                                (int) h.getLevel().getGameTime(),
                                "advancement:deferred-low",
                                "you discovered a small cave"));
        companion.executionCoordinator().start(new WaitTask(600), "wait");

        h.runAfterDelay(160, () -> {
            h.assertTrue(socialOpenings(script).isEmpty(), "the advancement fact is deferred while the job runs");
            runtime.memory()
                    .book(owner.getUUID())
                    .recordHappening(
                            owner.getUUID(),
                            new dev.friendai.foundation.social.Happening(
                                    dev.friendai.foundation.social.Happening.Kind.DEATH,
                                    dev.friendai.foundation.social.Happening.Importance.HIGH,
                                    (int) h.getLevel().getGameTime(),
                                    "death:urgent-during-job",
                                    "you died to a creeper"));
            h.runAfterDelay(80, () -> {
                h.assertValueEqual(
                        openingsAbout(socialOpenings(script), "Your owner died to a creeper"),
                        1,
                        "an important fact bypasses the deferred low priority fact");
                h.assertValueEqual(
                        openingsAbout(socialOpenings(script), "Your owner discovered a small cave"),
                        0,
                        "the advancement remains deferred while the job runs");
                h.runAfterDelay(
                        1_400,
                        () -> h.succeedWhen(() -> {
                            h.assertTrue(
                                    !"wait"
                                            .equals(companion
                                                    .executionCoordinator()
                                                    .currentToolName()),
                                    "the owner job should have finished");
                            h.assertValueEqual(
                                    openingsAbout(socialOpenings(script), "Your owner discovered a small cave"),
                                    1,
                                    "the deferred fact is delivered after the job finishes");
                        }));
            });
        });
    }

    /** An empty book still allows a contextual opener, with no example wording or fabricated recollection. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 5_500, environment = DAYLIGHT)
    public void aFreshRussianOwnerGetsNoInventedMemory(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "social", 2, 2, 2, true).player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        runtime.memory().book(owner.getUUID()).ensurePlayer(owner.getUUID(), "social-russian");
        runtime.memory().book(owner.getUUID()).setOwnerLanguage(owner.getUUID(), "Russian");
        runtime.profiles()
                .save(
                        owner.getUUID(),
                        new CompanionProfile(null, CompanionDescription.EMPTY, new OwnerProfile("en", "")));
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);

        keepWalking(h, owner);
        h.runAfterDelay(140, () -> h.assertTrue(socialOpenings(script).isEmpty(), "no opener right after joining"));
        h.succeedWhen(() -> {
            List<String> openings = socialOpenings(script);
            h.assertFalse(openings.isEmpty(), "an empty book still allows a neutral question");
            for (String opening : openings) {
                h.assertFalse(opening.contains("cave"), "no invented cave in the request: " + opening);
                h.assertFalse(opening.contains("пещер"), "no invented cave in the request: " + opening);
                h.assertFalse(opening.contains("вспоминаю"), "no fabricated recollection: " + opening);
                h.assertFalse(opening.contains("копали"), "no fabricated shared work: " + opening);
                h.assertTrue(
                        !opening.contains("Optional owner-reported topic:"),
                        "the empty book supplies no canned topic: " + opening);
            }
            h.assertTrue(
                    List.copyOf(script.systemPrompts).stream().anyMatch(prompt -> prompt.contains("reply in Russian")),
                    "auto uses the learned language in the reply rules");
        });
    }

    @GameTest(
            structure = GameTestArenas.ARENA_16,
            maxTicks = 900,
            environment = "friendai-gametest:social_reply_cooldown")
    public void socialOpeningsWaitUntilOwnerLanguageIsKnown(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        // A unique owner keeps this test's journal and social state out of the shared mock-player record.
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "social-language", 2, 2, 2, true)
                .player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        // This scenario measures the in-game quiet window; accelerated game ticks do not advance the brain's wall
        // clock.
        runtime.config().brain.cooldownMs = 0;
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);
        runtime.memory()
                .book(owner.getUUID())
                .recordHappening(
                        owner.getUUID(),
                        new dev.friendai.foundation.social.Happening(
                                dev.friendai.foundation.social.Happening.Kind.DEATH,
                                dev.friendai.foundation.social.Happening.Importance.HIGH,
                                (int) h.getLevel().getGameTime(),
                                "death:before-language",
                                "you died to a creeper"));

        h.runAfterDelay(160, () -> {
            h.assertTrue(
                    socialOpenings(script).isEmpty(),
                    "the companion stays silent and retains events until it knows the owner's language");
            h.assertTrue(
                    runtime.memory().book(owner.getUUID()).journal(owner.getUUID()).recent(12).stream()
                            .anyMatch(entry -> entry.key().equals("death:before-language")),
                    "an undelivered event must stay in the journal");
            dev.friendai.server.agent.chat.CompanionRouting.deliver(
                    runtime,
                    owner,
                    owner.getUUID(),
                    "Привет, давай поговорим.",
                    dev.friendai.agent.turn.BrainEvent.Source.CHAT);
            h.assertValueEqual(
                    "Russian",
                    runtime.memory()
                            .book(owner.getUUID())
                            .ownerLanguage(owner.getUUID())
                            .orElse(""),
                    "the first owner message should teach the language used by social openings");
            h.runAfterDelay(160, () -> {
                // The director ticks once a second and the reply needs its own turn, so wait for the line instead
                // of asserting at a fixed tick: a loaded shard runs the same work several batches behind.
                h.succeedWhen(() -> {
                    List<String> openings = socialOpenings(script);
                    h.assertValueEqual(
                            openingsAbout(openings, "Your owner died to a creeper"),
                            1,
                            "a retained event is spoken once after the owner's language is known: " + openings);
                    h.assertTrue(
                            openings.stream().anyMatch(opening -> opening.contains("Happenings:")),
                            "the opening should carry the retained happening: " + openings);
                });
            });
        });
    }

    @GameTest(
            structure = GameTestArenas.ARENA_16,
            maxTicks = 400,
            environment = "friendai-gametest:social_configured_language")
    public void configuredEnglishWithChineseHintsGovernsProactiveWarnings(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var runtime = GameTestSupport.runtime(h);
        runtime.config().companion.language = "en";
        runtime.config().companion.hintLanguage = "zh";

        var owner = GameTestSupport.onlinePlayer(h, "social-configured-warning", 2, 2, 2, true)
                .player();
        setOwnerLanguage(runtime, owner.getUUID(), "Chinese");
        var script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(runtime.server()).summon(owner);
        owner.setHealth(6.0F);

        h.succeedWhen(() -> {
            var openings = socialOpenings(script);
            h.assertValueEqual(
                    openingsAbout(openings, "Your owner " + owner.getName().getString() + " has low health"),
                    1,
                    "a proactive warning reaches the model");
            var prompt = script.systemPrompts.getFirst();
            h.assertTrue(prompt.contains("Reply in English."), "the persona sets the reply language");
            h.assertTrue(
                    prompt.contains("short spoken Chinese help"),
                    "the persona still allows short spoken help in Chinese");
            h.assertFalse(
                    openings.getFirst().contains("Speak in the owner's known language"),
                    "the event must not contradict the persona by demanding Chinese");
        });
    }

    @GameTest(
            structure = GameTestArenas.ARENA_16,
            maxTicks = 400,
            environment = "friendai-gametest:social_configured_language")
    public void configuredLanguageAllowsWarningsBeforeAnOwnerSpeaks(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var runtime = GameTestSupport.runtime(h);
        runtime.config().companion.language = "en";
        runtime.config().companion.hintLanguage = "zh";

        var owner = GameTestSupport.onlinePlayer(h, "social-configured-new-owner", 2, 2, 2, true)
                .player();
        h.assertTrue(
                runtime.memory()
                        .book(owner.getUUID())
                        .ownerLanguage(owner.getUUID())
                        .isEmpty(),
                "the owner has never spoken");
        var script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(runtime.server()).summon(owner);
        owner.setHealth(6.0F);

        h.succeedWhen(() -> h.assertValueEqual(
                openingsAbout(
                        socialOpenings(script), "Your owner " + owner.getName().getString() + " has low health"),
                1,
                "the configured language is enough for a proactive warning"));
    }

    @GameTest(
            structure = GameTestArenas.ARENA_16,
            maxTicks = 5_500,
            environment = "friendai-gametest:social_configured_language")
    public void unavailableModelUsesTheConfiguredLanguageForSmallTalk(GameTestHelper h) {
        var runtime = GameTestSupport.runtime(h);
        runtime.config().companion.language = "en";
        runtime.config().companion.hintLanguage = "zh";
        checkOfflineTopicLanguage(h, "en");
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 5_500, environment = DAYLIGHT)
    public void unavailableModelUsesTheLearnedLanguageInAutoMode(GameTestHelper h) {
        checkOfflineTopicLanguage(h, "zh");
    }

    private static void checkOfflineTopicLanguage(GameTestHelper h, String expectedLanguage) {
        GameTestSupport.platform(h, 12);
        var runtime = GameTestSupport.runtime(h);
        var online = GameTestSupport.onlinePlayer(h, "social-offline-" + expectedLanguage, 2, 2, 2, true);
        var owner = online.player();
        setOwnerLanguage(runtime, owner.getUUID(), "Chinese");
        CompanionManager.get(runtime.server()).summon(owner);
        keepWalking(h, owner);

        var english = TopicBank.forLanguage("en");
        var chinese = TopicBank.forLanguage("zh");
        var expected = TopicBank.forLanguage(expectedLanguage);
        var seen = new ArrayList<String>();
        h.succeedWhen(() -> {
            for (var line : online.drainSystemMessages()) {
                String text = line.getString();
                for (var bank : List.of(english, chinese)) {
                    bank.stream().filter(text::contains).forEach(seen::add);
                }
            }
            h.assertFalse(seen.isEmpty(), "the no-model topic should reach the owner");
            h.assertTrue(
                    expected.contains(seen.getFirst()), "the fallback should use " + expectedLanguage + ": " + seen);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300, environment = DAYLIGHT)
    public void ordinarySmallTalkDoesNotCompeteWithFreeTimePlanning(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "social", 2, 2, 2, true).player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);
        runtime.freeTime()
                .start(
                        owner.getUUID(),
                        dev.friendai.agent.autonomy.FreeTime.Origin.IDLE,
                        "",
                        System.currentTimeMillis());

        h.runAfterDelay(160, () -> {
            h.assertTrue(
                    socialOpenings(script).isEmpty(),
                    "autonomy should select useful work instead of opening a neutral small-talk turn");
            h.succeed();
        });
    }

    /**
     * A fact the owner stated is said back with its source named. The companion may repeat what it was told; it may
     * not present that as something it witnessed.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 5_500, environment = DAYLIGHT)
    public void anOwnerStatementIsAttributedNotWitnessed(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "social", 2, 2, 2, true).player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        runtime.memory()
                .book(owner.getUUID())
                .addFact(
                        new dev.friendai.features.memory.Subject.Player(owner.getUUID()),
                        dev.friendai.features.memory.Category.PREFERENCE,
                        "I like building with oak",
                        owner.getUUID(),
                        "social-owner",
                        0,
                        dev.friendai.features.memory.MemoryLimits.DEFAULTS);
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);

        keepWalking(h, owner);
        h.succeedWhen(() -> {
            List<String> openings = socialOpenings(script);
            h.assertValueEqual(
                    openingsAbout(openings, "Your owner social-owner said earlier: \"I like building with oak\""),
                    1,
                    "the owner's own words must be attributed, openings: " + openings);
            for (String opening : openings) {
                h.assertFalse(
                        opening.contains("we like building with oak"),
                        "the companion must not claim the owner's preference as shared experience: " + opening);
            }
        });
    }

    private static void keepWalking(GameTestHelper h, ServerPlayer owner) {
        h.onEachTick(() -> {
            if (h.getTick() % 450 != 0) return;
            var pos = h.absoluteVec(new Vec3((h.getTick() / 450 % 2 == 0) ? 2 : 7, 2, 2));
            owner.teleportTo(pos.x, pos.y, pos.z);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400, environment = DAYLIGHT)
    public void lowHealthStartsOnePrivateDangerTurnWithoutModelTools(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var online = GameTestSupport.onlinePlayer(h, "health", 2, 2, 2, true);
        var owner = online.player();
        ServerRuntime runtime = GameTestSupport.runtime(h);
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);
        owner.setHealth(6.0F);

        h.runAfterDelay(120, () -> {
            h.assertValueEqual(
                    openingsAbout(
                            socialOpenings(script),
                            "Your owner " + owner.getName().getString() + " has low health"),
                    1,
                    "the server observes the live owner's low health once");
            h.assertValueEqual(script.toolCounts, List.of(0), "the warning cannot start a task");
            h.assertTrue(
                    online.drainSystemMessages().stream()
                            .anyMatch(line -> line.getString().contains("I am back.")),
                    "the dialogue reply actually reaches the owner");
            h.succeed();
        });
    }

    @GameTest(
            structure = GameTestArenas.ARENA_16,
            maxTicks = 600,
            environment = "friendai-gametest:social_event_profile")
    public void proactiveWarningUsesTheConfiguredEventProfile(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var online = GameTestSupport.onlinePlayer(h, "alerts", 2, 2, 2, true);
        var owner = online.player();
        var runtime = GameTestSupport.runtime(h);
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        var http = new MockHttpServer();
        try {
            http.enqueueStream(
                    200,
                    List.of(
                            "data: {\"choices\":[{\"delta\":{\"content\":\"Take a moment to heal.\"}}]}\n\n",
                            "data: [DONE]\n\n"));
            var config = ServerConfig.defaults();
            config.agent.dialogue = "dialogue";
            config.agent.events = "alerts";
            for (String name : List.of("main", "dialogue", "alerts")) {
                var profile = new ServerConfig.ProfileConfig();
                profile.provider = "openai_compat";
                profile.baseUrl = http.baseUrl();
                profile.model = name + "-test";
                profile.apiKey = "synthetic";
                config.profiles.put(name, profile);
            }
            runtime.applyConfig(config);
            CompanionManager.get(runtime.server()).summon(owner);
            owner.setHealth(6.0F);
        } catch (RuntimeException | Error e) {
            http.close();
            throw e;
        }
        h.runAtTickTime(550, http::close);
        h.startSequence()
                .thenWaitUntil(() -> h.assertTrue(
                        online.drainSystemMessages().stream()
                                .anyMatch(line -> line.getString().contains("Take a moment to heal.")),
                        "the proactive reply reaches the owner"))
                .thenExecute(() -> {
                    try (http) {
                        var requests = http.requests();
                        h.assertValueEqual(requests.size(), 1, "one request for the warning");
                        var payload = JsonParser.parseString(requests.getFirst().body())
                                .getAsJsonObject();
                        h.assertValueEqual(
                                payload.get("model").getAsString(), "alerts-test", "the configured event model");
                        h.assertFalse(payload.has("tools"), "the event profile receives no game tools");
                    }
                })
                .thenSucceed();
    }

    /**
     * The guide's periodic look reaches the owner through the active (work) profile, not the event or dialogue
     * profile, with no game tools, and its prompt carries the owner's own backpack.
     */
    @GameTest(
            structure = GameTestArenas.ARENA_16,
            maxTicks = 6_000,
            environment = "friendai-gametest:social_reply_cooldown")
    public void theGuideLooksAtTheOwnersProgressThroughTheWorkProfileWithoutTools(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var online = GameTestSupport.onlinePlayer(h, "coach", 2, 2, 2, true);
        var owner = online.player();
        var runtime = GameTestSupport.runtime(h);
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        owner.getInventory().setItem(9, new ItemStack(Items.OAK_LOG, 5));
        var http = new MockHttpServer();
        try {
            http.enqueueStream(
                    200,
                    List.of(
                            "data: {\"choices\":[{\"delta\":{\"content\":\"Let's make a crafting table!\"}}]}\n\n",
                            "data: [DONE]\n\n"));
            // The batch's private copy is edited in place, so a neighbour's quiet-window setting survives.
            var config = runtime.config();
            config.agent.dialogue = "dialogue";
            config.agent.events = "alerts";
            config.coach.enabled = true;
            config.coach.intervalSec = 30;
            for (String name : List.of("main", "dialogue", "alerts")) {
                var profile = new ServerConfig.ProfileConfig();
                profile.provider = "openai_compat";
                profile.baseUrl = http.baseUrl();
                profile.model = name + "-test";
                profile.apiKey = "synthetic";
                config.profiles.put(name, profile);
            }
            runtime.applyConfig(config);
            CompanionManager.get(runtime.server()).summon(owner);
        } catch (RuntimeException | Error e) {
            http.close();
            throw e;
        }
        // Ticks run far faster than the mock server answers, so the window is wide and the checks wait for the look.
        h.runAtTickTime(5_950, http::close);
        boolean[] heard = {false};
        h.startSequence()
                .thenWaitUntil(() -> {
                    heard[0] |= online.drainSystemMessages().stream()
                            .anyMatch(line -> line.getString().contains("Let's make a crafting table!"));
                    h.assertTrue(heard[0], "the guide's line reaches the owner");
                })
                .thenExecute(() -> {
                    try (http) {
                        var looks = http.requests().stream()
                                .filter(request -> request.body().contains("[event] coach"))
                                .toList();
                        h.assertValueEqual(looks.size(), 1, "one request for the look");
                        String body = looks.getFirst().body();
                        var payload = JsonParser.parseString(body).getAsJsonObject();
                        h.assertValueEqual(
                                payload.get("model").getAsString(), "main-test", "the active profile answers");
                        h.assertFalse(payload.has("tools"), "the look receives no game tools");
                        h.assertTrue(body.contains("[event] coach"), "the request is the guide's look: " + body);
                        h.assertTrue(body.contains("backpack: oak_log 5"), "the owner's backpack is in view: " + body);
                    }
                })
                .thenSucceed();
    }

    /**
     * Danger comes first: no look while a threat is on the owner. Once it is gone the guide looks once, and its hourly
     * cap keeps it from looking again two intervals later.
     */
    @GameTest(
            structure = GameTestArenas.ARENA_16,
            maxTicks = 3_000,
            environment = "friendai-gametest:social_reply_cooldown")
    public void theGuideWaitsOutDangerAndKeepsToItsHourlyCap(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        runtime.config().coach.enabled = true;
        runtime.config().coach.intervalSec = 30;
        runtime.config().coach.maxPerHour = 1;
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "coach-danger", 2, 2, 2, true).player();
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionEntity companion = CompanionManager.get(runtime.server()).summon(owner);
        keepWalking(h, owner);

        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 3, 2, 2);
        zombie.setNoAi(true);
        zombie.setPersistenceRequired();
        zombie.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH)
                .setBaseValue(500.0);
        zombie.setHealth(500.0f);
        boolean[] threatened = {true};
        h.onEachTick(() -> {
            if (threatened[0] && zombie.isAlive()) companion.setTarget(zombie);
        });

        h.startSequence()
                .thenExecuteAfter(900, () -> {
                    h.assertValueEqual(coachLooks(script), 0, "no look while a threat is on the owner");
                    threatened[0] = false;
                    zombie.discard();
                    companion.setTarget(null);
                })
                .thenWaitUntil(() -> h.assertValueEqual(coachLooks(script), 1, "the guide looks once it is safe"))
                .thenExecuteAfter(
                        1_300,
                        () -> h.assertValueEqual(
                                coachLooks(script), 1, "one look an hour at most, even two intervals later"))
                .thenSucceed();
    }

    /** Answers every request with a line and a call it was never offered, recording what each request offered. */
    private static final class ForgingScript implements LlmGateway {
        final List<String> lastLines = Collections.synchronizedList(new ArrayList<>());
        final List<Integer> toolCounts = Collections.synchronizedList(new ArrayList<>());

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            lastLines.add(messages.isEmpty() ? "" : messages.getLast().text());
            toolCounts.add(tools.size());
            ToolCall forged = new ToolCall("forged", "follow", new JsonObject(), "{}", null);
            return CompletableFuture.completedFuture(new LlmResponse(
                    "I saved your bed as home.", List.of(forged), StopReason.TOOL_USE, new Usage(0, 0)));
        }

        int placeLines() {
            synchronized (lastLines) {
                return (int) lastLines.stream()
                        .filter(line -> line.contains("[event] social") && line.contains("'home'"))
                        .count();
            }
        }
    }

    /**
     * The home the companion writes down on its own reaches a distant owner as one words-only line: no tool is
     * offered, a call the model types anyway changes nothing, and three beds tried in a row are told once.
     */
    @GameTest(
            structure = GameTestArenas.ARENA_16,
            maxTicks = 900,
            environment = "friendai-gametest:social_place_notice")
    public void anAutomaticHomeIsToldOnceInWordsOnlyToADistantOwner(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        var online = GameTestSupport.onlinePlayer(h, "place-notice", 2, 2, 2, true);
        var nearby = GameTestSupport.onlinePlayer(h, "place-nearby", 8, 2, 8, true);
        ServerPlayer owner = online.player();
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        ForgingScript script = new ForgingScript();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionEntity companion = CompanionManager.get(runtime.server()).summon(owner);
        Vec3 stand = h.absoluteVec(new Vec3(9.5, 2, 9.5));
        companion.teleportTo(stand.x, stand.y, stand.z);
        companion
                .executionCoordinator()
                .start(new StayTask(), "stay", null, false, ExecutionCoordinator.ORIGIN_COMMAND);
        owner.setNoGravity(true);
        var nether = runtime.server().getLevel(Level.NETHER);
        owner.teleportTo(nether, 24.5, 140, 24.5, Set.of(), 0, 0, false);

        boolean[] heard = {false};
        h.startSequence()
                .thenExecute(() -> sleepAt(h, owner, 3))
                .thenWaitUntil(() -> {
                    heard[0] |= heardLine(online, "I saved your bed as home.");
                    h.assertTrue(heard[0], "the words reach the owner in another dimension");
                })
                // Model cooldown runs on wall-clock time; subsequent beds must be gated by the game-tick cadence.
                .thenExecute(() -> runtime.config().brain.cooldownMs = 0)
                .thenIdle(25)
                .thenExecute(() -> sleepAt(h, owner, 5))
                .thenIdle(25)
                .thenExecute(() -> sleepAt(h, owner, 7))
                .thenIdle(300)
                .thenExecute(() -> {
                    BlockPos lastBed = h.absolutePos(new BlockPos(7, 2, 3));
                    var saved = runtime.placeService()
                            .book(companion)
                            .find("home", h.getLevel().dimension().identifier().toString())
                            .orElseThrow();
                    h.assertValueEqual(
                            saved.anchor(),
                            new Pos(lastBed.getX(), lastBed.getY(), lastBed.getZ()),
                            "all bed changes were observed");
                    h.assertValueEqual(script.placeLines(), 1, "three beds in a row are told once");
                    h.assertFalse(heardLine(nearby, "I saved your bed as home."), "nearby guests do not get the line");
                    synchronized (script.lastLines) {
                        for (int i = 0; i < script.lastLines.size(); i++) {
                            h.assertValueEqual(
                                    script.toolCounts.get(i), 0, "no request offers a tool: " + script.lastLines);
                        }
                    }
                    h.assertValueEqual(
                            companion.executionCoordinator().currentToolName(),
                            "stay",
                            "a call the model was not offered changes nothing");
                    runtime.server().getPlayerList().remove(owner);
                    runtime.server().getPlayerList().remove(nearby.player());
                })
                .thenSucceed();
    }

    private static boolean heardLine(GameTestSupport.OnlinePlayer online, String words) {
        return online.drainSystemMessages().stream()
                .anyMatch(line -> line.getString().contains(words));
    }

    /** Puts a bed at relative (x, 2, 3) and makes it the owner's respawn point. */
    private static void sleepAt(GameTestHelper h, ServerPlayer owner, int x) {
        BlockPos bed = h.absolutePos(new BlockPos(x, 2, 3));
        h.getLevel().setBlockAndUpdate(bed, Blocks.BED.red().defaultBlockState());
        owner.setRespawnPosition(
                new ServerPlayer.RespawnConfig(
                        LevelData.RespawnData.of(h.getLevel().dimension(), bed, 0F, 0F), false),
                false);
    }

    /**
     * The guide does not pay for a look that would only repeat a silent one: with the owner's progress unchanged the
     * next due looks are skipped, and new progress brings the next look.
     */
    @GameTest(
            structure = GameTestArenas.ARENA_16,
            maxTicks = 6_000,
            environment = "friendai-gametest:social_guide_recheck")
    public void theGuideSkipsALookWhileNothingChangedSinceItStayedSilent(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        configureGuideRecheck(runtime);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "coach-unchanged", 2, 2, 2, true)
                .player();
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        GuideScript script = new GuideScript(CompletableFuture.completedFuture(
                new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0))));
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(runtime.server()).summon(owner);
        keepWalking(h, owner);

        h.startSequence()
                .thenWaitUntil(() -> h.assertValueEqual(script.coachLooks(), 1, "the first look is asked"))
                .thenExecuteAfter(
                        1_300,
                        () -> h.assertValueEqual(
                                script.coachLooks(), 1, "two intervals later, nothing changed: no new request"))
                .thenExecute(() -> owner.getInventory().setItem(9, new ItemStack(Items.OAK_LOG, 3)))
                .thenWaitUntil(() -> h.assertValueEqual(script.coachLooks(), 2, "new progress brings a new look"))
                .thenExecute(() -> runtime.server().getPlayerList().remove(owner))
                .thenSucceed();
    }

    @GameTest(
            structure = GameTestArenas.ARENA_16,
            maxTicks = 4_000,
            environment = "friendai-gametest:social_guide_recheck")
    public void aFailedGuideRequestRetriesAtTheRegularInterval(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        configureGuideRecheck(runtime);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "guide-retry", 2, 2, 2, true).player();
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        GuideScript script = new GuideScript(CompletableFuture.failedFuture(new IllegalStateException("test outage")));
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(runtime.server()).summon(owner);
        keepWalking(h, owner);

        h.startSequence()
                .thenWaitUntil(() -> h.assertValueEqual(script.coachLooks(), 1, "the guide tried to look"))
                .thenWaitUntil(() -> h.assertValueEqual(script.coachLooks(), 2, "a failed look is retried"))
                .thenExecute(() -> runtime.server().getPlayerList().remove(owner))
                .thenSucceed();
    }

    @GameTest(
            structure = GameTestArenas.ARENA_16,
            maxTicks = 4_000,
            environment = "friendai-gametest:social_guide_recheck")
    public void aGuideLineDoesNotSpeakIfFreeTimeStartedDuringItsRequest(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        configureGuideRecheck(runtime);
        var online = GameTestSupport.onlinePlayer(h, "guide-free-time", 2, 2, 2, true);
        var owner = online.player();
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        var reply = new CompletableFuture<LlmResponse>();
        GuideScript script = new GuideScript(reply);
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(runtime.server()).summon(owner);
        keepWalking(h, owner);
        String words = "Your next step is a wooden pickaxe.";

        h.startSequence()
                .thenWaitUntil(() -> h.assertValueEqual(script.coachLooks(), 1, "a guide reply is pending"))
                .thenExecute(() -> {
                    runtime.freeTime()
                            .start(
                                    owner.getUUID(),
                                    dev.friendai.agent.autonomy.FreeTime.Origin.IDLE,
                                    "",
                                    System.currentTimeMillis());
                    h.assertTrue(runtime.freeTime().state(owner.getUUID()).on(), "free time started");
                    reply.complete(new LlmResponse(words, List.of(), StopReason.END, new Usage(0, 0)));
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    h.assertFalse(heardLine(online, words), "the guide line is withheld during free time");
                    runtime.server().getPlayerList().remove(owner);
                })
                .thenSucceed();
    }

    private static void configureGuideRecheck(ServerRuntime runtime) {
        runtime.config().coach.enabled = true;
        runtime.config().coach.intervalSec = 30;
        runtime.config().coach.maxPerHour = 24;
        // These tests verify game-tick pacing on the sprinting test server.
        runtime.config().brain.cooldownMs = 0;
    }

    /** Scripts the first guide reply; unrelated requests and subsequent looks receive silence. */
    private record GuideScript(CompletableFuture<LlmResponse> first, AtomicInteger looks) implements LlmGateway {
        GuideScript(CompletableFuture<LlmResponse> first) {
            this(first, new AtomicInteger());
        }

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            if (!messages.isEmpty()
                    && messages.getLast().text().contains("[event] coach")
                    && looks.incrementAndGet() == 1) {
                return first;
            }
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        }

        int coachLooks() {
            return looks.get();
        }
    }

    private static int coachLooks(Script script) {
        int looks = 0;
        synchronized (script.requests) {
            for (List<Message> request : script.requests) {
                if (!request.isEmpty() && request.getLast().text().contains("[event] coach")) looks++;
            }
        }
        return looks;
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1_500, environment = DAYLIGHT)
    public void standingStillEntersTheJournalAfterOneMinute(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var owner = GameTestSupport.onlinePlayer(h, "idle", 2, 2, 2, true).player();
        ServerRuntime runtime = GameTestSupport.runtime(h);
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);

        h.runAfterDelay(
                1_100,
                () -> h.assertValueEqual(
                        openingsAbout(socialOpenings(script), "stayed in one spot"),
                        0,
                        "a short pause does not count"));
        h.runAfterDelay(
                1_300,
                () -> h.succeedWhen(() -> h.assertValueEqual(
                        openingsAbout(socialOpenings(script), "stayed in one spot"),
                        1,
                        "an actual minute at the same position reaches the dialogue profile")));
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300, environment = "friendai-gametest:social_dusk")
    public void theOwnersDimensionClockAnnouncesDusk(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var owner = GameTestSupport.onlinePlayer(h, "dusk", 2, 2, 2, true).player();
        ServerRuntime runtime = GameTestSupport.runtime(h);
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);

        // The environment restores the clock. Set the fixture time after the arena's chunks are ready.
        var level = h.getLevel();
        level.clockManager().setTotalTicks(level.dimensionType().defaultClock().orElseThrow(), 11_000);
        h.succeedWhen(() -> h.assertValueEqual(
                openingsAbout(socialOpenings(script), "daylight is about to end"),
                1,
                "dusk must reach the model through the happenings journal"));
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300, environment = DAYLIGHT)
    public void anOwnerWithLowFoodGetsAHungerOpening(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var owner = GameTestSupport.onlinePlayer(h, "hungry", 2, 2, 2, true).player();
        ServerRuntime runtime = GameTestSupport.runtime(h);
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);
        owner.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
        owner.getFoodData().setFoodLevel(7);

        h.succeedWhen(() -> h.assertValueEqual(
                openingsAbout(
                        socialOpenings(script), "Your owner " + owner.getName().getString() + " has a low hunger bar"),
                1,
                "the real food bar triggers a hunger event"));
    }

    private record OpeningFixture(ServerPlayer owner, Script script) {}

    private static OpeningFixture setupOpening(GameTestHelper h, String name) {
        GameTestSupport.platform(h, 12);
        var owner = GameTestSupport.onlinePlayer(h, name, 2.5, 2, 2.5, true).player();
        ServerRuntime runtime = GameTestSupport.runtime(h);
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        runtime.companions().summon(owner);
        return new OpeningFixture(owner, script);
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400, environment = DAYLIGHT)
    public void crossingIntoANewBiomeReportsTheActualBiome(GameTestHelper h) {
        var fixture = setupOpening(h, "biome");
        BlockPos target = h.absolutePos(new BlockPos(10, 2, 8));
        var level = h.getLevel();
        var biome = level.registryAccess()
                .lookupOrThrow(net.minecraft.core.registries.Registries.BIOME)
                .getOrThrow(net.minecraft.world.level.biome.Biomes.MUSHROOM_FIELDS);
        // BiomeManager samples the surrounding quart cells around a block.
        BlockPos from = target.offset(-4, -4, -4);
        BlockPos to = target.offset(4, 4, 4);
        for (int x = from.getX() >> 4; x <= to.getX() >> 4; x++) {
            for (int z = from.getZ() >> 4; z <= to.getZ() >> 4; z++) {
                var chunk = level.getChunk(x, z);
                chunk.fillBiomesFromNoise((bx, by, bz) -> bx >= from.getX() >> 2
                                && bx <= to.getX() >> 2
                                && by >= from.getY() >> 2
                                && by <= to.getY() >> 2
                                && bz >= from.getZ() >> 2
                                && bz <= to.getZ() >> 2
                        ? biome
                        : chunk.getNoiseBiome(bx, by, bz));
            }
        }
        h.assertTrue(
                h.getLevel().getBiome(target).is(net.minecraft.world.level.biome.Biomes.MUSHROOM_FIELDS),
                "the destination biome fixture must be effective");

        h.runAfterDelay(80, () -> {
            h.assertTrue(socialOpenings(fixture.script()).isEmpty(), "the starting biome is only a baseline");
            Vec3 destination = Vec3.atBottomCenterOf(target);
            fixture.owner().teleportTo(destination.x, destination.y, destination.z);
        });
        h.runAfterDelay(
                120,
                () -> h.succeedWhen(() -> h.assertValueEqual(
                        openingsAbout(
                                socialOpenings(fixture.script()),
                                "Your owner " + fixture.owner().getName().getString()
                                        + " entered the mushroom fields biome"),
                        1,
                        "entering a new biome must supply its actual registered identity")));
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400, environment = "friendai-gametest:social_structure")
    public void aLoadedStructureReferenceSuppliesDiscoveryEvidence(GameTestHelper h) {
        var fixture = setupOpening(h, "structure");
        var level = h.getLevel();
        BlockPos pos = fixture.owner().blockPosition();
        var chunk = level.getChunkAt(pos);
        var structure = level.registryAccess()
                .lookupOrThrow(net.minecraft.core.registries.Registries.STRUCTURE)
                .getOrThrow(net.minecraft.world.level.levelgen.structure.BuiltinStructures.FORTRESS)
                .value();
        var piece = new net.minecraft.world.level.levelgen.structure.structures.NetherFortressPieces.StartPiece(
                net.minecraft.util.RandomSource.create(40), pos.getX(), pos.getZ());
        piece.move(0, pos.getY() - piece.getBoundingBox().minY(), 0);
        var start = new net.minecraft.world.level.levelgen.structure.StructureStart(
                structure,
                chunk.getPos(),
                0,
                new net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer(List.of(piece)));
        var oldStarts = new java.util.HashMap<>(chunk.getAllStarts());
        var oldReferences = new java.util.HashMap<>(chunk.getAllReferences());
        var fixtureReferences = new java.util.HashMap<>(oldReferences);
        var fortressReferences = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        fortressReferences.add(chunk.getPos().pack());
        fixtureReferences.put(structure, fortressReferences);
        chunk.setStartForStructure(structure, start);
        chunk.setAllReferences(fixtureReferences);

        h.startSequence()
                .thenWaitUntil(() -> h.assertValueEqual(
                        openingsAbout(
                                socialOpenings(fixture.script()),
                                "Your owner " + fixture.owner().getName().getString() + " is near a fortress"),
                        1,
                        "the nearby loaded structure's start and bounds must reach the model"))
                .thenExecute(() -> {
                    // Later environment batches can reuse nearby chunks.
                    chunk.setAllStarts(oldStarts);
                    chunk.setAllReferences(oldReferences);
                })
                .thenSucceed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1_500, environment = DAYLIGHT)
    public void aClosedRouteReportsMovementInsteadOfStandingStill(GameTestHelper h) {
        var fixture = setupOpening(h, "circling");
        var points =
                List.of(new Vec3(9.5, 2, 2.5), new Vec3(9.5, 2, 9.5), new Vec3(2.5, 2, 9.5), new Vec3(2.5, 2, 2.5));
        for (int i = 0; i < points.size(); i++) {
            Vec3 absolute = h.absoluteVec(points.get(i));
            h.runAfterDelay(200 * (i + 1), () -> fixture.owner().teleportTo(absolute.x, absolute.y, absolute.z));
        }
        h.runAfterDelay(
                1_300,
                () -> h.succeedWhen(() -> h.assertValueEqual(
                        openingsAbout(
                                socialOpenings(fixture.script()),
                                "Your owner " + fixture.owner().getName().getString()
                                        + " has walked around and returned"),
                        1,
                        "a minute-long closed route needs the looping observation")));
    }

    /**
     * The social openings that actually reached a turn, one entry per posted line. Only the newest message of a
     * request is that turn's event batch; the earlier ones are history and would repeat a line already counted.
     */
    private static List<String> socialOpenings(Script script) {
        List<String> openings = new ArrayList<>();
        synchronized (script.requests) {
            for (List<Message> request : script.requests) {
                if (request.isEmpty()) {
                    continue;
                }
                Message newest = request.get(request.size() - 1);
                for (String line : newest.text().split("\n")) {
                    if (line.startsWith("[event] social")) {
                        openings.add(line);
                    }
                }
            }
        }
        return openings;
    }

    /** How many openings carry the given words, so a line about a death is counted rather than any line at all. */
    private static int openingsAbout(List<String> openings, String words) {
        int count = 0;
        for (String opening : openings) {
            if (opening.contains(words)) {
                count++;
            }
        }
        return count;
    }

    /** The happenings the owner's journal holds, so a test can show that something did not become a fact. */
    private static Set<String> journalKeys(ServerRuntime runtime, ServerPlayer owner) {
        Set<String> keys = new HashSet<>();
        for (var happening :
                runtime.memory().book(owner.getUUID()).journal(owner.getUUID()).recent(12)) {
            keys.add(happening.key());
        }
        return keys;
    }
}
