package dev.friendai.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.autonomy.FreeTime;
import dev.friendai.agent.autonomy.NeedKind;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.agent.turn.Speaker;
import dev.friendai.entity.CompanionCarryData;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionLifeData;
import dev.friendai.entity.CompanionManager;
import dev.friendai.entity.CompanionRenamer;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.PlanOptions;
import dev.friendai.execution.queue.PlanStatus;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.features.combat.ProtectionPolicy;
import dev.friendai.features.cooking.minecraft.FurnaceJob;
import dev.friendai.features.crafting.Station;
import dev.friendai.features.interaction.minecraft.task.WaitTask;
import dev.friendai.features.memory.Category;
import dev.friendai.features.memory.MemoryLimits;
import dev.friendai.features.memory.Subject;
import dev.friendai.features.navigation.minecraft.task.StayTask;
import dev.friendai.features.survival.DeathRecord;
import dev.friendai.foundation.movement.PaceMode;
import dev.friendai.foundation.places.PlaceKind;
import dev.friendai.foundation.places.PlaceSource;
import dev.friendai.foundation.places.PlaceValues;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.server.agent.CompanionPerception;
import dev.friendai.server.agent.chat.ChatRouter;
import dev.friendai.server.agent.chat.CompanionRouting;
import dev.friendai.server.agent.perception.PerceptionContext;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Death keeps what the companion carries, resumes its work and leaves one prompt line behind. */
public class CompanionDeathTests {
    private static final int BED_X = 8;
    private static final int BED_Y = 2;
    private static final int BED_Z = 8;

    /** Answers with one fixed text and records the requests; used to prove the brain still answers after death. */
    private static final class Script implements LlmGateway {
        final List<List<Message>> requests = Collections.synchronizedList(new ArrayList<>());

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            requests.add(new ArrayList<>(messages));
            return CompletableFuture.completedFuture(
                    new LlmResponse("Still here", List.of(), StopReason.END, new Usage(0, 0)));
        }
    }

    private static final class Said implements Speaker {
        final List<String> said = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void say(String text) {
            said.add(text);
        }

        @Override
        public void say(UserMessage message) {}

        @Override
        public void thinking(boolean on) {}

        @Override
        public void error(UserMessage message) {}
    }

    /** A floor with a valid bed at the far edge, so the manager has somewhere to respawn inside the test area. */
    private static ServerPlayer ready(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        setRespawnBed(h, owner);
        return owner;
    }

    private static BlockPos setRespawnBed(GameTestHelper h, ServerPlayer owner) {
        h.setBlock(new BlockPos(BED_X, BED_Y, BED_Z), Blocks.BED.red().defaultBlockState());
        h.setBlock(
                new BlockPos(BED_X, BED_Y, BED_Z - 1),
                Blocks.BED.red().defaultBlockState().setValue(BlockStateProperties.BED_PART, BedPart.HEAD));
        BlockPos bed = h.absolutePos(new BlockPos(BED_X, BED_Y, BED_Z));
        GameTestSupport.runtime(h.getLevel().getServer())
                .companionLife()
                .setRespawnPoint(
                        owner.getUUID(),
                        new CompanionLifeData.RespawnPoint(h.getLevel().dimension(), bed));
        return bed;
    }

    private static void kill(CompanionEntity companion, GameTestHelper h) {
        companion.hurtServer(h.getLevel(), h.getLevel().damageSources().genericKill(), 1000.0f);
    }

    private static Optional<CompanionEntity> replacement(CompanionManager manager, UUID owner, UUID dead) {
        return manager.find(owner).filter(entity -> !entity.getUUID().equals(dead));
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2_400)
    public void lostLogsAreGatheredAgainAndPickedUpByTheOwner(GameTestHelper h) {
        lostLogsAreGatheredAgainAndPickedUpByTheOwner(h, true, false);
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2_400)
    public void nonStrictDeliveryRegathersTheWholeRequestedAmountAfterDeath(GameTestHelper h) {
        lostLogsAreGatheredAgainAndPickedUpByTheOwner(h, false, false);
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2_400)
    public void theSameDeliveryNeedsADecisionAfterLosingItsReplacementStock(GameTestHelper h) {
        lostLogsAreGatheredAgainAndPickedUpByTheOwner(h, true, true);
    }

    private static void lostLogsAreGatheredAgainAndPickedUpByTheOwner(
            GameTestHelper h, boolean strict, boolean secondLoss) {
        ServerPlayer owner = ready(h);
        UUID ownerId = owner.getUUID();
        var server = h.getLevel().getServer();
        var manager = CompanionManager.get(server);
        var runtime = GameTestSupport.runtime(server);
        var sessions = runtime.sessions();
        sessions.setGatewayOverride(ownerId, new Script());
        CompanionEntity companion = manager.summon(owner);
        UUID dead = companion.getUUID();
        var caller = new Caller(ownerId, "Owner", AccessLevel.OWNER);
        var firstLogs = List.of(new BlockPos(4, 2, 3), new BlockPos(4, 3, 3));
        // Two separate sources: a one-item request must not get both logs by felling one trunk.
        var spareLogs = strict
                ? List.of(new BlockPos(8, 2, 5), new BlockPos(8, 3, 5))
                : List.of(new BlockPos(5, 2, 8), new BlockPos(10, 2, 3));
        for (BlockPos log : firstLogs) {
            h.setBlock(log, Blocks.CHERRY_LOG);
            h.assertTrue(
                    GameTestSupport.observeVisible(h, companion, h.absolutePos(log)), "the first logs must be visible");
        }
        String objective = "Bring me 2 cherry logs";
        var goal = sessions.runTool(ownerId, toolCall("set_goal", "{\"text\":\"" + objective + "\"}"), caller);
        h.assertFalse(goal.error(), "the owner's goal was refused: " + goal.content());
        long goalId = runtime.goals().board(ownerId).primary().orElseThrow().id();
        var plan = sessions.runTool(ownerId, toolCall("queue_add", """
                        {
                          "goal": "%s",
                          "goal_id": %d,
                          "steps": [
                            {"tool":"mine_blocks","args":"{\\"block\\":\\"minecraft:cherry_log\\",\\"count\\":2,\\"collect\\":true}"},
                            {"tool":"wait","args":"{\\"seconds\\":10}"},
                            {"tool":"give_items","args":"{\\"item\\":\\"minecraft:cherry_log\\",\\"count\\":2,\\"strict\\":%s}"}
                          ]
                        }
                        """.formatted(objective, goalId, strict)), caller);
        h.assertFalse(plan.error(), "the original gather and delivery plan was refused: " + plan.content());
        AABB arena = new AABB(h.absoluteVec(new Vec3(0, 1, 0)), h.absoluteVec(new Vec3(12, 8, 12)));
        var sequence = h.startSequence()
                .thenWaitUntil(() -> {
                    h.assertTrue(
                            companion
                                    .executionCoordinator()
                                    .activeJob()
                                    .filter(job -> job.tool().equals("wait"))
                                    .isPresent(),
                            "the initial mining job must settle before death");
                    h.assertValueEqual(
                            companion.inventory().countItem(Items.CHERRY_LOG), 2, "the first two logs were gathered");
                    h.assertValueEqual(
                            owner.getInventory().countItem(Items.CHERRY_LOG), 0, "death must precede delivery");
                })
                .thenExecute(() -> {
                    kill(companion, h);
                    var lost = cherryDrops(h, arena);
                    h.assertValueEqual(
                            lost.stream()
                                    .mapToInt(drop -> drop.getItem().getCount())
                                    .sum(),
                            2,
                            "death dropped both logs");
                    lost.forEach(ItemEntity::discard);
                    spareLogs.forEach(log -> h.setBlock(log, Blocks.CHERRY_LOG));
                })
                .thenWaitUntil(() -> h.assertTrue(
                        replacement(manager, ownerId, dead).isPresent(), "the replacement body must respawn"))
                .thenExecute(() -> {
                    var back = replacement(manager, ownerId, dead).orElseThrow();
                    h.assertValueEqual(
                            back.inventory().countItem(Items.CHERRY_LOG),
                            0,
                            "the replacement starts without the lost logs");
                    h.assertValueEqual(
                            runtime.goals()
                                    .board(ownerId)
                                    .primary()
                                    .orElseThrow()
                                    .id(),
                            goalId,
                            "the original goal survives");
                    spareLogs.forEach(log -> GameTestSupport.observeVisible(h, back, h.absolutePos(log)));
                });
        if (secondLoss) {
            var thirdLogs = List.of(new BlockPos(9, 2, 7), new BlockPos(9, 3, 7));
            var secondBody = new UUID[1];
            var interposed = new long[1];
            sequence.thenExecute(() -> {
                        // Let another queued job use the body after the acquisition, before the delivery starts.
                        var back = replacement(manager, ownerId, dead).orElseThrow();
                        var waitArgs = new JsonObject();
                        waitArgs.addProperty("seconds", 4);
                        interposed[0] = back.executionCoordinator()
                                .enqueue(
                                        new QueuedStep(
                                                "wait",
                                                waitArgs,
                                                10,
                                                List.of(new Guard.HasItem("minecraft:cherry_log", 2)),
                                                GuardAction.WAIT,
                                                null,
                                                1,
                                                List.of(),
                                                ownerId,
                                                false),
                                        context -> new WaitTask(80));
                    })
                    .thenWaitUntil(() -> {
                        var back = replacement(manager, ownerId, dead).orElseThrow();
                        h.assertTrue(
                                back.executionCoordinator()
                                        .activeJob()
                                        .filter(job -> job.id() == interposed[0])
                                        .isPresent(),
                                "the intervening wait starts after the repair and before delivery");
                        h.assertValueEqual(
                                back.inventory().countItem(Items.CHERRY_LOG), 2, "the repaired stock exists");
                        secondBody[0] = back.getUUID();
                    })
                    .thenExecute(() -> {
                        kill(replacement(manager, ownerId, dead).orElseThrow(), h);
                        cherryDrops(h, arena).forEach(ItemEntity::discard);
                        thirdLogs.forEach(log -> h.setBlock(log, Blocks.CHERRY_LOG));
                    })
                    .thenWaitUntil(() -> {
                        var back = replacement(manager, ownerId, secondBody[0]).orElse(null);
                        h.assertTrue(back != null, "the second replacement must respawn");
                        var runner = back.executionCoordinator();
                        h.assertValueEqual(
                                runner.idleRepairInserted(), 0, "a second body must not repeat the acquisition");
                        var queue = runner.queue();
                        h.assertTrue(
                                queue.plans().stream()
                                        .anyMatch(p -> queue.planStatus(p.id()) == PlanStatus.NEEDS_DECISION),
                                "the same plan must await the owner's decision");
                        h.assertTrue(
                                thirdLogs.stream()
                                        .allMatch(log -> h.getBlockState(log).is(Blocks.CHERRY_LOG)),
                                "no second acquisition may consume the remaining sources");
                    })
                    .thenSucceed();
            return;
        }
        sequence.thenWaitUntil(() -> {
                    // Mock players do not walk to the toss. Perform the normal pickup after the drop's delay.
                    var back = replacement(manager, ownerId, dead).orElseThrow();
                    for (var delivery : back.delivered().entries()) {
                        if (!delivery.itemId().equals("minecraft:cherry_log")
                                || !(h.getLevel().getEntity(delivery.drop()) instanceof ItemEntity drop)
                                || drop.hasPickUpDelay()) continue;
                        owner.snapTo(drop.getX(), drop.getY(), drop.getZ(), 0, 0);
                        drop.playerTouch(owner);
                    }
                    h.assertValueEqual(
                            owner.getInventory().countItem(Items.CHERRY_LOG),
                            2,
                            "the owner must receive both replacement logs; jobs="
                                    + back.executionCoordinator().queue().jobs());
                    h.assertTrue(
                            spareLogs.stream()
                                    .allMatch(log -> h.getBlockState(log).isAir()),
                            "the replacement logs must come from mining");
                })
                .thenSucceed();
    }

    private static List<ItemEntity> cherryDrops(GameTestHelper h, AABB arena) {
        return h.getLevel()
                .getEntitiesOfClass(
                        ItemEntity.class, arena, drop -> drop.getItem().is(Items.CHERRY_LOG));
    }

    private static ToolCall toolCall(String name, String args) {
        return new ToolCall(name, name, JsonParser.parseString(args).getAsJsonObject(), args, null);
    }

    /**
     * A live session: the world spawn of a desert sat inside sand, the respawned companion was put there and
     * suffocated at once. The respawn now looks for a free surface cell around a shared spawn that is not one.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, skyAccess = true)
    public void aRespawnPointInsideSandMovesToTheSurface(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 2; x <= 6; x++) {
            for (int z = 2; z <= 6; z++) {
                for (int y = 2; y <= 5; y++) h.setBlock(x, y, z, Blocks.SAND);
            }
        }
        BlockPos buried = h.absolutePos(new BlockPos(4, 3, 4));
        BlockPos spot = CompanionManager.surfaceSpawnSpot(h.getLevel(), buried);
        var level = h.getLevel();
        h.assertTrue(
                level.getBlockState(spot).isAir()
                        && level.getBlockState(spot.above()).isAir(),
                "the respawn cell must be free, got " + level.getBlockState(spot) + " at " + h.relativePos(spot));
        h.assertTrue(
                level.getBlockState(spot.below()).isFaceSturdy(level, spot.below(), net.minecraft.core.Direction.UP),
                "the respawn cell must stand on something");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void autoRespawnPrefersSafeGroundNearAnOnlineOwner(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "near-respawn", 2.5, 2, 2.5, true)
                .player();
        setRespawnBed(h, owner);
        CompanionManager manager = GameTestSupport.runtime(h).companions();
        CompanionEntity companion = manager.summon(owner);
        UUID dead = companion.getUUID();
        // All the closest standing cells except the owner's own stand over magma.
        for (int x = 1; x <= 3; x++) {
            for (int z = 1; z <= 3; z++) {
                if (x != 2 || z != 2) h.setBlock(x, 1, z, Blocks.MAGMA_BLOCK);
            }
        }
        kill(companion, h);

        h.startSequence()
                .thenExecuteAfter(
                        159,
                        () -> h.assertTrue(
                                replacement(manager, owner.getUUID(), dead).isEmpty(),
                                "the companion must wait a full eight seconds even when the owner is safe"))
                .thenWaitUntil(() -> h.assertTrue(
                        replacement(manager, owner.getUUID(), dead).isPresent(), "the companion should respawn"))
                .thenExecute(() -> {
                    CompanionEntity revived =
                            replacement(manager, owner.getUUID(), dead).orElseThrow();
                    h.assertTrue(revived.distanceTo(owner) < 5, "the replacement should appear beside the owner");
                    h.assertTrue(
                            h.getLevel()
                                    .getBlockState(revived.blockPosition().below())
                                    .is(Blocks.STONE),
                            "the replacement should stand on safe ground instead of magma");
                    h.assertFalse(
                            revived.getBoundingBox().intersects(owner.getBoundingBox()),
                            "the replacement should have room beside the owner");
                    h.getLevel().getServer().getPlayerList().remove(owner);
                })
                .thenSucceed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 260)
    public void autoRespawnChoosesSafeGroundNearTheOwnerAcrossDimensions(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "respawn-other-world", 2.5, 2, 2.5, true)
                .player();
        setRespawnBed(h, owner);
        CompanionManager manager = GameTestSupport.runtime(h).companions();
        CompanionEntity companion = manager.summon(owner);
        ServerLevel nether = h.getLevel().getServer().getLevel(Level.NETHER);
        h.assertTrue(nether != null, "a real death in a different dimension is required");
        var moved = (CompanionEntity) companion.teleport(new TeleportTransition(
                nether, new Vec3(72.5, 80, 72.5), Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
        h.assertTrue(moved != null && moved.level() == nether, "companion must die in the other dimension");
        UUID dead = moved.getUUID();
        moved.hurtServer(nether, nether.damageSources().genericKill(), 1000.0f);

        h.succeedWhen(() -> {
            var revived = replacement(manager, owner.getUUID(), dead).orElse(null);
            h.assertTrue(revived != null, "waiting for auto-respawn");
            h.assertTrue(
                    revived.level() == owner.level() && revived.distanceTo(owner) < 5,
                    "the replacement should spawn next to its owner in their current dimension");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 260)
    public void autoRespawnWaitsForTheHostileToLeave(GameTestHelper h) {
        GameTestSupport.platform(h, 14);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "hostile-respawn", 3.5, 2, 3.5, true)
                .player();
        CompanionManager manager = GameTestSupport.runtime(h).companions();
        CompanionEntity companion = manager.summon(owner);
        UUID dead = companion.getUUID();
        var hostile = h.spawnWithNoFreeWill(EntityTypes.HUSK, 9, 2, 3);
        hostile.setPersistenceRequired();
        kill(companion, h);

        h.runAfterDelay(200, () -> {
            h.assertTrue(hostile.isAlive(), "the hostile fixture must survive the minimum wait");
            h.assertTrue(
                    replacement(manager, owner.getUUID(), dead).isEmpty(),
                    "a hostile within the landing radius must keep the companion from respawning");
            hostile.discard();
            h.startSequence()
                    .thenWaitUntil(() -> h.assertTrue(
                            replacement(manager, owner.getUUID(), dead).isPresent(),
                            "the companion should return once safe"))
                    .thenExecute(() -> {
                        CompanionEntity revived =
                                replacement(manager, owner.getUUID(), dead).orElseThrow();
                        h.assertTrue(revived.distanceTo(owner) < 5, "the replacement should appear beside the owner");
                        h.getLevel().getServer().getPlayerList().remove(owner);
                    })
                    .thenSucceed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_32, maxTicks = 105, environment = "friendai-gametest:respawn_settings")
    public void autoRespawnUsesTheConfiguredWaitAndRadius(GameTestHelper h) {
        GameTestSupport.platform(h, 28);
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.companion.respawnDelaySec = 2;
        config.companion.respawnTimeoutSec = 4;
        config.companion.respawnThreatRadius = 18;
        runtime.applyConfig(config);
        var owner = GameTestSupport.onlinePlayer(h, "custom-respawn", 6.5, 2, 8.5, true)
                .player();
        BlockPos bed = setRespawnBed(h, owner);
        var manager = runtime.companions();
        var companion = manager.summon(owner);
        UUID dead = companion.getUUID();
        var hostile = h.spawnWithNoFreeWill(EntityTypes.HUSK, 19, 2, 8);
        hostile.setPersistenceRequired();
        kill(companion, h);

        h.runAfterDelay(79, () -> {
            h.assertTrue(hostile.isAlive(), "the hostile must still be present");
            h.assertTrue(
                    replacement(manager, owner.getUUID(), dead).isEmpty(),
                    "the configured radius must reject landings still within eighteen blocks");
            h.startSequence()
                    .thenWaitUntil(() -> h.assertTrue(
                            replacement(manager, owner.getUUID(), dead).isPresent(),
                            "the configured deadline must allow a replacement"))
                    .thenExecute(() -> {
                        CompanionEntity revived =
                                replacement(manager, owner.getUUID(), dead).orElseThrow();
                        BlockPos spawn = revived.blockPosition();
                        var facing = h.getLevel().getBlockState(bed).getValue(BlockStateProperties.HORIZONTAL_FACING);
                        // A live session: the deadline fell back to a bed hundreds of blocks away, then "too far".
                        h.assertFalse(
                                spawn.distSqr(bed) == 1 || spawn.distSqr(bed.relative(facing)) == 1,
                                "an online owner's companion must not fall back to the bed at the deadline");
                        double fromOwner =
                                revived.position().subtract(owner.position()).horizontalDistance();
                        h.assertTrue(
                                fromOwner >= 6 && fromOwner <= 17,
                                "the deadline landing must be in the eight-to-sixteen block ring by the owner, got "
                                        + fromOwner);
                        h.assertTrue(
                                hostile.distanceTo(revived) > 5,
                                "the relaxed radius still keeps the landing away from the hostile");
                        assertFollowsOwner(h, revived);
                        hostile.discard();
                        h.getLevel().getServer().getPlayerList().remove(owner);
                    })
                    .thenSucceed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_32, maxTicks = 140, environment = "friendai-gametest:respawn_deadline")
    public void autoRespawnDeadlineLandsBesideAnOwnerWhenHostilesCoverTheRing(GameTestHelper h) {
        GameTestSupport.platform(h, 28);
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.companion.respawnDelaySec = 2;
        config.companion.respawnTimeoutSec = 4;
        config.companion.respawnThreatRadius = 32;
        config.companion.respawnFallbackThreatRadius = 32;
        config.chat.guestsEnabled = false;
        runtime.applyConfig(config);
        var owner = GameTestSupport.onlinePlayer(h, "deadline-respawn", 20.5, 2, 20.5, true)
                .player();
        BlockPos bed = setRespawnBed(h, owner);
        var manager = runtime.companions();
        var companion = manager.summon(owner);
        UUID dead = companion.getUUID();
        // Every cell of the fallback ring lies inside the relaxed radius of this hostile, so only the last step lands.
        var hostile = h.spawnWithNoFreeWill(EntityTypes.HUSK, 18, 2, 20);
        hostile.setPersistenceRequired();
        kill(companion, h);

        h.startSequence()
                .thenWaitUntil(() -> h.assertTrue(
                        replacement(manager, owner.getUUID(), dead).isPresent(),
                        "the deadline must bring the companion back"))
                .thenExecute(() -> {
                    CompanionEntity revived =
                            replacement(manager, owner.getUUID(), dead).orElseThrow();
                    h.assertTrue(
                            revived.level() == owner.level() && revived.distanceTo(owner) < 3,
                            "with hostiles everywhere around, the nearest standing cell by the owner is used, got "
                                    + revived.distanceTo(owner));
                    h.assertTrue(
                            revived.position().distanceTo(Vec3.atBottomCenterOf(bed)) > 8,
                            "the bed is not used while the owner is online");
                    assertFollowsOwner(h, revived);
                    hostile.discard();
                    h.getLevel().getServer().getPlayerList().remove(owner);
                })
                .thenSucceed();
    }

    /**
     * The idle follow starts on the body's first tick. A forced follow on landing was tried and dropped: it kept a
     * restored task and the walk back to the death drops from starting.
     */
    private static void assertFollowsOwner(GameTestHelper h, CompanionEntity revived) {
        h.assertValueEqual(
                revived.executionCoordinator().currentToolName(),
                "follow",
                "the respawned companion follows its owner");
    }

    @GameTest(structure = GameTestArenas.ARENA_16, environment = "friendai-gametest:respawn_deadline")
    public void talkingWhileTheCompanionRespawnsSaysItIsComingBack(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        // Another test's companion must not answer as a guest's companion would.
        config.chat.guestsEnabled = false;
        runtime.applyConfig(config);
        var owner = GameTestSupport.onlinePlayer(h, "respawn-talk", 2.5, 2, 2.5, true);
        runtime.companionLife().setAutoRespawn(owner.id(), true);
        CompanionEntity companion = runtime.companions().summon(owner.player());
        kill(companion, h);
        owner.drainSystemMessages();

        ChatRouter.onChat(runtime, owner.player(), "@ where are you?");
        TestMenuRequests.voice(owner.player(), "where are you");
        List<String> waiting = translationKeys(owner.drainSystemMessages());
        runtime.companionLife().setAutoRespawn(owner.id(), false);
        ChatRouter.onChat(runtime, owner.player(), "@ where are you?");
        List<String> gone = translationKeys(owner.drainSystemMessages());
        h.getLevel().getServer().getPlayerList().remove(owner.player());

        h.assertValueEqual(
                waiting,
                List.of("friendai.companion.respawning", "friendai.companion.respawning"),
                "chat and voice say the companion is coming back instead of asking for a summon");
        h.assertValueEqual(
                gone, List.of("friendai.voice.need_companion"), "with no respawn coming, the summon path is shown");
        h.succeed();
    }

    /**
     * A companion the child renamed is called by its new name while its body is gone: the name kept in the owner's
     * profile still addresses it, so the child hears that it is coming back rather than nothing at all.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 120, environment = "friendai-gametest:respawn_name")
    public void aRenamedCompanionCalledByNameWhileRespawningSaysItIsComingBack(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var runtime = GameTestSupport.runtime(h);
        // Other batches can leave live companions in this world. Control guest routing in this batch's config.
        runtime.config().chat.guestsEnabled = false;
        var owner = GameTestSupport.onlinePlayer(h, "respawn-renamed", 2.5, 2, 2.5, true);
        runtime.companionLife().setAutoRespawn(owner.id(), true);
        CompanionEntity companion = runtime.companions().summon(owner.player());
        var rename = CompanionRenamer.rename(runtime.profiles(), companion, "Pipkin");
        h.assertValueEqual(rename.outcome(), CompanionRenamer.Outcome.RENAMED, "fixture: saved companion name");
        kill(companion, h);
        owner.drainSystemMessages();

        var nearby = GameTestSupport.onlinePlayer(h, "nearby", 6.5, 2, 2.5, true);
        h.startSequence()
                .thenWaitUntil(() -> h.assertTrue(
                        runtime.companions().find(owner.id()).isEmpty(), "the dead body must finish unloading"))
                .thenExecute(() -> {
                    h.assertTrue(runtime.companions().awaitingRespawn(owner.id()), "replacement is still pending");
                    h.assertValueEqual(
                            runtime.companionName(owner.id()), "Pipkin", "the saved name remains after unload");
                    h.assertTrue(runtime.config().chat.respondToName, "fixture: name addressing is enabled");
                    h.assertTrue(CompanionRouting.route(runtime, owner.player()).isEmpty(), "fixture: no recipient");
                    owner.drainSystemMessages();
                    ChatRouter.onChat(runtime, owner.player(), "Pipkin, where are you?");
                })
                .thenWaitUntil(() -> assertNamedRespawnNotice(h, owner, "with no nearby recipient"))
                .thenExecute(() -> {
                    var other = runtime.companions().summon(nearby.player());
                    CompanionRenamer.rename(runtime.profiles(), other, "Juniper");
                    var sender = owner.player();
                    other.teleportTo(sender.getX(), sender.getY(), sender.getZ());
                    runtime.config().chat.guestsEnabled = true;
                    h.assertValueEqual(
                            CompanionRouting.route(runtime, owner.player()),
                            Optional.of(nearby.id()),
                            "fixture: a different nearby companion is available for guests");
                    ChatRouter.onChat(runtime, owner.player(), "Pipkin, where are you?");
                })
                .thenWaitUntil(() -> assertNamedRespawnNotice(h, owner, "with a different nearby recipient"))
                .thenExecute(() -> {
                    runtime.companionLife().setAutoRespawn(owner.id(), false);
                    runtime.companions().dismiss(nearby.player());
                    h.getLevel().getServer().getPlayerList().remove(nearby.player());
                    h.getLevel().getServer().getPlayerList().remove(owner.player());
                })
                .thenSucceed();
    }

    private static void assertNamedRespawnNotice(
            GameTestHelper h, GameTestSupport.OnlinePlayer owner, String scenario) {
        h.assertValueEqual(
                translationKeys(owner.drainSystemMessages()),
                List.of("friendai.companion.respawning"),
                "the saved name reaches the respawn notice " + scenario);
    }

    /**
     * The respawn search beside an owner at the edge of the loaded world. The loaded chunk offers no ground (the owner
     * is high in the air), so every ring of the search reaches into chunks that are not loaded. Reading one of them
     * would make the server load or generate it on the tick thread; the search must skip those columns and leave
     * every neighbour unloaded.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void theRespawnSearchNeverLoadsAChunkBesideTheOwner(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        ServerConfig.CompanionSection settings = GameTestSupport.runtime(h).config().companion;
        // Far from every test structure and player, so nothing else keeps these chunks loaded.
        ChunkPos loaded = new ChunkPos(40_000, 40_000);
        BlockPos feet = new BlockPos(loaded.getMaxBlockX(), level.getMaxY() - 8, loaded.getMiddleBlockZ());
        int reach = Math.max(4, settings.respawnFallbackMaxRadius);
        List<ChunkPos> neighbours = new ArrayList<>();
        for (int x = (feet.getX() - reach) >> 4; x <= (feet.getX() + reach) >> 4; x++) {
            for (int z = (feet.getZ() - reach) >> 4; z <= (feet.getZ() + reach) >> 4; z++) {
                if (x != loaded.x() || z != loaded.z()) neighbours.add(new ChunkPos(x, z));
            }
        }
        h.assertFalse(neighbours.isEmpty(), "the search must reach past the loaded chunk");
        level.getChunk(loaded.x(), loaded.z());
        h.assertTrue(level.hasChunkAt(feet), "fixture: the owner's chunk is loaded");
        for (ChunkPos chunk : neighbours) {
            h.assertFalse(level.hasChunk(chunk.x(), chunk.z()), "fixture: " + chunk + " must start unloaded");
        }

        BlockPos spot = CompanionManager.ownerSpawnSpot(level, feet, false, settings, true);

        h.assertTrue(spot == null, "there is no ground anywhere in the loaded chunk, got " + spot);
        for (ChunkPos chunk : neighbours) {
            h.assertFalse(level.hasChunk(chunk.x(), chunk.z()), "the search loaded " + chunk);
        }
        h.succeed();
    }

    private static List<String> translationKeys(List<Component> messages) {
        return messages.stream()
                .map(Component::getContents)
                .filter(TranslatableContents.class::isInstance)
                .map(TranslatableContents.class::cast)
                .map(TranslatableContents::getKey)
                .toList();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 640)
    public void autoRespawnFallsBackToTheBedWhenTheOwnerHasNoNearbyGround(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "bed-respawn", 5.5, 2, 5.5, true)
                .player();
        BlockPos bed = setRespawnBed(h, owner);
        CompanionManager manager = GameTestSupport.runtime(h).companions();
        CompanionEntity companion = manager.summon(owner);
        UUID dead = companion.getUUID();
        owner.setNoGravity(true);
        Vec3 airborne = h.absoluteVec(new Vec3(5.5, 6, 5.5));
        owner.teleportTo(airborne.x, airborne.y, airborne.z);
        kill(companion, h);

        h.startSequence()
                .thenExecuteAfter(
                        599,
                        () -> h.assertTrue(
                                replacement(manager, owner.getUUID(), dead).isEmpty(),
                                "the bed must wait until the nearby search reaches its thirty-second deadline"))
                .thenWaitUntil(() -> h.assertTrue(
                        replacement(manager, owner.getUUID(), dead).isPresent(), "the companion should respawn"))
                .thenExecute(() -> {
                    CompanionEntity revived =
                            replacement(manager, owner.getUUID(), dead).orElseThrow();
                    var facing = h.getLevel().getBlockState(bed).getValue(BlockStateProperties.HORIZONTAL_FACING);
                    BlockPos spawn = revived.blockPosition();
                    h.assertTrue(
                            spawn.distSqr(bed) == 1 || spawn.distSqr(bed.relative(facing)) == 1,
                            "with no supported landing by the owner, respawn must be adjacent to the foot or head");
                    h.getLevel().getServer().getPlayerList().remove(owner);
                })
                .thenSucceed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void autoRespawnDeathNoticePromisesReturn(GameTestHelper h) {
        assertDeathNotice(h, true, "friendai.companion.died.auto_respawn");
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void manualRespawnDeathNoticeExplainsSummoning(GameTestHelper h) {
        assertDeathNotice(h, false, "friendai.companion.died");
    }

    private static void assertDeathNotice(GameTestHelper h, boolean autoRespawn, String expectedKey) {
        GameTestSupport.platform(h, 12);
        var owner = GameTestSupport.onlinePlayer(h, "death-notice", 2.5, 2, 2.5, true);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        runtime.companionLife().setAutoRespawn(owner.id(), autoRespawn);
        CompanionEntity companion = runtime.companions().summon(owner.player());
        owner.drainSystemMessages();
        kill(companion, h);

        var notices = owner.drainSystemMessages().stream()
                .map(component -> component.getContents())
                .filter(TranslatableContents.class::isInstance)
                .map(TranslatableContents.class::cast)
                .map(TranslatableContents::getKey)
                .filter(key -> key.startsWith("friendai.companion.died"))
                .toList();
        h.getLevel().getServer().getPlayerList().remove(owner.player());
        h.assertValueEqual(notices, List.of(expectedKey), "the owner must receive the notice for their respawn mode");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void deathDropsLootButKeepsBodyState(GameTestHelper h) {
        ServerPlayer owner = ready(h);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionEntity companion = manager.summon(owner);
        byte[] skin = SkinRenameTests.skinPng(61);
        state.skinHandler().upload(owner, new dev.friendai.transport.payload.SkinUploadC2SPayload(true, skin));
        state.companionLife().setCreativeMode(owner.getUUID(), true);
        long leaseKey = 42L;
        companion
                .stationLease()
                .keep(Station.CRAFTING_TABLE, leaseKey, h.getLevel().getGameTime());
        BlockPos furnacePos = h.absolutePos(new BlockPos(10, BED_Y, 10));
        h.setBlock(new BlockPos(10, BED_Y, 10), Blocks.FURNACE);
        companion
                .furnaceJobs()
                .add(new FurnaceJob(
                        furnacePos,
                        h.getLevel().dimension().identifier().toString(),
                        Station.FURNACE,
                        "iron_ore",
                        "iron_ingot",
                        0,
                        false));
        companion.inventory().addItem(new ItemStack(Items.OAK_LOG, 5));
        companion.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.IRON_BOOTS));
        companion.hunger().load(7, 2.5f, 1.0f);
        companion.addExperience(25);
        companion.setCombatSettings(companion
                .combatSettings()
                .withProtection(ProtectionPolicy.SELF_ONLY)
                .withPursuitLimit(12));
        companion.setPaceMode(PaceMode.RUN);
        AABB spot = companion.getBoundingBox().inflate(6.0);
        UUID dead = companion.getUUID();

        kill(companion, h);
        // A nearby replacement can reclaim the item entities before the first observation.
        // Decline recovery here so the assertions measure the death and restored body only.
        CompanionCarryData.get(h.getLevel().getServer()).setRefuseRecovery(owner.getUUID(), true);

        h.succeedWhen(() -> {
            Optional<CompanionEntity> back = replacement(manager, owner.getUUID(), dead);
            h.assertTrue(back.isPresent(), "the companion should respawn automatically");
            CompanionEntity revived = back.get();
            h.assertValueEqual(
                    revived.inventory().countItem(Items.OAK_LOG), 0, "the replacement body starts with an empty bag");
            h.assertTrue(
                    revived.getItemBySlot(EquipmentSlot.FEET).isEmpty(),
                    "the replacement body does not wear what was dropped");
            h.assertValueEqual(revived.hunger().food(), 7, "hunger must survive death");
            h.assertValueEqual(revived.experience().points(), 25, "experience must survive death");
            h.assertValueEqual(
                    revived.combatSettings().protection(),
                    ProtectionPolicy.SELF_ONLY,
                    "combat settings must survive death");
            h.assertValueEqual(revived.paceMode(), PaceMode.RUN, "pace must survive death");
            h.assertValueEqual(
                    revived.getSkinHash(), SkinRenameTests.canonicalHash(skin), "the owner's skin must survive death");
            h.assertTrue(revived.isSlimSkin(), "the slim arm model must survive death");
            h.assertTrue(revived.creativeMode(), "the creative preference must survive death");
            h.assertValueEqual(
                    revived.stationLease()
                            .held(Station.CRAFTING_TABLE, h.getLevel().getGameTime())
                            .orElse(-1L),
                    leaseKey,
                    "the station lease must survive death");
            h.assertTrue(
                    revived.furnaceJobs().all().stream()
                            .anyMatch(job -> job.pos().equals(furnacePos)),
                    "the loaded furnace must survive death");
            h.assertTrue(
                    h.getLevel().getEntitiesOfClass(ItemEntity.class, spot).stream()
                            .anyMatch(item -> item.getItem().is(Items.OAK_LOG)
                                    && item.getItem().getCount() == 5),
                    "the logs must lie where the companion died");
            h.assertTrue(
                    h.getLevel().getEntitiesOfClass(ItemEntity.class, spot).stream()
                            .anyMatch(item -> item.getItem().is(Items.IRON_BOOTS)),
                    "the boots must lie where the companion died");

            TagValueOutput out = TagValueOutput.createWithContext(
                    ProblemReporter.DISCARDING, h.getLevel().registryAccess());
            revived.saveWithoutId(out);
            CompanionEntity copy = h.spawn(FriendaiEntities.COMPANION, 1, 2, 1);
            copy.load(TagValueInput.create(
                    ProblemReporter.DISCARDING, h.getLevel().registryAccess(), out.buildResult()));
            h.assertValueEqual(copy.inventory().countItem(Items.OAK_LOG), 0, "a world reload keeps the empty bag");
            h.assertTrue(
                    copy.getItemBySlot(EquipmentSlot.FEET).isEmpty(),
                    "a world reload does not resurrect the dropped boots");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void aSecondDeathCallIsNotRecordedTwice(GameTestHelper h) {
        ServerPlayer owner = ready(h);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity companion = manager.summon(owner);

        companion.die(h.getLevel().damageSources().genericKill());
        companion.die(h.getLevel().damageSources().genericKill());

        h.assertValueEqual(
                CompanionCarryData.get(h.getLevel().getServer()).deathCount(owner.getUUID()),
                1,
                "a repeated death path must not append a second record");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void deathResumesAStandaloneTask(GameTestHelper h) {
        ServerPlayer owner = ready(h);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity companion = manager.summon(owner);
        companion.executionCoordinator().start(new StayTask(), "stay");
        UUID dead = companion.getUUID();

        kill(companion, h);

        h.succeedWhen(() -> {
            Optional<CompanionEntity> back = replacement(manager, owner.getUUID(), dead);
            h.assertTrue(back.isPresent(), "the companion should respawn automatically");
            h.assertTrue(
                    back.get().executionCoordinator().current().isPresent(), "the running task should be restored");
            h.assertValueEqual(
                    back.get().executionCoordinator().current().orElseThrow().type(),
                    "stay",
                    "the restored task should be the one that was running");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void deathKeepsTheQueue(GameTestHelper h) {
        ServerPlayer owner = ready(h);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity companion = manager.summon(owner);
        companion
                .executionCoordinator()
                .queue()
                .addDirect(new QueuedStep(
                        "stay", new JsonObject(), null, List.of(), null, null, 1, List.of(), owner.getUUID(), false));
        UUID dead = companion.getUUID();

        kill(companion, h);

        h.succeedWhen(() -> {
            Optional<CompanionEntity> back = replacement(manager, owner.getUUID(), dead);
            h.assertTrue(back.isPresent(), "the companion should respawn automatically");
            h.assertTrue(
                    back.get().executionCoordinator().queue().jobCount() > 0, "the queued work should be restored");
            h.assertTrue(
                    back.get().executionCoordinator().queue().jobs().stream()
                            .noneMatch(
                                    job -> dev.friendai.execution.queue.Job.MISSING_TOOL_RESULT.equals(job.result())),
                    "the restored job must still name a known tool");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void summonAfterDeathRestoresWhenAutoRespawnIsOff(GameTestHelper h) {
        ServerPlayer owner = ready(h);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        state.companionLife().setAutoRespawn(owner.getUUID(), false);
        CompanionEntity companion = manager.summon(owner);
        companion.inventory().addItem(new ItemStack(Items.OAK_LOG, 4));
        UUID dead = companion.getUUID();
        AABB area = companion.getBoundingBox().inflate(8.0);

        kill(companion, h);

        h.runAfterDelay(60, () -> {
            h.assertTrue(
                    replacement(manager, owner.getUUID(), dead).isEmpty(),
                    "auto-respawn is off, so no replacement may appear");
            h.assertTrue(manager.find(owner.getUUID()).isEmpty(), "the dead body should be removed by now");
            CompanionEntity summoned = manager.summon(owner);
            h.assertTrue(!summoned.getUUID().equals(dead), "summoning after a death must create a new body");
            h.succeedWhen(() -> {
                int carried = summoned.inventory().countItem(Items.OAK_LOG);
                int ground = h.getLevel().getEntitiesOfClass(ItemEntity.class, area).stream()
                        .filter(item -> item.getItem().is(Items.OAK_LOG))
                        .mapToInt(item -> item.getItem().getCount())
                        .sum();
                h.assertValueEqual(
                        carried + ground, 4, "the four logs must be either fetched or still where the companion died");
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void deathDropsEveryCarriedStackExactlyOnce(GameTestHelper h) {
        ServerPlayer owner = ready(h);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity companion = manager.summon(owner);
        int carried = 0;
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            int count = slot + 1;
            companion.inventory().setItem(slot, new ItemStack(Items.OAK_LOG, count));
            carried += count;
        }
        companion.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
        companion.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
        companion.setItemSlot(EquipmentSlot.LEGS, new ItemStack(Items.IRON_LEGGINGS));
        companion.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.IRON_BOOTS));
        companion.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_SWORD));
        companion.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
        AABB spot = companion.getBoundingBox().inflate(8.0);
        UUID dead = companion.getUUID();
        int expected = carried;

        kill(companion, h);
        // A nearby replacement can reclaim the item entities before the first observation.
        // Decline recovery here so the assertions measure the death and restored body only.
        CompanionCarryData.get(h.getLevel().getServer()).setRefuseRecovery(owner.getUUID(), true);

        h.succeedWhen(() -> {
            List<ItemEntity> drops = h.getLevel().getEntitiesOfClass(ItemEntity.class, spot);
            int logs = drops.stream()
                    .filter(item -> item.getItem().is(Items.OAK_LOG))
                    .mapToInt(item -> item.getItem().getCount())
                    .sum();
            h.assertValueEqual(logs, expected, "the bag must be dropped once, not doubled or kept");
            // Item entities merge when they land on each other, so only the total proves exactly-once.
            h.assertTrue(
                    drops.stream().anyMatch(item -> item.getItem().is(Items.OAK_LOG)),
                    "the bag must leave the body as drops");
            for (var worn : List.of(
                    Items.IRON_HELMET,
                    Items.IRON_CHESTPLATE,
                    Items.IRON_LEGGINGS,
                    Items.IRON_BOOTS,
                    Items.DIAMOND_SWORD,
                    Items.SHIELD)) {
                long count =
                        drops.stream().filter(item -> item.getItem().is(worn)).count();
                h.assertTrue(count == 1L, "each worn piece must drop exactly once: " + worn + ", got " + count);
            }
            Optional<CompanionEntity> back = replacement(manager, owner.getUUID(), dead);
            h.assertTrue(back.isPresent(), "the companion should respawn automatically");
            h.assertValueEqual(
                    back.get().inventory().countItem(Items.OAK_LOG), 0, "the replacement body carries nothing");
            for (EquipmentSlot slot : EquipmentSlot.values()) {
                h.assertTrue(
                        back.get().getItemBySlot(slot).isEmpty(),
                        "the replacement body must not keep " + slot + " after dropping it");
            }
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void recoveryWalksBackAndCollectsTheDrops(GameTestHelper h) {
        ServerPlayer owner = ready(h);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity companion = manager.summon(owner);
        companion.inventory().addItem(new ItemStack(Items.OAK_LOG, 6));
        companion.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.IRON_BOOTS));
        UUID dead = companion.getUUID();
        CompanionCarryData store = CompanionCarryData.get(h.getLevel().getServer());

        kill(companion, h);

        h.succeedWhen(() -> {
            Optional<CompanionEntity> back = replacement(manager, owner.getUUID(), dead);
            h.assertTrue(back.isPresent(), "the companion should respawn automatically");
            CompanionEntity revived = back.get();
            h.assertTrue(
                    revived.inventory().countItem(Items.OAK_LOG) >= 6,
                    "the logs must be fetched back, carried="
                            + revived.inventory().countItem(Items.OAK_LOG));
            // The trip is guaranteed and reported; a drop the route could not reach stays on the ground and says so.
            boolean bootsCarried = revived.inventory().countItem(Items.IRON_BOOTS) >= 1
                    || revived.getItemBySlot(EquipmentSlot.FEET).is(Items.IRON_BOOTS);
            boolean bootsOnGround =
                    h
                            .getLevel()
                            .getEntitiesOfClass(
                                    ItemEntity.class, revived.getBoundingBox().inflate(24))
                            .stream()
                            .anyMatch(item -> item.getItem().is(Items.IRON_BOOTS));
            h.assertTrue(
                    bootsCarried || bootsOnGround,
                    "the boots must be fetched or reported left behind, carried="
                            + revived.inventory().countItem(Items.IRON_BOOTS));
            h.assertTrue(store.openDrops(owner.getUUID()).isEmpty(), "a finished recovery clears the record");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void aSummonedBodyFetchesTheDropsItLeftBehind(GameTestHelper h) {
        ServerPlayer owner = ready(h);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        state.companionLife().setAutoRespawn(owner.getUUID(), false);
        CompanionEntity companion = manager.summon(owner);
        companion.inventory().addItem(new ItemStack(Items.OAK_LOG, 2));
        UUID dead = companion.getUUID();

        kill(companion, h);

        h.runAfterDelay(40, () -> {
            h.assertTrue(replacement(manager, owner.getUUID(), dead).isEmpty(), "auto-respawn is off here");
            CompanionCarryData store = CompanionCarryData.get(h.getLevel().getServer());
            h.assertTrue(store.openDrops(owner.getUUID()).isPresent(), "the death must leave a record to fetch");
            CompanionEntity summoned = manager.summon(owner);
            h.assertTrue(manager.find(owner.getUUID()).isPresent(), "the summoned body must be indexed");

            var open = store.openDrops(owner.getUUID()).orElseThrow();
            double away = summoned.position()
                    .distanceTo(net.minecraft.world.phys.Vec3.atCenterOf(new BlockPos(open.x(), open.y(), open.z())));
            h.assertTrue(away <= 24, "the drops must be within the detour radius, away=" + away);
            h.succeedWhen(() -> h.assertTrue(
                    summoned.inventory().countItem(Items.OAK_LOG) >= 2,
                    "an idle body must fetch drops left nearby, carried="
                            + summoned.inventory().countItem(Items.OAK_LOG)));
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aRefusalLeavesTheDropsAlone(GameTestHelper h) {
        ServerPlayer owner = ready(h);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity companion = manager.summon(owner);
        companion.inventory().addItem(new ItemStack(Items.OAK_LOG, 3));
        UUID dead = companion.getUUID();
        CompanionCarryData store = CompanionCarryData.get(h.getLevel().getServer());

        kill(companion, h);
        store.setRefuseRecovery(owner.getUUID(), true);

        h.runAfterDelay(180, () -> {
            Optional<CompanionEntity> back = replacement(manager, owner.getUUID(), dead);
            h.assertTrue(back.isPresent(), "the companion still respawns when the owner refuses the trip");
            h.assertValueEqual(
                    back.get().inventory().countItem(Items.OAK_LOG), 0, "a refused recovery must not fetch the logs");
            h.assertTrue(
                    store.refusedRecovery(owner.getUUID()), "the refusal must survive until the owner reverses it");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aSecondDeathReplacesTheOpenRecovery(GameTestHelper h) {
        ready(h);
        CompanionCarryData store = CompanionCarryData.get(h.getLevel().getServer());
        UUID owner = UUID.randomUUID();
        CompoundTag body = new CompoundTag();
        DeathRecord first = new DeathRecord(
                "overworld",
                1,
                2,
                3,
                "lava",
                "",
                10,
                new DeathRecord.Drops(List.of(UUID.randomUUID()), List.of("logs x2"), false),
                null);
        DeathRecord second = new DeathRecord(
                "overworld",
                4,
                5,
                6,
                "fall",
                "",
                20,
                new DeathRecord.Drops(List.of(UUID.randomUUID()), List.of("stone x1"), false),
                null);

        store.record(owner, body, first);
        store.record(owner, body, second);

        h.assertValueEqual(store.openDrops(owner).orElseThrow().x(), 4, "the newest death is the one that is fetched");
        store.clearDrops(owner);
        h.assertTrue(store.openDrops(owner).isEmpty(), "a finished recovery leaves nothing open");
        h.assertTrue(store.lastDeath(owner).isPresent(), "the death itself stays in the log");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void dropsTakenBeforeTheTripClearTheRecord(GameTestHelper h) {
        ServerPlayer owner = ready(h);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity companion = manager.summon(owner);
        companion.inventory().addItem(new ItemStack(Items.OAK_LOG, 2));
        UUID dead = companion.getUUID();
        CompanionCarryData store = CompanionCarryData.get(h.getLevel().getServer());

        kill(companion, h);

        int[] ticks = {0};
        h.succeedWhen(() -> {
            ticks[0]++;
            if (ticks[0] == 40) {
                for (ItemEntity item : h.getLevel()
                        .getEntitiesOfClass(
                                ItemEntity.class, companion.getBoundingBox().inflate(16))) {
                    item.discard();
                }
                h.assertTrue(store.openDrops(owner.getUUID()).isPresent(), "the death still has an open record");
                manager.summon(owner);
            }
            if (ticks[0] > 40) {
                h.assertTrue(
                        store.openDrops(owner.getUUID()).isEmpty(),
                        "a trip to an empty spot clears the record instead of retrying forever");
            }
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void aFullInventoryLeavesTheDropsOnTheGround(GameTestHelper h) {
        ServerPlayer owner = ready(h);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity companion = manager.summon(owner);
        companion.inventory().addItem(new ItemStack(Items.OAK_LOG, 2));
        UUID dead = companion.getUUID();
        CompanionCarryData store = CompanionCarryData.get(h.getLevel().getServer());

        kill(companion, h);

        int[] ticks = {0};
        h.succeedWhen(() -> {
            ticks[0]++;
            if (ticks[0] == 40) {
                CompanionEntity summoned = manager.summon(owner);
                for (int slot = 0; slot < summoned.inventory().getContainerSize(); slot++) {
                    summoned.inventory().setItem(slot, new ItemStack(Items.STONE, 64));
                }
            }
            if (ticks[0] > 40) {
                h.assertTrue(store.openDrops(owner.getUUID()).isEmpty(), "a trip with no room still ends and reports");
                h.assertTrue(
                        h
                                .getLevel()
                                .getEntitiesOfClass(
                                        ItemEntity.class,
                                        companion.getBoundingBox().inflate(24))
                                .stream()
                                .anyMatch(item -> item.getItem().is(Items.OAK_LOG)),
                        "logs that did not fit stay on the ground");
            }
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void deathKeepsPerOwnerStores(GameTestHelper h) {
        ServerPlayer owner = ready(h);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionEntity companion = manager.summon(owner);
        UUID ownerId = owner.getUUID();
        long tick = h.getLevel().getGameTime();
        state.memory()
                .book(ownerId)
                .addFact(
                        Subject.player(ownerId),
                        Category.NOTE,
                        "the owner likes oak",
                        ownerId,
                        "Owner",
                        System.currentTimeMillis(),
                        MemoryLimits.DEFAULTS);
        var profile = state.profiles().profile(ownerId);
        state.profiles()
                .save(
                        ownerId,
                        new dev.friendai.features.memory.CompanionProfile(
                                "Mira", profile.description(), profile.ownerProfile()));
        state.goals().board(ownerId).set("gather oak", List.of(), false, tick);
        state.places()
                .book(ownerId)
                .remember(
                        new PlaceValues(
                                "oak camp",
                                PlaceKind.HOUSE,
                                "house",
                                h.getLevel().dimension().identifier().getPath(),
                                Pos.of(3, 2, 3),
                                4,
                                Set.of(),
                                PlaceSource.MANUAL,
                                ownerId,
                                ""),
                        tick);
        state.freeTime().start(ownerId, FreeTime.Origin.IDLE, "", System.currentTimeMillis());
        state.companionLife().setFollowMode(ownerId, true);
        UUID dead = companion.getUUID();

        kill(companion, h);

        h.succeedWhen(() -> {
            Optional<CompanionEntity> back = replacement(manager, ownerId, dead);
            h.assertTrue(back.isPresent(), "the companion should respawn automatically");
            h.assertTrue(
                    state.memory().book(ownerId).allFacts().stream()
                            .anyMatch(fact -> fact.text().equals("the owner likes oak")),
                    "the memory fact must survive");
            h.assertValueEqual(state.profiles().profile(ownerId).name(), "Mira", "the name");
            h.assertValueEqual(
                    back.get().getCustomName() == null
                            ? ""
                            : back.get().getCustomName().getString(),
                    "Mira",
                    "the name tag must be applied to the new body");
            h.assertTrue(state.goals().board(ownerId).primary().isPresent(), "the owner's goal must survive");
            h.assertTrue(
                    state.places()
                            .book(ownerId)
                            .find(
                                    "oak camp",
                                    h.getLevel().dimension().identifier().getPath())
                            .isPresent(),
                    "the remembered place must survive");
            h.assertTrue(state.freeTime().state(ownerId).on(), "free time must survive");
            h.assertTrue(
                    state.companionLife().followModeChoice(ownerId).orElse(false),
                    "the follow preference must survive");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void deathKeepsAFreeTimeShiftPlan(GameTestHelper h) {
        ServerPlayer owner = ready(h);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionEntity companion = manager.summon(owner);
        UUID ownerId = owner.getUUID();
        long now = System.currentTimeMillis();
        var added = companion
                .executionCoordinator()
                .queue()
                .addPlan(
                        "free time: gather wood",
                        List.of(new QueuedStep(
                                "jump", new JsonObject(), null, List.of(), null, null, 1, List.of(), ownerId, false)),
                        PlanOptions.DEFAULT);
        state.freeTime().start(ownerId, FreeTime.Origin.IDLE, "", now);
        state.freeTime().beginShift(ownerId, "gather wood", List.of(), "", NeedKind.FARM, false, now, now + 600_000L);
        state.freeTime().linkPlan(ownerId, added.planId());
        UUID dead = companion.getUUID();

        kill(companion, h);

        h.succeedWhen(() -> {
            Optional<CompanionEntity> back = replacement(manager, ownerId, dead);
            h.assertTrue(back.isPresent(), "the companion should respawn automatically");
            h.assertTrue(
                    back.get()
                            .executionCoordinator()
                            .queue()
                            .plan(added.planId())
                            .isPresent(),
                    "the shift's plan must be restored with its id");
            var shift = state.freeTime().state(ownerId).shift();
            h.assertTrue(
                    shift != null,
                    "the free-time shift must stay open, history: "
                            + state.freeTime().state(ownerId).history());
            h.assertValueEqual(shift.planId(), added.planId(), "the shift must point at the restored plan");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void deathRecordReachesThePrompt(GameTestHelper h) {
        ServerPlayer owner = ready(h);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity companion = manager.summon(owner);
        UUID dead = companion.getUUID();

        kill(companion, h);

        h.succeedWhen(() -> {
            Optional<CompanionEntity> back = replacement(manager, owner.getUUID(), dead);
            h.assertTrue(back.isPresent(), "the companion should respawn automatically");
            var state = GameTestSupport.runtime(h.getLevel().getServer());
            String prompt = new CompanionPerception(
                            back.get(),
                            () -> new PerceptionContext(state.resourceCandidates(), state.settings(), state.freeTime()))
                    .describe();
            h.assertTrue(prompt.contains("Your last death:"), "the prompt should carry the death, was: " + prompt);
            h.assertTrue(
                    prompt.contains(h.getLevel().dimension().identifier().getPath()),
                    "the death line should name the dimension");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 3600)
    public void firstTurnAfterDeathIsAnswered(GameTestHelper h) {
        ServerPlayer owner = ready(h);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionEntity companion = manager.summon(owner);
        UUID dead = companion.getUUID();
        Script script = new Script();
        Said said = new Said();
        state.sessions().setGatewayOverride(owner.getUUID(), script);
        state.sessions().setSpeakerWrapper(owner.getUUID(), real -> said);

        kill(companion, h);

        h.succeedWhen(() -> {
            Optional<CompanionEntity> back = replacement(manager, owner.getUUID(), dead);
            if (back.isEmpty()) {
                return;
            }
            if (said.said.isEmpty()) {
                ChatRouter.onChat(
                        ServerRuntimeRegistry.getOrCreate(owner.level().getServer()), owner, "Friendai, hi");
            }
            h.assertTrue(said.said.contains("Still here"), "the rebuilt brain must answer, said " + said.said);
        });
    }

    @GameTest
    public void carryStoreRoundTripsThroughItsCodec(GameTestHelper h) {
        CompanionCarryData data = new CompanionCarryData();
        UUID owner = UUID.randomUUID();
        CompoundTag body = new CompoundTag();
        body.putString("Probe", "kept");
        DeathRecord death = new DeathRecord("overworld", 1, 2, 3, "lava", "", 40);
        data.record(owner, body, death);

        Tag encoded = CompanionCarryData.TYPE
                .codec()
                .encodeStart(NbtOps.INSTANCE, data)
                .result()
                .orElseThrow();
        CompanionCarryData decoded = CompanionCarryData.TYPE
                .codec()
                .parse(NbtOps.INSTANCE, encoded)
                .result()
                .orElseThrow();

        h.assertValueEqual(
                decoded.carry(owner).orElseThrow().getString("Probe").orElse(""), "kept", "the body must round-trip");
        h.assertValueEqual(decoded.lastDeath(owner).orElseThrow().describe(), death.describe(), "the death");

        CompoundTag newer = new CompoundTag();
        // One past the current format: a file this build cannot write must stay untouched.
        newer.putInt("version", 3);
        newer.put("owners", new CompoundTag());
        CompanionCarryData future = CompanionCarryData.TYPE
                .codec()
                .parse(NbtOps.INSTANCE, newer)
                .result()
                .orElseThrow();
        future.record(owner, body, death);
        h.assertTrue(future.carry(owner).isEmpty(), "a newer format must not be written by this build");
        Tag reencoded = CompanionCarryData.TYPE
                .codec()
                .encodeStart(NbtOps.INSTANCE, future)
                .result()
                .orElseThrow();
        h.assertValueEqual(
                ((CompoundTag) reencoded).getInt("version").orElse(0), 3, "the newer version header must be kept");
        h.succeed();
    }

    @GameTest(
            structure = GameTestArenas.ARENA_32,
            maxTicks = 800,
            environment = "friendai-gametest:delivery_death_recovery")
    public void aQueuedDeliveryRecoversOnlyItsOwnDeathDropAfterThePickupDelay(GameTestHelper h) {
        var fixture = deliveryDeath(h);
        var own = fixture.drop();
        var foreignPos = h.absoluteVec(new Vec3(28.5, 2.0, 6.5));
        var foreign = new ItemEntity(
                h.getLevel(), foreignPos.x, foreignPos.y, foreignPos.z, new ItemStack(Items.AMETHYST_SHARD, 4));
        foreign.setNeverPickUp();
        h.getLevel().addFreshEntity(foreign);

        h.startSequence()
                .thenWaitUntil(() -> {
                    var back = fixture.replacement().orElse(null);
                    h.assertTrue(back != null, "replacement spawned");
                    h.assertTrue(back.distanceToSqr(own) > 24 * 24, "the idle recovery reflex is out of range");
                    h.assertTrue(own.hasPickUpDelay(), "the death drop is still delayed");
                    h.assertFalse(own.isRemoved(), "the delayed item cannot be moved during activation");
                    h.assertValueEqual(
                            back.inventory().countItem(Items.AMETHYST_SHARD),
                            0,
                            "activation did not take the delayed item");
                })
                .thenWaitUntil(() -> {
                    var back = fixture.replacement().orElseThrow();
                    h.assertTrue(own.isRemoved(), "the companion walked to and collected its death drop");
                    h.assertValueEqual(foreign.getItem().getCount(), 4, "the unrelated item was left alone");
                    h.assertTrue(!back.delivered().entries().isEmpty(), "the carried share was handed over");
                    h.assertValueEqual(back.inventory().countItem(Items.AMETHYST_SHARD), 1, "one remains in reserve");
                    h.assertValueEqual(
                            back.executionCoordinator().idleRepairInserted(), 0, "there was no replacement mining");
                })
                .thenSucceed();
    }

    @GameTest(
            structure = GameTestArenas.ARENA_32,
            maxTicks = 800,
            environment = "friendai-gametest:delivery_death_recovery")
    public void aDeliveryPlanCanPauseAndCancelItsDeathDropTrip(GameTestHelper h) {
        var fixture = deliveryDeath(h);
        h.startSequence()
                .thenWaitUntil(() -> {
                    assertRecoveryRunning(h, fixture);
                    var back = fixture.replacement().orElseThrow();
                    h.assertTrue(
                            back.distanceToSqr(fixture.drop()) <= 20 * 20,
                            "the delivery walked into range of the idle recovery reflex");
                })
                .thenExecute(() -> fixture.editPlan(h, "pause"))
                .thenExecuteAfter(4, () -> {
                    var back = fixture.replacement().orElseThrow();
                    h.assertFalse(
                            back.executionCoordinator().currentToolName().equals("recover_drops"),
                            "the paused delivery releases the body from its recovery trip");
                    h.assertFalse(fixture.drop().isRemoved(), "the paused delivery has not picked up the drop");
                    var persistence = fixture.runtime().taskPersistence();
                    var saved = persistence.capture(back.executionCoordinator()).orElseThrow();
                    persistence.restore(
                            back, persistence.decode(persistence.encode(saved)).orElseThrow());
                })
                .thenExecuteAfter(4, () -> {
                    var back = fixture.replacement().orElseThrow();
                    h.assertFalse(
                            back.executionCoordinator().currentToolName().equals("recover_drops"),
                            "a reloaded delivery still obeys the plan's pause");
                    fixture.editPlan(h, "resume");
                })
                .thenWaitUntil(() -> assertRecoveryRunning(h, fixture))
                .thenExecute(() -> fixture.editPlan(h, "cancel"))
                .thenExecuteAfter(180, () -> {
                    var back = fixture.replacement().orElseThrow();
                    h.assertFalse(
                            back.executionCoordinator().currentToolName().equals("recover_drops"),
                            "the cancelled delivery has no recovery trip");
                    h.assertFalse(fixture.drop().hasPickUpDelay(), "the drop became eligible during the wait");
                    h.assertFalse(fixture.drop().isRemoved(), "the cancelled trip leaves the drop on the ground");
                    h.assertValueEqual(back.inventory().countItem(Items.AMETHYST_SHARD), 0, "nothing was recovered");
                })
                .thenSucceed();
    }

    private static void assertRecoveryRunning(GameTestHelper h, DeliveryDeath fixture) {
        var back = fixture.replacement().orElse(null);
        h.assertTrue(back != null, "replacement spawned");
        h.assertValueEqual(back.executionCoordinator().currentToolName(), "recover_drops", "the delivery trip started");
    }

    private record DeliveryDeath(ServerRuntime runtime, Caller caller, UUID dead, long plan, ItemEntity drop) {
        Optional<CompanionEntity> replacement() {
            return CompanionDeathTests.replacement(runtime.companions(), caller.uuid(), dead);
        }

        void editPlan(GameTestHelper h, String action) {
            var args = new JsonObject();
            args.addProperty("action", action);
            args.addProperty("plan", plan);
            var response = runtime.sessions().runTool(caller.uuid(), toolCall("queue_edit", args.toString()), caller);
            h.assertFalse(response.error(), response.content());
        }
    }

    private static DeliveryDeath deliveryDeath(GameTestHelper h) {
        GameTestSupport.platform(h, 32);
        h.setBlock(2, 2, 6, Blocks.BED.red().defaultBlockState());
        h.setBlock(2, 2, 5, Blocks.BED.red().defaultBlockState().setValue(BlockStateProperties.BED_PART, BedPart.HEAD));
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 3);
        UUID ownerId = owner.getUUID();
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.autonomy.enabled = false;
        runtime.applyConfig(config);
        runtime.companionLife()
                .setRespawnPoint(
                        ownerId,
                        new CompanionLifeData.RespawnPoint(
                                h.getLevel().dimension(), h.absolutePos(new BlockPos(2, 2, 6))));
        var manager = runtime.companions();
        var companion = manager.summon(owner);
        var dead = companion.getUUID();
        // Past the idle reflex's nearby range: the waiting delivery must own the recovery.
        Vec3 deathSpot = h.absoluteVec(new Vec3(30.5, 2, 6.5));
        companion.snapTo(deathSpot.x, deathSpot.y, deathSpot.z, 0, 0);
        companion.executionCoordinator().suspend();
        companion.inventory().addItem(new ItemStack(Items.AMETHYST_SHARD, 2));
        var caller = new Caller(ownerId, "Owner", AccessLevel.OWNER);
        var args = new JsonObject();
        args.addProperty("item", "minecraft:amethyst_shard");
        args.addProperty("count", 1);
        args.addProperty("retain", 1);
        args.addProperty("strict", true);
        var step = new JsonObject();
        step.addProperty("tool", "give_items");
        step.addProperty("args", args.toString());
        var steps = new com.google.gson.JsonArray();
        steps.add(step);
        var plan = new JsonObject();
        plan.add("steps", steps);
        plan.addProperty("auto_repair", true);
        var queued = runtime.sessions().runTool(ownerId, toolCall("queue_add", plan.toString()), caller);
        h.assertFalse(queued.error(), queued.content());
        long planId =
                companion.executionCoordinator().queue().plans().getFirst().id();

        kill(companion, h);
        var dropId = CompanionCarryData.get(h.getLevel().getServer())
                .openDrops(ownerId)
                .orElseThrow()
                .drops()
                .entities()
                .getFirst();
        var own = (ItemEntity) h.getLevel().getEntity(dropId);
        own.setPickUpDelay(config.companion.respawnDelaySec * SharedConstants.TICKS_PER_SECOND + 150);
        return new DeliveryDeath(runtime, caller, dead, planId, own);
    }
}
