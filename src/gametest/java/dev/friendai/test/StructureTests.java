package dev.friendai.test;

import com.google.gson.JsonParser;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.construction.minecraft.task.SpecialStructureTask;
import dev.friendai.features.construction.special.Offset;
import dev.friendai.features.construction.special.SpecialStructure;
import dev.friendai.features.construction.special.StructureBook;
import dev.friendai.features.construction.special.StructureSnapshot;
import dev.friendai.features.navigation.minecraft.task.TravelThroughPortalTask;
import dev.friendai.features.places.PlaceFile;
import dev.friendai.features.places.PlaceRegistry;
import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.places.PlaceKind;
import dev.friendai.foundation.places.PlaceLimits;
import dev.friendai.server.agent.chat.ChatRouter;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.structure.StructureIndex;
import dev.friendai.task.structure.StructureSite;
import dev.friendai.task.structure.StructureSnapshotBuilder;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;

public class StructureTests {
    private static SpecialStructure structure(String id) {
        return StructureBook.withBuiltins().get(id).orElseThrow();
    }

    private static StructureSnapshot snapshot(GameTestHelper h, CompanionEntity c, String id, int max) {
        StructureSite site = new StructureSite(h.absolutePos(new BlockPos(2, 2, 2)), Rotation.NONE);
        return StructureSnapshotBuilder.build(h.getLevel(), c, structure(id), site, max);
    }

    @GameTest
    public void book_matches_registries(GameTestHelper h) {
        var problems = StructureIndex.validate(StructureBook.withBuiltins());
        h.assertTrue(problems.isEmpty(), "registry problems: " + problems);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void snapshot_reports_free_site(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        StructureSnapshot snap = snapshot(h, c, "iron_golem", 4);
        h.assertTrue(snap.footprintFree(), "footprint should be free");
        h.assertFalse(snap.entityInFootprint(), "nobody stands there");
        h.assertFalse(snap.protectedArea(), "site is not protected");
        h.assertFalse(snap.inEnd(), "overworld");
        h.assertTrue(snap.correctBodyBlocks().isEmpty(), "nothing built yet");
        h.assertFalse(snap.outcomeAlreadyPresent(), "nothing finished yet");
        h.assertTrue(snap.nearbySpawned() == 0, "no golems yet, got " + snap.nearbySpawned());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void snapshot_sees_companion_in_footprint(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        StructureSnapshot snap = snapshot(h, c, "iron_golem", 4);
        h.assertTrue(snap.entityInFootprint(), "the companion stands in the footprint");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void snapshot_sees_player_in_footprint(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        GameTestSupport.mockPlayerAt(h, 3, 2, 2);
        StructureSnapshot snap = snapshot(h, c, "iron_golem", 4);
        h.assertTrue(snap.entityInFootprint(), "the player stands in the footprint");
        h.assertTrue(snap.blockers().contains("minecraft:player"), "blockers were " + snap.blockers());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void player_on_site_waits_instead_of_failing(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        c.inventory().addItem(new ItemStack(Items.IRON_BLOCK, 4));
        GameTestSupport.mockPlayerAt(h, 3, 2, 2);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task(h, "iron_golem", 2, 2, 2), "special:iron_golem");
        int[] ticks = {0};
        h.succeedWhen(() -> {
            runner.tick();
            ticks[0]++;
            if (ticks[0] < 205) {
                h.assertTrue(
                        result.status == null,
                        "must wait for the player, failed at tick " + ticks[0] + ": " + result.summary);
                return;
            }
            h.assertTrue(result.status == TaskStatus.FAILED, "status " + result.status + ": " + result.summary);
            h.assertTrue(result.summary.contains("minecraft:player"), "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void snapshot_counts_nearby_golems(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        h.spawn(EntityTypes.IRON_GOLEM, 6, 2, 2);
        h.spawn(EntityTypes.IRON_GOLEM, 7, 2, 3);
        h.spawn(EntityTypes.SNOW_GOLEM, 6, 2, 3);
        StructureSnapshot snap = snapshot(h, c, "iron_golem", 4);
        h.assertTrue(snap.nearbySpawned() == 2, "expected 2 iron golems, got " + snap.nearbySpawned());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void snapshot_marks_matching_body_blocks(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        h.setBlock(3, 2, 2, net.minecraft.world.level.block.Blocks.IRON_BLOCK);
        StructureSnapshot snap = snapshot(h, c, "iron_golem", 4);
        h.assertTrue(
                snap.correctBodyBlocks().contains(new dev.friendai.features.construction.special.Offset(1, 0, 0)),
                "the iron block at offset 1,0,0 should count as built");
        h.assertTrue(snap.footprintFree(), "a correct body block does not block the footprint");
        h.succeed();
    }

    private static final class Result implements TaskEventSink {
        TaskStatus status;
        String summary = "";
        int cancelled;

        @Override
        public void onFinished(int id, String toolName, TaskStatus status, String summary) {
            this.status = status;
            this.summary = summary;
        }

        @Override
        public void onCancelled(int id, String toolName, String reason) {
            cancelled++;
        }

        @Override
        public void onNotice(String text) {}
    }

    private static ExecutionCoordinator runner(CompanionEntity companion, Result result) {
        return runner(companion, result, 600);
    }

    private static ExecutionCoordinator runner(CompanionEntity companion, Result result, int timeoutSec) {
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> timeoutSec, () -> false);
        runner.setEventSink(result);
        return runner;
    }

    /** An owner of its own, so a recorded place never collides with another test's book. */
    private static UUID owner(GameTestHelper h, CompanionEntity companion) {
        var player = GameTestSupport.onlinePlayer(h, "portal", 1, 2, 1, true);
        companion.setOwner(player.id());
        return player.id();
    }

    /** A lit portal frame at a test-relative site, with the blocks vanilla would have placed on ignition. */
    private static void litPortalAt(GameTestHelper h, int x, int y, int z) {
        StructureSite site = new StructureSite(h.absolutePos(new BlockPos(x, y, z)), Rotation.NONE);
        SpecialStructure portal = structure("nether_portal");
        for (var block : portal.body().blocks()) {
            h.getLevel()
                    .setBlock(
                            site.pos(portal, new Offset(block.x(), block.y(), block.z())),
                            Blocks.OBSIDIAN.defaultBlockState(),
                            3);
        }
        for (int dx = 1; dx <= 2; dx++) {
            for (int dy = 1; dy <= 3; dy++) {
                h.setBlock(x + dx, y + dy, z, Blocks.NETHER_PORTAL);
            }
        }
    }

    /**
     * GameTests share one world, so a portal an earlier test built in a neighbouring cell can sit inside the 16-block
     * search of this one. Clear those lit blocks; frames stay and nothing a later test owns has been built yet.
     */
    private static void clearStrayPortals(GameTestHelper h, CompanionEntity companion) {
        BlockPos origin = companion.blockPosition();
        var level = h.getLevel();
        for (int dx = -16; dx <= 16; dx++) {
            for (int dz = -16; dz <= 16; dz++) {
                if (!level.hasChunkAt(origin.offset(dx, 0, dz))) {
                    continue;
                }
                for (int dy = -4; dy <= 4; dy++) {
                    BlockPos at = origin.offset(dx, dy, dz);
                    if (level.getBlockState(at).is(Blocks.NETHER_PORTAL)) {
                        level.removeBlock(at, false);
                    }
                }
            }
        }
    }

    private static SpecialStructureTask task(GameTestHelper h, String id, int x, int y, int z) {
        return new SpecialStructureTask(structure(id), h.absolutePos(new BlockPos(x, y, z)), Rotation.NONE, 4);
    }

    private static int count(GameTestHelper h, net.minecraft.world.entity.EntityType<?> type) {
        return h.getLevel()
                .getEntities(type, h.getBounds().inflate(4), e -> true)
                .size();
    }

    private static ToolResult callTool(
            GameTestHelper h, CompanionEntity c, UUID caller, AccessLevel access, String name, String json) {
        ToolCall call = new ToolCall("1", name, JsonParser.parseString(json).getAsJsonObject(), json, null);
        return GameTestToolRegistry.create(c, () -> 32).bind(c).execute(call, new Caller(caller, "tester", access));
    }

    private static String siteArgs(GameTestHelper h, String kind, int x, int y, int z) {
        BlockPos pos = h.absolutePos(new BlockPos(x, y, z));
        return "{\"kind\":\"" + kind + "\",\"x\":" + pos.getX() + ",\"y\":" + pos.getY() + ",\"z\":" + pos.getZ()
                + ",\"facing\":\"south\"}";
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void tool_build_special_builds_snow_golem(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 8);
        // The job re-derives the caller's access when it activates, so the caller has to be the companion's owner.
        UUID owner = owner(h, c);
        c.inventory().addItem(new ItemStack(Items.SNOW_BLOCK, 2));
        c.inventory().addItem(new ItemStack(Items.CARVED_PUMPKIN, 1));
        ToolResult r = callTool(h, c, owner, AccessLevel.OWNER, "build_special", siteArgs(h, "snow_golem", 3, 2, 3));
        h.assertFalse(r.error(), "error: " + r.content());
        h.succeedWhen(() -> h.assertTrue(count(h, EntityTypes.SNOW_GOLEM) >= 1, "a snow golem should exist"));
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void tool_build_special_rejects_unknown_kind(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 8);
        ToolResult r =
                callTool(h, c, UUID.randomUUID(), AccessLevel.TRUSTED, "build_special", siteArgs(h, "dragon", 3, 2, 3));
        h.assertTrue(r.error(), "an unknown kind must be an error");
        h.assertTrue(r.content().contains("iron_golem"), "the error should list valid kinds: " + r.content());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void tool_plan_special_reports_missing_item(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 8);
        ToolResult r = callTool(
                h, c, UUID.randomUUID(), AccessLevel.TRUSTED, "plan_special", siteArgs(h, "nether_portal", 3, 2, 3));
        h.assertFalse(r.error(), "error: " + r.content());
        h.assertTrue(r.content().contains("minecraft:flint_and_steel"), "result was " + r.content());
        h.assertTrue(
                c.executionCoordinator().current().isEmpty()
                        || !c.executionCoordinator().current().get().type().startsWith("special:"),
                "planning must not start a task");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void tool_build_special_needs_the_finishing_block(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 8);
        c.inventory().addItem(new ItemStack(Items.SNOW_BLOCK, 2));
        ToolResult r = callTool(
                h, c, UUID.randomUUID(), AccessLevel.TRUSTED, "build_special", siteArgs(h, "snow_golem", 3, 2, 3));
        h.assertTrue(r.error(), "no pumpkin must be refused up front");
        h.assertTrue(r.content().contains("minecraft:carved_pumpkin"), "result was " + r.content());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void tool_build_special_guest_denied(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 8);
        ToolResult r = callTool(
                h, c, UUID.randomUUID(), AccessLevel.GUEST, "build_special", siteArgs(h, "snow_golem", 3, 2, 3));
        h.assertTrue(r.error(), "a guest must not build");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void snow_golem_spawns(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 8);
        c.inventory().addItem(new ItemStack(Items.SNOW_BLOCK, 2));
        c.inventory().addItem(new ItemStack(Items.CARVED_PUMPKIN, 1));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task(h, "snow_golem", 3, 2, 3), "build_special");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + ": " + result.summary);
            h.assertTrue(count(h, EntityTypes.SNOW_GOLEM) >= 1, "a snow golem should exist");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1600)
    public void iron_golem_spawns(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        c.inventory().addItem(new ItemStack(Items.IRON_BLOCK, 4));
        c.inventory().addItem(new ItemStack(Items.CARVED_PUMPKIN, 1));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task(h, "iron_golem", 3, 2, 3), "build_special");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + ": " + result.summary);
            h.assertTrue(count(h, EntityTypes.IRON_GOLEM) >= 1, "an iron golem should exist");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 4000)
    public void nether_portal_lights(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        c.inventory().addItem(new ItemStack(Items.OBSIDIAN, 10));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 16));
        c.inventory().addItem(new ItemStack(Items.FLINT_AND_STEEL, 1));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task(h, "nether_portal", 3, 2, 3), "build_special");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + ": " + result.summary);
            h.assertTrue(h.getBlockState(new BlockPos(4, 3, 3)).is(Blocks.NETHER_PORTAL), "the portal should be lit");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 5000)
    public void a_nether_portal_at_an_edge_site_transits(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        c.inventory().addItem(new ItemStack(Items.OBSIDIAN, 10));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 16));
        c.inventory().addItem(new ItemStack(Items.FLINT_AND_STEEL, 1));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task(h, "nether_portal", 12, 2, 12), "build_special");
        boolean[] entered = {false};
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + ": " + result.summary);
            BlockPos portal = null;
            for (BlockPos p : BlockPos.betweenClosed(new BlockPos(12, 3, 12), new BlockPos(15, 7, 15))) {
                if (h.getBlockState(p).is(Blocks.NETHER_PORTAL)) {
                    portal = h.absolutePos(p);
                    break;
                }
            }
            h.assertTrue(portal != null, "the built portal should exist");
            if (!entered[0]) {
                c.teleportTo(portal.getX() + 0.5, portal.getY(), portal.getZ() + 0.5);
                entered[0] = true;
                return;
            }
            h.assertTrue(
                    c.level().dimension().identifier().toString().equals("minecraft:the_nether"),
                    "still in " + c.level().dimension().identifier());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 4000)
    public void a_lit_portal_transits_a_companion(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        c.inventory().addItem(new ItemStack(Items.OBSIDIAN, 10));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 16));
        c.inventory().addItem(new ItemStack(Items.FLINT_AND_STEEL, 1));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task(h, "nether_portal", 3, 2, 3), "build_special");
        boolean[] entered = {false};
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + ": " + result.summary);
            if (!entered[0]) {
                BlockPos portal = h.absolutePos(new BlockPos(4, 3, 3));
                h.assertTrue(h.getBlockState(new BlockPos(4, 3, 3)).is(Blocks.NETHER_PORTAL), "portal lit");
                c.teleportTo(portal.getX() + 0.5, portal.getY(), portal.getZ() + 0.5);
                entered[0] = true;
                return;
            }
            h.assertTrue(
                    c.level().dimension().identifier().toString().equals("minecraft:the_nether"),
                    "still in " + c.level().dimension().identifier() + " at " + c.blockPosition());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 4000)
    public void a_portal_task_walks_through_the_lit_portal(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        owner(h, c);
        c.executionCoordinator().setPaused(true);
        clearStrayPortals(h, c);
        c.inventory().addItem(new ItemStack(Items.OBSIDIAN, 10));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 16));
        c.inventory().addItem(new ItemStack(Items.FLINT_AND_STEEL, 1));
        Result built = new Result();
        ExecutionCoordinator builder = runner(c, built);
        builder.start(task(h, "nether_portal", 3, 2, 3), "build_special");
        boolean[] started = {false};
        h.succeedWhen(() -> {
            if (!started[0]) {
                builder.tick();
                h.assertTrue(built.status == TaskStatus.SUCCESS, "portal build " + built.status + ": " + built.summary);
                started[0] = true;
                builder.start(new TravelThroughPortalTask("minecraft:the_nether"), "travel_through_portal");
                return;
            }
            builder.tick();
            h.assertTrue(
                    c.level().dimension().identifier().toString().equals("minecraft:the_nether"),
                    "still in " + c.level().dimension().identifier() + " at " + c.blockPosition());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void blocked_by_stone(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        c.inventory().addItem(new ItemStack(Items.SNOW_BLOCK, 2));
        c.inventory().addItem(new ItemStack(Items.CARVED_PUMPKIN, 1));
        h.setBlock(3, 3, 3, Blocks.STONE);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task(h, "snow_golem", 3, 2, 3), "build_special");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "status " + result.status);
            h.assertTrue(result.summary.contains("room"), "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void protected_area_fails_with_reason(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        c.inventory().addItem(new ItemStack(Items.SNOW_BLOCK, 2));
        c.inventory().addItem(new ItemStack(Items.CARVED_PUMPKIN, 1));
        c.hands().overrideProtection(pos -> true);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task(h, "snow_golem", 3, 2, 3), "build_special");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "status " + result.status);
            h.assertTrue(result.summary.contains("protect"), "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void finishing_item_missing_names_item(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        c.inventory().addItem(new ItemStack(Items.OBSIDIAN, 10));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task(h, "nether_portal", 3, 2, 3), "build_special");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "status " + result.status);
            h.assertTrue(result.summary.contains("flint_and_steel"), "summary was " + result.summary);
            h.assertTrue(h.getBlockState(new BlockPos(3, 3, 3)).isAir(), "nothing should be built without the item");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void existing_frame_skips_building(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        c.inventory().addItem(new ItemStack(Items.FLINT_AND_STEEL, 1));
        StructureSite site = new StructureSite(h.absolutePos(new BlockPos(3, 2, 3)), Rotation.NONE);
        SpecialStructure portal = structure("nether_portal");
        for (var block : portal.body().blocks()) {
            h.getLevel()
                    .setBlock(
                            site.pos(portal, new Offset(block.x(), block.y(), block.z())),
                            Blocks.OBSIDIAN.defaultBlockState(),
                            3);
        }
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task(h, "nether_portal", 3, 2, 3), "build_special");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + ": " + result.summary);
            h.assertTrue(h.getBlockState(new BlockPos(4, 3, 3)).is(Blocks.NETHER_PORTAL), "the portal should be lit");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1800)
    public void remoteComeCrossesARealPortalAndStartsTheWalkToTheOwner(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var runtime = GameTestSupport.runtime(h);
        var owner = GameTestSupport.onlinePlayer(h, "portal-order-owner", 10, 2, 10, true);
        CompanionEntity companion = runtime.companions().summon(owner.player());
        companion.setFollowMode(false);
        clearStrayPortals(h, companion);
        litPortalAt(h, 4, 2, 8);

        var nether = h.getLevel().getServer().getLevel(Level.NETHER);
        h.assertTrue(nether != null, "a real second dimension is required");
        owner.player().teleportTo(nether, companion.getX() / 8 + 40, 80, companion.getZ() / 8, Set.of(), 0, 0, false);
        owner.player().setNoGravity(true);
        ChatRouter.onChat(runtime, owner.player(), "@ come here");

        h.assertValueEqual(
                companion.executionCoordinator().currentToolName(),
                "travel_through_portal",
                "the native order must start the portal trip");
        var trace = TaskTrace.of(h, companion.executionCoordinator(), companion);
        trace.succeedWhen(() -> {
            CompanionEntity body = runtime.companions().find(owner.id()).orElse(null);
            h.assertTrue(body != null && body.level() == nether, "waiting for the real portal crossing");
            h.assertValueEqual(body.executionCoordinator().currentToolName(), "go_to", "one-shot walk after arrival");
            h.assertFalse(body.followMode(), "coming once must not turn on following");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 6000)
    public void portal_trip_builds_lights_and_records_the_return_anchor(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        // The runtime attaches the companion manager, which the trip needs to index the body it arrives in.
        var state = GameTestSupport.runtime(h);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        UUID ownerId = owner(h, c);
        c.executionCoordinator().setPaused(true);
        clearStrayPortals(h, c);
        c.inventory().addItem(new ItemStack(Items.OBSIDIAN, 10));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 16));
        c.inventory().addItem(new ItemStack(Items.FLINT_AND_STEEL, 1));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result, 1800);
        runner.start(new TravelThroughPortalTask("the_nether"), "travel_through_portal");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + ": " + result.summary);
            // Crossing a dimension replaces the body, so the body that matters is the one the owner index holds.
            CompanionEntity arrived =
                    CompanionManager.get(h.getLevel().getServer()).find(ownerId).orElse(null);
            h.assertTrue(arrived != null, "the arriving body should be indexed for its owner");
            h.assertTrue(
                    arrived.level().dimension().identifier().toString().equals("minecraft:the_nether"),
                    "still in " + arrived.level().dimension().identifier() + " at " + arrived.blockPosition());
            PlaceRegistry book = state.places().book(ownerId);
            Place anchor = book.find("return portal", "minecraft:overworld").orElse(null);
            h.assertTrue(
                    anchor != null && anchor.kind() == PlaceKind.PORTAL,
                    "the return anchor should be a portal place, got " + anchor);
            PlaceRegistry reloaded = PlaceFile.decode(PlaceFile.encode(book), PlaceLimits.DEFAULTS);
            h.assertTrue(
                    reloaded.find("return portal", "minecraft:overworld").isPresent(),
                    "the return anchor should survive a save and reload");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void a_portal_build_without_materials_is_a_typed_refusal(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        owner(h, c);
        c.executionCoordinator().setPaused(true);
        clearStrayPortals(h, c);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TravelThroughPortalTask("the_nether"), "travel_through_portal");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "status " + result.status);
            h.assertTrue(result.summary.contains("minecraft:obsidian"), "summary was " + result.summary);
            h.assertTrue(
                    c.level().dimension().identifier().toString().equals("minecraft:overworld"),
                    "a refused trip must not move the companion to "
                            + c.level().dimension().identifier());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void a_cancelled_portal_trip_stops_without_a_turn(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        owner(h, c);
        c.executionCoordinator().setPaused(true);
        clearStrayPortals(h, c);
        litPortalAt(h, 3, 2, 3);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TravelThroughPortalTask("the_nether"), "travel_through_portal");
        for (int tick = 0; tick < 5; tick++) {
            runner.tick();
        }
        runner.stop("cancelled by the test");
        h.assertValueEqual(result.cancelled, 1, "the running trip should be cancelled, not finished");
        h.assertTrue(result.status == null, "a cancelled task reports no finished status, got " + result.status);
        h.assertTrue(
                c.level().dimension().identifier().toString().equals("minecraft:overworld"),
                "the companion must stay in the overworld, now in "
                        + c.level().dimension().identifier());
        h.assertTrue(c.getNavigation().isDone(), "navigation should be stopped by the cancel");
        h.succeed();
    }
}
