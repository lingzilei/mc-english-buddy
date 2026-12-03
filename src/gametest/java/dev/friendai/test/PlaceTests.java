package dev.friendai.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolExecutor;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.farming.minecraft.task.FarmTask;
import dev.friendai.features.places.PlaceCandidate;
import dev.friendai.features.places.PlaceSettings;
import dev.friendai.features.places.minecraft.OwnerLandmarkWatch;
import dev.friendai.features.places.minecraft.PlaceService;
import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.places.PlaceKind;
import dev.friendai.foundation.places.PlaceSource;
import dev.friendai.foundation.places.PlaceValues;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.infrastructure.config.ConfigStores;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.TaskStatus;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.Vec3;

public class PlaceTests {
    private static final class Result implements TaskEventSink {
        TaskStatus status;
        String summary;
        /** Set to mirror the brain's hook: what a successful task noticed lands in the owner's book. */
        CompanionEntity companion;

        @Override
        public void onFinished(int id, String toolName, TaskStatus status, String summary) {
            this.status = status;
            this.summary = summary;
        }

        @Override
        public void onCancelled(int id, String toolName, String reason) {
            this.summary = "cancelled: " + reason;
        }

        @Override
        public void onPlace(PlaceCandidate candidate, String toolName) {
            if (companion != null) {
                placeService(companion).autoRegister(companion, candidate);
            }
        }
    }

    private static PlaceService placeService(CompanionEntity companion) {
        return GameTestSupport.runtime(companion.level().getServer()).placeService();
    }

    private static ToolResult runAs(ToolExecutor tools, String name, String json, Caller caller) {
        JsonObject args = JsonParser.parseString(json).getAsJsonObject();
        return tools.execute(new ToolCall("1", name, args, json, null), caller);
    }

    private static ToolExecutor tools(CompanionEntity companion) {
        return GameTestToolRegistry.create(companion, () -> 32).bind(companion);
    }

    /** Collects what a command sends to its source, so a command test can read the player-facing text. */
    private static final class Chat implements CommandSource {
        private final List<Component> messages = new ArrayList<>();

        @Override
        public void sendSystemMessage(Component message) {
            messages.add(message);
        }

        @Override
        public boolean acceptsSuccess() {
            return true;
        }

        @Override
        public boolean acceptsFailure() {
            return true;
        }

        @Override
        public boolean shouldInformAdmins() {
            return true;
        }
    }

    private static int execute(Commands commands, CommandSourceStack source, String command) {
        try {
            return commands.getDispatcher().execute(commands.getDispatcher().parse(command, source));
        } catch (CommandSyntaxException e) {
            throw new AssertionError(e);
        }
    }

    private static boolean containsKey(Component component, String key) {
        if (component.getContents() instanceof TranslatableContents translatable) {
            if (translatable.getKey().equals(key)) {
                return true;
            }
            for (Object arg : translatable.getArgs()) {
                if (arg instanceof Component nested && containsKey(nested, key)) {
                    return true;
                }
            }
        }
        for (Component sibling : component.getSiblings()) {
            if (containsKey(sibling, key)) {
                return true;
            }
        }
        return false;
    }

    /** The {@code list.entry} message a place list sent for this name, with its rendered arguments. */
    private static Optional<TranslatableContents> entryFor(Chat chat, String name) {
        for (Component message : chat.messages) {
            if (message.getContents() instanceof TranslatableContents entry
                    && entry.getKey().equals("friendai.command.place.list.entry")
                    && entry.getArgs().length > 1
                    && name.equals(entry.getArgs()[1])) {
                return Optional.of(entry);
            }
        }
        return Optional.empty();
    }

    /**
     * A place is saved where the speaker stood. A speaker who left is refused rather than replaced by the
     * companion's feet, while explicit coordinates and {@code here:false} keep their documented meaning.
     */
    @GameTest(structure = GameTestArenas.ARENA_16)
    public void rememberPlaceDoesNotSubstituteTheCompanionForAGoneSpeaker(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        ServerPlayer guest = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 9, 2, 9);
        companion.setOwner(UUID.randomUUID());
        ToolExecutor tools = tools(companion);
        Caller gone = new Caller(guest.getUUID(), guest.getName().getString(), AccessLevel.OWNER);
        h.getLevel().getServer().getPlayerList().remove(guest);

        ToolResult refused = runAs(tools, "remember_place", "{\"name\":\"home\",\"kind\":\"house\"}", gone);
        h.assertTrue(
                refused.error() && refused.content().contains("not online"),
                "a gone speaker must not save the companion's own spot: " + refused.content());
        h.assertTrue(placeService(companion).book(companion).all().isEmpty(), "a refused remember must store nothing");

        ToolResult self = runAs(tools, "remember_place", "{\"name\":\"camp\",\"kind\":\"house\",\"here\":false}", gone);
        h.assertTrue(!self.error(), "here:false asks for the companion's spot: " + self.content());
        Place camp = placeService(companion).book(companion).all().get(0);
        BlockPos at = companion.blockPosition();
        h.assertValueEqual(camp.anchor(), new Pos(at.getX(), at.getY(), at.getZ()), "here:false anchor");

        ToolResult given =
                runAs(tools, "remember_place", "{\"name\":\"pit\",\"kind\":\"mine\",\"x\":3,\"y\":4,\"z\":5}", gone);
        h.assertTrue(!given.error(), "explicit coordinates do not need a speaker: " + given.content());
        Place pit = placeService(companion).book(companion).all().stream()
                .filter(place -> place.name().equals("pit"))
                .findFirst()
                .orElseThrow();
        h.assertValueEqual(pit.anchor(), new Pos(3, 4, 5), "explicit anchor");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void place_tests_access(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 3, 2, 3);
        companion.setOwner(owner.getUUID());
        ToolExecutor tools = tools(companion);
        Caller guest = new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.GUEST);
        Caller trusted = new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.TRUSTED);
        Caller ownerCaller = new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER);
        String remember = "{\"name\":\"home\",\"kind\":\"house\"}";

        ToolResult refused = runAs(tools, "remember_place", remember, guest);
        h.assertTrue(
                refused.error() && refused.content().contains("not available"),
                "a guest must not remember places: " + refused.content());

        ToolResult remembered = runAs(tools, "remember_place", remember, trusted);
        h.assertTrue(!remembered.error(), "a trusted speaker should remember: " + remembered.content());
        h.assertValueEqual(placeService(companion).book(companion).all().size(), 1, "places after remember");

        ToolResult trustedForget = runAs(tools, "forget_place", "{\"name\":\"home\"}", trusted);
        h.assertTrue(
                trustedForget.error() && trustedForget.content().contains("not available"),
                "a trusted speaker must not forget places: " + trustedForget.content());
        h.assertValueEqual(placeService(companion).book(companion).all().size(), 1, "places after refused forget");

        ToolResult forgotten = runAs(tools, "forget_place", "{\"name\":\"home\"}", ownerCaller);
        h.assertTrue(!forgotten.error(), "the owner should forget: " + forgotten.content());
        h.assertTrue(
                placeService(companion).book(companion).all().isEmpty(),
                "the place should be gone: "
                        + placeService(companion).book(companion).all());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void place_tests_command_add_list(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        Commands commands = h.getLevel().getServer().getCommands();

        commands.performPrefixedCommand(owner.createCommandSourceStack(), "friendai place add shack");
        List<Place> places = placeService(companion).book(companion).all();
        h.assertValueEqual(places.size(), 1, "places after add: " + places);
        Place shack = places.get(0);
        BlockPos anchor = owner.blockPosition();
        h.assertValueEqual(shack.name(), "shack", "name");
        h.assertValueEqual(shack.kind(), PlaceKind.HOUSE, "kind");
        h.assertValueEqual(shack.radius(), 8, "radius");
        h.assertValueEqual(shack.source(), PlaceSource.COMMAND, "source");
        h.assertValueEqual(shack.anchor(), new Pos(anchor.getX(), anchor.getY(), anchor.getZ()), "anchor");
        h.assertValueEqual(
                shack.dimension(), owner.level().dimension().identifier().toString(), "dimension");

        Chat chat = new Chat();
        CommandSourceStack source = owner.createCommandSourceStack().withSource(chat);
        int listed = execute(commands, source, "friendai place list");
        h.assertValueEqual(listed, 1, "list result");
        h.assertTrue(
                chat.messages.stream().anyMatch(m -> containsKey(m, "friendai.command.place.list.header")),
                "list header missing: " + chat.messages);
        h.assertTrue(
                chat.messages.stream().anyMatch(m -> containsKey(m, "friendai.command.place.list.entry")),
                "list entry missing: " + chat.messages);
        h.assertTrue(
                chat.messages.stream().anyMatch(m -> containsKey(m, "friendai.command.place.kind.house")),
                "list entry should carry the localized kind key: " + chat.messages);
        TranslatableContents shackRow = entryFor(chat, "shack").orElseThrow();
        h.assertValueEqual(shackRow.getArgs().length, 8, "list entry fields");
        h.assertValueEqual(((Number) shackRow.getArgs()[7]).intValue(), 0, "visits in the list entry");
        h.assertTrue(
                ((Component) shackRow.getArgs()[2]).getSiblings().isEmpty(),
                "a place without a label adds no label segment: " + shackRow.getArgs()[2]);

        // A labelled place renders the label inside the kind segment, so one row still fits in the chat line.
        Place lookout = placeService(companion)
                .book(companion)
                .remember(
                        new PlaceValues(
                                "lookout",
                                PlaceKind.LANDMARK,
                                "tower",
                                shack.dimension(),
                                new Pos(anchor.getX() + 3, anchor.getY(), anchor.getZ()),
                                8,
                                Set.of(),
                                PlaceSource.MANUAL,
                                owner.getUUID(),
                                ""),
                        companion.level().getGameTime());
        Chat labelled = new Chat();
        execute(commands, owner.createCommandSourceStack().withSource(labelled), "friendai place list");
        Component kindSegment =
                (Component) entryFor(labelled, "lookout").orElseThrow().getArgs()[2];
        h.assertTrue(
                kindSegment.getSiblings().stream().anyMatch(s -> s.getString().contains("tower")),
                "the kind segment should carry the label: " + kindSegment);
        placeService(companion).book(companion).remove(lookout.id());

        commands.performPrefixedCommand(owner.createCommandSourceStack(), "friendai place remove shack");
        h.assertTrue(
                placeService(companion).book(companion).all().isEmpty(),
                "the place should be gone: "
                        + placeService(companion).book(companion).all());

        // The sender is in the overworld while the same owner's book holds a nether place: remove must not
        // reach outside the sender's dimension, and must not mutate anything on the way to saying so.
        placeService(companion)
                .book(companion)
                .remember(
                        new PlaceValues(
                                "nether_home",
                                PlaceKind.PORTAL,
                                "",
                                "minecraft:the_nether",
                                new Pos(8, 64, 8),
                                8,
                                Set.of(),
                                PlaceSource.MANUAL,
                                owner.getUUID(),
                                ""),
                        companion.level().getGameTime());
        Chat split = new Chat();
        int removed = execute(
                commands, owner.createCommandSourceStack().withSource(split), "friendai place remove nether_home");
        h.assertValueEqual(removed, 0, "a place in another dimension must not be removed");
        h.assertTrue(
                split.messages.stream().anyMatch(m -> containsKey(m, "friendai.command.place.notfound")),
                "notfound missing: " + split.messages);
        List<Place> kept = placeService(companion).book(companion).all();
        h.assertValueEqual(kept.size(), 1, "the nether place must stay: " + kept);
        h.assertValueEqual(kept.get(0).dimension(), "minecraft:the_nether", "dimension after refused remove");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void place_tests_cross_dimension(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 3, 2, 3);
        companion.setOwner(owner.getUUID());
        ToolExecutor tools = tools(companion);
        Caller caller = new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.TRUSTED);

        placeService(companion)
                .book(companion)
                .remember(
                        new PlaceValues(
                                "home",
                                PlaceKind.PORTAL,
                                "",
                                "minecraft:the_nether",
                                new Pos(8, 64, 8),
                                8,
                                Set.of(),
                                PlaceSource.MANUAL,
                                owner.getUUID(),
                                ""),
                        companion.level().getGameTime());

        ToolResult cross = runAs(tools, "go_to_place", "{\"name\":\"home\"}", caller);
        h.assertTrue(cross.error(), "a cross-dimension place must be refused: " + cross.content());
        h.assertTrue(
                cross.content().contains("minecraft:the_nether"),
                "the error should name the dimension: " + cross.content());
        h.assertTrue(
                cross.content().contains("cannot cross dimensions"), "the error should say why: " + cross.content());
        h.assertTrue(
                companion.executionCoordinator().current().isEmpty(),
                "no task may start: "
                        + companion
                                .executionCoordinator()
                                .current()
                                .map(task -> task.describe())
                                .orElse("none"));

        ToolResult unknown = runAs(tools, "go_to_place", "{\"name\":\"nowhere\"}", caller);
        h.assertTrue(
                unknown.error() && unknown.content().equals("no place called nowhere; use find_place"),
                "an unknown name keeps the original message: " + unknown.content());
        h.assertTrue(companion.executionCoordinator().current().isEmpty(), "no task may start for an unknown name");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void place_tests_near_place_scopes_a_search(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 3);
        companion.setOwner(owner.getUUID());
        ToolExecutor tools = tools(companion);
        Caller caller = new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.TRUSTED);
        BlockPos anchor = h.absolutePos(new BlockPos(8, 2, 3));

        ToolResult remembered = runAs(
                tools,
                "remember_place",
                "{\"name\":\"mine\",\"kind\":\"mine\",\"x\":" + anchor.getX() + ",\"y\":" + anchor.getY() + ",\"z\":"
                        + anchor.getZ() + ",\"radius\":4}",
                caller);
        h.assertTrue(!remembered.error(), "remember failed: " + remembered.content());
        placeService(companion)
                .book(companion)
                .remember(
                        new PlaceValues(
                                "nethermine",
                                PlaceKind.MINE,
                                "",
                                "minecraft:the_nether",
                                new Pos(8, 64, 8),
                                4,
                                Set.of(),
                                PlaceSource.MANUAL,
                                owner.getUUID(),
                                ""),
                        companion.level().getGameTime());

        ToolResult unknown = runAs(
                tools, "mine_blocks", "{\"block\":\"minecraft:stone\",\"count\":1,\"near\":\"place:nowhere\"}", caller);
        h.assertTrue(
                unknown.error() && unknown.content().contains("no place called nowhere"),
                "an unknown place keeps the original message: " + unknown.content());
        h.assertTrue(
                companion.executionCoordinator().current().isEmpty(),
                "no task may start for an unknown place: " + current(companion));

        ToolResult cross = runAs(
                tools,
                "mine_blocks",
                "{\"block\":\"minecraft:stone\",\"count\":1,\"near\":\"place:nethermine\"}",
                caller);
        h.assertTrue(
                cross.error() && cross.content().contains("minecraft:the_nether"),
                "a cross-dimension place should name its dimension: " + cross.content());
        h.assertTrue(
                cross.content().contains("cannot cross dimensions"),
                "a cross-dimension place should say why: " + cross.content());
        h.assertTrue(
                companion.executionCoordinator().current().isEmpty(),
                "no task may start across dimensions: " + current(companion));

        ToolResult scoped = runAs(
                tools, "mine_blocks", "{\"block\":\"minecraft:stone\",\"count\":1,\"near\":\"Place:mine\"}", caller);
        h.assertTrue(!scoped.error(), "mining near a place failed: " + scoped.content());
        String described = current(companion);
        h.assertTrue(
                companion
                        .executionCoordinator()
                        .current()
                        .map(task -> task.type().equals("mine_blocks"))
                        .orElse(false),
                "the mine_blocks task should be current: " + described);
        String where = anchor.getX() + " " + anchor.getY() + " " + anchor.getZ();
        h.assertTrue(
                described.contains(where),
                "the task should search around the place anchor " + where + ": " + described);
        h.succeed();
    }

    private static String current(CompanionEntity companion) {
        return companion
                .executionCoordinator()
                .current()
                .map(task -> task.describe())
                .orElse("none");
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void place_tests_remember_and_go(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 12, 2, 2);
        companion.setOwner(owner.getUUID());
        Result result = new Result();
        companion.executionCoordinator().setEventSink(result);
        ToolExecutor tools = tools(companion);
        Caller caller = new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.TRUSTED);

        ToolResult remembered =
                runAs(tools, "remember_place", "{\"name\":\"home\",\"kind\":\"house\",\"radius\":8}", caller);
        h.assertTrue(!remembered.error(), "remember failed: " + remembered.content());
        List<Place> places = placeService(companion).book(companion).all();
        h.assertValueEqual(places.size(), 1, "places after remember");
        Place place = places.get(0);
        h.assertValueEqual(place.name(), "home", "stored name");
        h.assertValueEqual(place.anchor().x(), owner.blockPosition().getX(), "anchor x follows the speaker");
        h.assertValueEqual(place.anchor().z(), owner.blockPosition().getZ(), "anchor z follows the speaker");

        ToolResult go = runAs(tools, "go_to_place", "{\"name\":\"home\"}", caller);
        h.assertTrue(!go.error(), "go failed: " + go.content());
        h.assertTrue(
                companion
                        .executionCoordinator()
                        .current()
                        .map(task -> task.type().equals("go_to_place")
                                && task.describe().equals("walking to home"))
                        .orElse(false),
                "the go_to_place task should be current");

        double successRadius = Math.max(2, Math.min(place.radius(), 8));
        h.succeedWhen(() -> {
            companion.executionCoordinator().tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + " " + result.summary);
            Place visited =
                    placeService(companion).book(companion).byId(place.id()).orElseThrow();
            h.assertValueEqual(visited.visits(), 1, "visits");
            double horizontal = Math.hypot(
                    companion.getX() - (visited.anchor().x() + 0.5),
                    companion.getZ() - (visited.anchor().z() + 0.5));
            h.assertTrue(
                    horizontal <= successRadius, "arrived " + horizontal + " blocks away, allowed " + successRadius);
        });
    }

    /** A 3x3 wheat plot around (5, 2, 5) whose crops are ready for the first pass. */
    private static void wheatPlot(GameTestHelper h) {
        for (int x = 4; x <= 6; x++) {
            for (int z = 4; z <= 6; z++) {
                if (x == 5 && z == 5) {
                    h.setBlock(x, 1, z, Blocks.WATER);
                    continue;
                }
                h.setBlock(x, 1, z, Blocks.FARMLAND);
                h.setBlock(x, 2, z, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7));
            }
        }
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void place_tests_farm_registers(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        wheatPlot(h);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 3);
        companion.setOwner(owner.getUUID());
        companion.inventory().addItem(new ItemStack(Items.WHEAT_SEEDS, 8));
        Result result = new Result();
        result.companion = companion;
        companion.executionCoordinator().setEventSink(result);
        BlockPos plot = h.absolutePos(new BlockPos(5, 2, 5));
        companion.executionCoordinator().start(new FarmTask(plot, 4, Items.WHEAT_SEEDS, false), "farm");

        int[] phase = {0};
        long[] created = {0};
        h.succeedWhen(() -> {
            companion.executionCoordinator().tick();
            h.assertTrue(
                    result.status == TaskStatus.SUCCESS,
                    (phase[0] == 0 ? "the first" : "the second") + " farm pass should finish: " + result.status + " "
                            + result.summary);
            List<Place> places = placeService(companion).book(companion).all();
            h.assertValueEqual(places.size(), 1, "places after pass " + (phase[0] + 1) + ": " + places);
            Place farm = places.get(0);
            h.assertValueEqual(farm.kind(), PlaceKind.FARM, "kind");
            h.assertValueEqual(farm.label(), "wheat", "label");
            h.assertValueEqual(farm.source(), PlaceSource.FARM, "source");
            h.assertValueEqual(farm.radius(), 4, "radius");
            h.assertValueEqual(farm.anchor(), new Pos(plot.getX(), plot.getY(), plot.getZ()), "anchor");
            if (phase[0] == 0) {
                // Ripen the replanted crop and work the very same plot again: the place must be refreshed, not
                // recorded twice. Nothing below is asserted until that second pass has finished.
                created[0] = farm.createdTick();
                phase[0] = 1;
                wheatPlot(h);
                result.status = null;
                result.summary = "";
                companion.executionCoordinator().start(new FarmTask(plot, 4, Items.WHEAT_SEEDS, false), "farm");
                h.assertTrue(false, "waiting for the second farm pass to finish");
            }
            h.assertValueEqual(farm.createdTick(), created[0], "a refresh keeps createdTick");
            h.assertTrue(
                    farm.updatedTick() > created[0],
                    "a refresh stamps updatedTick " + farm.updatedTick() + " after " + created[0]);
        });
    }

    /** A watch over one owner whose notices land in {@code notices}, reading {@code settings} on every look. */
    private static OwnerLandmarkWatch landmarks(
            CompanionEntity companion, ServerConfig.PlacesSection settings, List<String> notices) {
        return new OwnerLandmarkWatch(placeService(companion), settings::landmarks, (owner, text) -> notices.add(text));
    }

    /** Puts a bed at the test-relative spot and lets the game make it the owner's respawn point. */
    private static BlockPos sleepIn(GameTestHelper h, ServerPlayer owner, int x, int z, float facing) {
        BlockPos bed = h.absolutePos(new BlockPos(x, 2, z));
        h.getLevel().setBlockAndUpdate(bed, Blocks.BED.red().defaultBlockState());
        owner.setRespawnPosition(
                new ServerPlayer.RespawnConfig(
                        LevelData.RespawnData.of(h.getLevel().dimension(), bed, facing, 0F), false),
                false);
        return bed;
    }

    private static String overworld(GameTestHelper h) {
        return h.getLevel().dimension().identifier().toString();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void homeFollowsTheBedThatSetsTheRespawnPoint(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2.5, 2, 2.5);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 7);
        companion.setOwner(owner.getUUID());
        List<String> notices = new ArrayList<>();
        OwnerLandmarkWatch watch = landmarks(companion, new ServerConfig.PlacesSection(), notices);
        PlaceService places = placeService(companion);
        String dimension = overworld(h);

        watch.observe(owner, companion);
        h.assertTrue(places.find(companion, "home", dimension) == null, "no home before a bed");

        BlockPos first = sleepIn(h, owner, 4, 4, 0F);
        watch.observe(owner, companion);
        Place home = places.find(companion, "home", dimension);
        h.assertTrue(
                home != null && home.anchor().equals(new Pos(first.getX(), first.getY(), first.getZ())),
                "home is the bed: " + home);
        h.assertTrue(notices.size() == 1 && notices.getFirst().contains("'home'"), "one notice: " + notices);

        sleepIn(h, owner, 4, 4, 90F);
        watch.observe(owner, companion);
        h.assertTrue(notices.size() == 1, "the same bed again is not news: " + notices);

        BlockPos second = sleepIn(h, owner, 9, 9, 0F);
        watch.observe(owner, companion);
        Place moved = places.find(companion, "home", dimension);
        h.assertTrue(moved.id() == home.id(), "the same home moved: " + moved);
        h.assertTrue(moved.anchor().equals(new Pos(second.getX(), second.getY(), second.getZ())), "moved: " + moved);
        h.assertTrue(notices.size() == 2 && notices.get(1).contains("new bed"), "a move is told once: " + notices);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void anOldBedOnlyFillsInAMissingHome(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2.5, 2, 2.5);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 7);
        companion.setOwner(owner.getUUID());
        PlaceService places = placeService(companion);
        String dimension = overworld(h);
        BlockPos told = h.absolutePos(new BlockPos(10, 2, 10));
        places.rememberAsOwner(
                companion,
                new PlaceValues(
                        "home",
                        PlaceKind.HOUSE,
                        "",
                        dimension,
                        new Pos(told.getX(), told.getY(), told.getZ()),
                        8,
                        Set.of(),
                        PlaceSource.MANUAL,
                        owner.getUUID(),
                        ""),
                1);
        sleepIn(h, owner, 4, 4, 0F);
        List<String> notices = new ArrayList<>();
        ServerConfig.PlacesSection settings = new ServerConfig.PlacesSection();
        settings.rememberHome = false;
        OwnerLandmarkWatch watch = landmarks(companion, settings, notices);

        watch.observe(owner, companion);
        settings.rememberHome = true;
        watch.observe(owner, companion);

        Place home = places.find(companion, "home", dimension);
        h.assertTrue(home.anchor().equals(new Pos(told.getX(), told.getY(), told.getZ())), "kept: " + home);
        h.assertTrue(notices.isEmpty(), "nothing to tell: " + notices);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void aVillageIsRememberedAndToldOnce(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2.5, 2, 2.5);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 7);
        companion.setOwner(owner.getUUID());
        List<String> notices = new ArrayList<>();
        OwnerLandmarkWatch watch = landmarks(companion, new ServerConfig.PlacesSection(), notices);
        String dimension = overworld(h);

        watch.rememberVillage(owner, companion, dimension, new Pos(500, 64, 500), 40);
        // Walking another street of it: the generator gave its pieces another box centre.
        watch.rememberVillage(owner, companion, dimension, new Pos(540, 66, 470), 40);

        List<Place> villages = placeService(companion).all(companion).stream()
                .filter(place -> place.kind() == PlaceKind.TRADE)
                .toList();
        h.assertTrue(villages.size() == 1 && villages.getFirst().name().equals("village"), "one village: " + villages);
        h.assertTrue(notices.size() == 1 && notices.getFirst().contains("'village'"), "told once: " + notices);
        h.succeed();
    }

    /** A manual home seen beside an old bed: the same bed used again with another facing is not a new home. */
    @GameTest(structure = GameTestArenas.ARENA_16)
    public void aManualHomeSurvivesTheOldBedUsedAgainWithAnotherFacing(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2.5, 2, 2.5);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 7);
        companion.setOwner(owner.getUUID());
        PlaceService places = placeService(companion);
        String dimension = overworld(h);
        BlockPos told = h.absolutePos(new BlockPos(10, 2, 10));
        places.rememberAsOwner(companion, manual("home", dimension, told, owner), 1);
        List<String> notices = new ArrayList<>();
        OwnerLandmarkWatch watch = landmarks(companion, new ServerConfig.PlacesSection(), notices);

        sleepIn(h, owner, 4, 4, 0F);
        // The first look after a start: an old bed only fills in a missing home.
        watch.observe(owner, companion);
        sleepIn(h, owner, 4, 4, 90F);
        watch.observe(owner, companion);

        Place home = places.find(companion, "home", dimension);
        h.assertTrue(home.anchor().equals(pos(told)), "the home the child placed stays: " + home);
        h.assertTrue(notices.isEmpty(), "nothing moved, nothing to tell: " + notices);
        h.succeed();
    }

    /**
     * An owner who turned automatic places off before home and villages existed: after the real upgrade from schema
     * 26 the old switch still keeps the bed and the village out of the book.
     */
    @GameTest(structure = GameTestArenas.ARENA_16)
    public void automaticPlacesTurnedOffBeforeTheUpgradeKeepHomeAndVillagesOut(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2.5, 2, 2.5);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 7);
        companion.setOwner(owner.getUUID());
        ServerConfig migrated = migratedFromSchema26("{\"version\":26,\"places\":{\"autoRemember\":false}}");
        h.assertFalse(migrated.places.autoRemember, "the owner's choice survives the upgrade");
        List<String> notices = new ArrayList<>();
        OwnerLandmarkWatch watch = landmarks(companion, migrated.places, notices);
        BlockPos corner = h.absolutePos(new BlockPos(0, 1, 0));
        Runnable undo = fakeVillage(
                h.getLevel(),
                owner.blockPosition(),
                new BoundingBox(
                        corner.getX(),
                        corner.getY(),
                        corner.getZ(),
                        corner.getX() + 6,
                        corner.getY() + 6,
                        corner.getZ() + 6));
        try {
            sleepIn(h, owner, 4, 4, 0F);
            watch.observe(owner, companion);
            watch.observe(owner, companion);
        } finally {
            undo.run();
        }

        h.assertTrue(
                placeService(companion).book(companion).all().isEmpty(),
                "no automatic home or village: "
                        + placeService(companion).book(companion).all());
        h.assertTrue(notices.isEmpty(), "nothing to tell: " + notices);
        h.succeed();
    }

    /**
     * Freeing a slot can retry a previously refused village. Leaving and coming back clears a completed visit too.
     */
    @GameTest(structure = GameTestArenas.ARENA_16)
    public void aVillageCanBeRememberedAfterAFullBookOrAnotherVisit(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2.5, 2, 2.5);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 7);
        companion.setOwner(owner.getUUID());
        // The owner's real book behind a one-place limit, so the server's shared settings stay untouched.
        PlaceService places = new PlaceService(
                GameTestSupport.runtime(h).places()::book, () -> new PlaceSettings(true, true, 1, 16, 6, 1_200));
        String dimension = overworld(h);
        Place camp = places.rememberAsOwner(
                companion, manual("camp", dimension, h.absolutePos(new BlockPos(10, 2, 10)), owner), 1);
        List<String> notices = new ArrayList<>();
        OwnerLandmarkWatch watch = new OwnerLandmarkWatch(
                places, new ServerConfig.PlacesSection()::landmarks, (id, text) -> notices.add(text));
        BlockPos corner = h.absolutePos(new BlockPos(0, 1, 0));
        Runnable undo = fakeVillage(
                h.getLevel(),
                owner.blockPosition(),
                new BoundingBox(
                        corner.getX(),
                        corner.getY(),
                        corner.getZ(),
                        corner.getX() + 6,
                        corner.getY() + 6,
                        corner.getZ() + 6));
        try {
            watch.observe(owner, companion);
            h.assertTrue(villages(places, companion).isEmpty(), "a full book refuses the village");

            places.forget(places.book(companion), camp.id());
            watch.observe(owner, companion);
            List<Place> firstVisit = villages(places, companion);
            h.assertValueEqual(firstVisit.size(), 1, "freeing a slot while still here lets the village be recorded");
            h.assertValueEqual(notices.size(), 1, "the first successful recording is announced");
            places.forget(places.book(companion), firstVisit.getFirst().id());

            Vec3 away = h.absoluteVec(new Vec3(10.5, 2, 10.5));
            owner.teleportTo(away.x, away.y, away.z);
            watch.observe(owner, companion);
            h.assertTrue(villages(places, companion).isEmpty(), "the owner has left the village's pieces");
            Vec3 back = h.absoluteVec(new Vec3(2.5, 2, 2.5));
            owner.teleportTo(back.x, back.y, back.z);
            watch.observe(owner, companion);
        } finally {
            undo.run();
        }

        List<Place> villages = villages(places, companion);
        h.assertTrue(villages.size() == 1, "the next visit remembers the village: " + villages);
        h.assertTrue(
                notices.size() == 2 && notices.getLast().contains("'village'"),
                "told again on the next visit: " + notices);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void villageVisitsDistinguishDimensionAndStartChunk(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerLevel overworld = h.getLevel();
        ServerLevel nether = overworld.getServer().getLevel(Level.NETHER);
        var online = GameTestSupport.onlinePlayer(h, "village-visit", 2.5, 2, 2.5, true);
        ServerPlayer owner = online.player();
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 7);
        companion.setOwner(owner.getUUID());
        var settings = new ServerConfig.PlacesSection();
        List<String> notices = new ArrayList<>();
        OwnerLandmarkWatch watch = landmarks(companion, settings, notices);
        try {
            BlockPos here = owner.blockPosition();
            visitVillage(watch, owner, companion, overworld, here);
            h.assertValueEqual(notices.size(), 1, "the village in the Overworld is recorded");

            BlockPos inNether = new BlockPos(here.getX(), 80, here.getZ());
            visitVillage(watch, owner, companion, nether, inNether);
            h.assertValueEqual(notices.size(), 2, "the same start coordinates in the Nether are a separate village");

            BlockPos farther = inNether.offset(settings.villageRadius + 16, 0, 0);
            visitVillage(watch, owner, companion, nether, farther);
            h.assertValueEqual(notices.size(), 3, "another start in the same dimension is a separate village");
        } finally {
            overworld.getServer().getPlayerList().remove(owner);
        }
        h.succeed();
    }

    private static void visitVillage(
            OwnerLandmarkWatch watch, ServerPlayer owner, CompanionEntity companion, ServerLevel level, BlockPos at) {
        Runnable undo = fakeVillage(level, at, BoundingBox.fromCorners(at.offset(-3, -1, -3), at.offset(3, 1, 3)));
        try {
            owner.teleportTo(level, at.getX() + 0.5, at.getY(), at.getZ() + 0.5, Set.of(), 0, 0, false);
            watch.observe(owner, companion);
        } finally {
            undo.run();
        }
    }

    /**
     * With a low view distance the chunk a village starts in can be unloaded while the owner stands in one of its
     * streets. The look skips that village instead of loading the start chunk every second.
     */
    @GameTest(structure = GameTestArenas.ARENA_16)
    public void aVillageLookNeverLoadsTheChunkTheVillageStartsIn(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2.5, 2, 2.5);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 7);
        companion.setOwner(owner.getUUID());
        List<String> notices = new ArrayList<>();
        OwnerLandmarkWatch watch = landmarks(companion, new ServerConfig.PlacesSection(), notices);
        ServerLevel level = h.getLevel();
        ChunkPos start = new ChunkPos(-40_000, 40_000);
        h.assertTrue(structureStarts(level, start) == null, "fixture: the start chunk must not be ready");
        LevelChunk here = level.getChunkAt(owner.blockPosition());
        Map<Structure, LongSet> references = copyReferences(here);
        here.addReferenceForStructure(plainsVillage(level), start.pack());
        try {
            watch.observe(owner, companion);
            h.assertTrue(structureStarts(level, start) == null, "the look loaded the village's start chunk");
        } finally {
            here.setAllReferences(references);
        }

        h.assertTrue(villages(placeService(companion), companion).isEmpty(), "an unread village is not remembered");
        h.assertTrue(notices.isEmpty(), "nothing to tell: " + notices);
        h.succeed();
    }

    private static PlaceValues manual(String name, String dimension, BlockPos at, ServerPlayer owner) {
        return new PlaceValues(
                name, PlaceKind.HOUSE, "", dimension, pos(at), 8, Set.of(), PlaceSource.MANUAL, owner.getUUID(), "");
    }

    private static Pos pos(BlockPos block) {
        return new Pos(block.getX(), block.getY(), block.getZ());
    }

    private static List<Place> villages(PlaceService places, CompanionEntity companion) {
        return places.all(companion).stream()
                .filter(place -> place.kind() == PlaceKind.TRADE)
                .toList();
    }

    /** Loads a schema-26 server file through the production store, in a temporary folder removed afterwards. */
    private static ServerConfig migratedFromSchema26(String json) {
        try {
            Path folder = Files.createTempDirectory("friendai-schema26");
            try {
                Path file = folder.resolve("friendai-server.json");
                Files.writeString(file, json);
                return ConfigStores.server(file).load();
            } finally {
                try (var files = Files.walk(folder)) {
                    for (Path path :
                            files.sorted(java.util.Comparator.reverseOrder()).toList()) {
                        Files.delete(path);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Structure plainsVillage(ServerLevel level) {
        return level.registryAccess()
                .lookupOrThrow(Registries.STRUCTURE)
                .getValueOrThrow(BuiltinStructures.VILLAGE_PLAINS);
    }

    /** The chunk status a vanilla structure lookup requests, queried without loading it. */
    private static ChunkAccess structureStarts(ServerLevel level, ChunkPos chunk) {
        return level.getChunkSource().getChunk(chunk.x(), chunk.z(), ChunkStatus.STRUCTURE_STARTS, false);
    }

    private static Map<Structure, LongSet> copyReferences(LevelChunk chunk) {
        Map<Structure, LongSet> copy = new HashMap<>();
        chunk.getAllReferences().forEach((structure, set) -> copy.put(structure, new LongOpenHashSet(set)));
        return copy;
    }

    /**
     * A plains village started in the chunk at {@code at}, with one piece covering {@code box}, so the watch's real
     * structure lookup finds the owner inside it without generating a village. Returns how to take it away again.
     */
    private static Runnable fakeVillage(ServerLevel level, BlockPos at, BoundingBox box) {
        Structure village = plainsVillage(level);
        LevelChunk chunk = level.getChunkAt(at);
        Map<Structure, StructureStart> starts = new HashMap<>(chunk.getAllStarts());
        Map<Structure, LongSet> references = copyReferences(chunk);
        StructurePiece piece = new StructurePiece(StructurePieceType.JIGSAW, 0, box) {
            @Override
            protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {}

            @Override
            public void postProcess(
                    WorldGenLevel world,
                    StructureManager structures,
                    ChunkGenerator generator,
                    RandomSource random,
                    BoundingBox chunkBox,
                    ChunkPos chunkPos,
                    BlockPos origin) {}
        };
        chunk.setStartForStructure(
                village, new StructureStart(village, chunk.getPos(), 0, new PiecesContainer(List.of(piece))));
        chunk.addReferenceForStructure(village, chunk.getPos().pack());
        return () -> {
            chunk.setAllStarts(starts);
            chunk.setAllReferences(references);
        };
    }
}
