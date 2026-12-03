package dev.friendai.test;

import dev.friendai.agent.perception.OwnerFocus;
import dev.friendai.agent.perception.OwnerFocus.Visibility;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.server.agent.perception.OwnerFocusBuilder;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/** What the companion reads of the speaker's position and view. Each test owns its platform and players. */
public class OwnerViewTests {
    /** Yaw that makes a player look toward +X (east). */
    private static final float EAST = -90F;

    /** An owner on a platform at (2.5, 2, 2.5) looking east, and a companion 5 blocks south of them. */
    private static CompanionEntity companionFor(GameTestHelper h, ServerPlayer owner) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 7);
        companion.setOwner(owner.getUUID());
        return companion;
    }

    private static ServerPlayer lookingEast(GameTestHelper h, double x, double y, double z) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, x, y, z);
        player.setYRot(EAST);
        player.setYHeadRot(EAST);
        player.setXRot(0F);
        player.setOnGround(true);
        return player;
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void viewSeesTargetBlock(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        h.setBlock(8, 3, 2, Blocks.OAK_LOG);
        ServerPlayer owner = lookingEast(h, 2.5, 2, 2.5);
        CompanionEntity companion = companionFor(h, owner);
        OwnerFocus focus = OwnerFocusBuilder.of(companion, owner.getUUID());
        h.assertTrue(focus.visibility() == Visibility.VISIBLE, "expected VISIBLE: " + focus);
        h.assertTrue(focus.label().equals("Your owner " + owner.getName().getString()), "label: " + focus.label());
        h.assertTrue(focus.lookingAt().startsWith("block oak_log at "), "lookingAt: " + focus.lookingAt());
        h.assertTrue(focus.gear().holding().equals("nothing"), "holding: " + focus.gear());
        h.assertTrue(focus.distance() > 4.5 && focus.distance() < 5.5, "distance: " + focus.distance());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void viewHoldingIsTheMainHandItem(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = lookingEast(h, 2.5, 2, 2.5);
        owner.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_PICKAXE));
        CompanionEntity companion = companionFor(h, owner);
        OwnerFocus focus = OwnerFocusBuilder.of(companion, owner.getUUID());
        h.assertTrue("diamond_pickaxe".equals(focus.gear().holding()), "holding: " + focus);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void viewNamesTheOffhandAndTheWornArmor(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = lookingEast(h, 2.5, 2, 2.5);
        owner.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
        owner.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
        owner.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
        owner.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.IRON_BOOTS));
        CompanionEntity companion = companionFor(h, owner);
        OwnerFocus focus = OwnerFocusBuilder.of(companion, owner.getUUID());
        h.assertTrue(
                focus.toPromptText().contains("\n  holding: nothing in the main hand, offhand shield\n"),
                focus.toPromptText());
        h.assertTrue(
                focus.toPromptText()
                        .contains("\n  wearing: head iron_helmet, chest iron_chestplate, feet iron_boots\n"),
                focus.toPromptText());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void viewSaysNothingWornAndNothingHeldForABareOwner(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = lookingEast(h, 2.5, 2, 2.5);
        CompanionEntity companion = companionFor(h, owner);
        OwnerFocus focus = OwnerFocusBuilder.of(companion, owner.getUUID());
        h.assertTrue(focus.toPromptText().contains("\n  holding: nothing\n"), focus.toPromptText());
        h.assertTrue(focus.toPromptText().contains("\n  wearing: nothing\n"), focus.toPromptText());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void viewNamesAStackWithItsCount(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = lookingEast(h, 2.5, 2, 2.5);
        owner.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new ItemStack(Items.TORCH, 5));
        CompanionEntity companion = companionFor(h, owner);
        OwnerFocus focus = OwnerFocusBuilder.of(companion, owner.getUUID());
        h.assertTrue(focus.toPromptText().contains("\n  holding: torch x5\n"), focus.toPromptText());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void playerViewToolReportsTarget(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        h.setBlock(8, 3, 2, Blocks.OAK_LOG);
        ServerPlayer owner = lookingEast(h, 2.5, 2, 2.5);
        CompanionEntity companion = companionFor(h, owner);
        var tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);
        var call = new dev.friendai.agent.llm.model.ToolCall(
                "1", "player_view", new com.google.gson.JsonObject(), "{}", null);
        var result = tools.execute(
                call,
                new dev.friendai.execution.tool.Caller(
                        owner.getUUID(), "owner", dev.friendai.execution.tool.AccessLevel.OWNER));
        h.assertTrue(!result.error(), "error: " + result.content());
        h.assertTrue(result.content().contains("looking at: block oak_log at"), "content: " + result.content());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void viewSeesEntityInFrontOfBlock(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        h.setBlock(10, 3, 2, Blocks.OAK_LOG);
        var stand = h.spawn(EntityTypes.ARMOR_STAND, 6, 2, 2);
        var standPos = h.absoluteVec(new net.minecraft.world.phys.Vec3(6.5, 2, 2.5));
        stand.setPos(standPos.x, standPos.y, standPos.z);
        ServerPlayer owner = lookingEast(h, 2.5, 2, 2.5);
        CompanionEntity companion = companionFor(h, owner);
        OwnerFocus focus = OwnerFocusBuilder.of(companion, owner.getUUID());
        h.assertTrue(focus.lookingAt().startsWith("entity armor_stand at "), "lookingAt: " + focus.lookingAt());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void viewStandingOn(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = lookingEast(h, 2.5, 2, 2.5);
        CompanionEntity companion = companionFor(h, owner);
        OwnerFocus ground = OwnerFocusBuilder.of(companion, owner.getUUID());
        h.assertTrue(ground.standingOn().startsWith("stone at "), "on the ground: " + ground.standingOn());

        var air = h.absoluteVec(new net.minecraft.world.phys.Vec3(2.5, 4, 2.5));
        owner.teleportTo(air.x, air.y, air.z);
        owner.setOnGround(false);
        OwnerFocus jumping = OwnerFocusBuilder.of(companion, owner.getUUID());
        h.assertTrue(
                jumping.standingOn().startsWith("in the air above stone at ")
                        && jumping.standingOn().endsWith("(3 blocks below)"),
                "in the air: " + jumping.standingOn());

        var low = h.absoluteVec(new net.minecraft.world.phys.Vec3(2.5, 2.5, 2.5));
        owner.teleportTo(low.x, low.y, low.z);
        owner.setOnGround(false);
        OwnerFocus hopping = OwnerFocusBuilder.of(companion, owner.getUUID());
        h.assertTrue(hopping.standingOn().endsWith("(1 block below)"), "one block: " + hopping.standingOn());
        h.succeed();
    }

    @GameTest
    public void viewStandingInTheAirOverNothing(GameTestHelper h) {
        ServerPlayer owner = lookingEast(h, 2.5, 30, 2.5);
        owner.setOnGround(false);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 30, 7);
        companion.setOwner(owner.getUUID());
        OwnerFocus focus = OwnerFocusBuilder.of(companion, owner.getUUID());
        h.assertTrue(
                focus.visibility() == Visibility.VISIBLE
                        && focus.standingOn().equals("in the air (nothing within 16 blocks below)"),
                "focus: " + focus);
        h.succeed();
    }

    @GameTest
    public void viewLookingAtSkyIsNothing(GameTestHelper h) {
        // High above the test box, whose ceiling would otherwise be the first thing hit.
        ServerPlayer owner = lookingEast(h, 2.5, 30, 2.5);
        owner.setOnGround(false);
        owner.setXRot(-90F);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 30, 7);
        companion.setOwner(owner.getUUID());
        OwnerFocus focus = OwnerFocusBuilder.of(companion, owner.getUUID());
        h.assertTrue(focus.visibility() == Visibility.VISIBLE, "expected VISIBLE: " + focus);
        h.assertTrue("nothing within 64 blocks".equals(focus.lookingAt()), "lookingAt: " + focus.lookingAt());
        h.assertTrue(!focus.toPromptText().contains("null"), "prompt text: " + focus.toPromptText());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void viewBlockedByWallIsOutOfSight(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        for (int x = 0; x <= 6; x++) {
            for (int y = 2; y <= 6; y++) {
                h.setBlock(x, y, 5, Blocks.STONE);
            }
        }
        ServerPlayer owner = lookingEast(h, 2.5, 2, 2.5);
        CompanionEntity companion = companionFor(h, owner);
        OwnerFocus focus = OwnerFocusBuilder.of(companion, owner.getUUID());
        h.assertTrue(focus.visibility() == Visibility.OUT_OF_SIGHT, "expected OUT_OF_SIGHT: " + focus);
        h.assertTrue(focus.lookingAt() == null, "no look data behind a wall: " + focus);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void viewTooFarIsOutOfSight(GameTestHelper h) {
        // High in clear air, so only the distance can hide the player.
        ServerPlayer owner = lookingEast(h, 2.5, 30, 2.5);
        owner.setOnGround(false);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 70, 2);
        companion.setOwner(owner.getUUID());
        OwnerFocus focus = OwnerFocusBuilder.of(companion, owner.getUUID());
        h.assertTrue(focus.visibility() == Visibility.OUT_OF_SIGHT, "expected OUT_OF_SIGHT: " + focus);
        h.assertTrue(focus.distance() > OwnerFocusBuilder.VIEW_RANGE, "distance: " + focus.distance());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void viewNoPlayerIsOffline(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(UUID.randomUUID());
        OwnerFocus focus = OwnerFocusBuilder.of(companion, null);
        h.assertTrue(focus.visibility() == Visibility.OFFLINE, "expected OFFLINE: " + focus);
        h.assertTrue(focus.label().equals("Your owner"), "label: " + focus.label());
        OwnerFocus unknownSpeaker = OwnerFocusBuilder.of(companion, UUID.randomUUID());
        h.assertTrue(unknownSpeaker.visibility() == Visibility.OFFLINE, "expected OFFLINE: " + unknownSpeaker);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void viewReportsHealthFoodAndArmor(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = lookingEast(h, 2.5, 2, 2.5);
        owner.setHealth(14f);
        owner.getFoodData().setFoodLevel(17);
        CompanionEntity companion = companionFor(h, owner);
        OwnerFocus focus = OwnerFocusBuilder.of(companion, owner.getUUID());
        h.assertTrue(focus.health() == 14f, "health: " + focus.health());
        h.assertTrue(focus.food() == 17, "food: " + focus.food());
        h.assertTrue(focus.toPromptText().contains("health: 14/20, food 17/20, armor "), focus.toPromptText());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void viewReportsFacing(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = lookingEast(h, 2.5, 2, 2.5);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 6, 2, 2);
        companion.setOwner(owner.getUUID());
        companion.setYRot(90F); // face west, toward the owner
        OwnerFocus focus = OwnerFocusBuilder.of(companion, owner.getUUID());
        h.assertTrue(focus.facing().equals("looking at you"), "facing: " + focus.facing());
        h.assertTrue(focus.relative().equals("ahead"), "relative: " + focus.relative());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void viewBlockSaysWhichToolIsNeeded(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        h.setBlock(8, 3, 2, Blocks.IRON_ORE);
        ServerPlayer owner = lookingEast(h, 2.5, 2, 2.5);
        CompanionEntity companion = companionFor(h, owner);
        OwnerFocus withoutTool = OwnerFocusBuilder.of(companion, owner.getUUID());
        h.assertTrue(withoutTool.lookingAt().contains("needs a proper tool (you have none)"), withoutTool.lookingAt());

        companion.inventory().addItem(new ItemStack(Items.IRON_PICKAXE));
        OwnerFocus withTool = OwnerFocusBuilder.of(companion, owner.getUUID());
        h.assertTrue(withTool.lookingAt().contains("you have iron_pickaxe"), withTool.lookingAt());
        h.succeed();
    }

    /**
     * The owner's own view carries their backpack, summed per item, and the beginner steps they reached, so a guide
     * turn can tell where they are on the route. A guest's view never shows a backpack.
     */
    @GameTest(structure = GameTestArenas.ARENA_16)
    public void theOwnersViewCarriesBackpackAndProgressButAGuestsDoesNot(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "progress", 2.5, 2, 2.5, true).player();
        ServerPlayer guest = lookingEast(h, 8.5, 2, 8.5);
        owner.getInventory().setItem(9, new ItemStack(Items.OAK_LOG, 4));
        owner.getInventory().setItem(10, new ItemStack(Items.COBBLESTONE, 2));
        owner.getInventory().setItem(11, new ItemStack(Items.OAK_LOG, 3));
        guest.getInventory().setItem(9, new ItemStack(Items.DIAMOND, 5));
        owner.awardStat(Stats.ITEM_PICKED_UP.get(Items.OAK_LOG), 7);
        var root = h.getLevel().getServer().getAdvancements().get(Identifier.withDefaultNamespace("story/root"));
        h.assertTrue(root != null, "the vanilla root advancement must exist");
        for (String criterion : root.value().criteria().keySet()) {
            owner.getAdvancements().award(root, criterion);
        }
        CompanionEntity companion = companionFor(h, owner);

        String ownerText = OwnerFocusBuilder.of(companion, owner.getUUID()).toPromptText();
        h.assertTrue(ownerText.contains("\n  backpack: oak_log 7, cobblestone 2\n"), ownerText);
        h.assertTrue(
                ownerText.endsWith(
                        "\n  progress: done wood, crafting table; not yet wooden pickaxe, stone, stone pickaxe"),
                ownerText);
        String guestText = OwnerFocusBuilder.of(companion, guest.getUUID()).toPromptText();
        h.assertFalse(guestText.contains("backpack:"), "a guest's backpack stays private: " + guestText);
        h.assertFalse(guestText.contains("progress:"), "a guest has no coaching progress: " + guestText);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void guestViewIsTheGuest(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = lookingEast(h, 8.5, 2, 8.5);
        ServerPlayer guest = lookingEast(h, 2.5, 2, 2.5);
        guest.setHealth(6f);
        CompanionEntity companion = companionFor(h, owner);
        OwnerFocus focus = OwnerFocusBuilder.of(companion, guest.getUUID());
        h.assertTrue(focus.label().startsWith("Speaker ("), focus.label());
        h.assertTrue(focus.health() == 6f, "health: " + focus.health());
        h.succeed();
    }

    /**
     * A named speaker who left is not answered for by the owner: their focus says offline, and the block tools that
     * read a speaker's aim return nothing rather than the owner's target.
     */
    @GameTest(structure = GameTestArenas.ARENA_16)
    public void anOfflineSpeakerIsNotReplacedByTheOwner(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        h.setBlock(8, 3, 2, Blocks.OAK_LOG);
        ServerPlayer owner = lookingEast(h, 2.5, 2, 2.5);
        ServerPlayer guest = lookingEast(h, 8.5, 2, 8.5);
        CompanionEntity companion = companionFor(h, owner);
        UUID guestId = guest.getUUID();

        OwnerFocus before = OwnerFocusBuilder.of(companion, guestId);
        h.assertTrue(before.visibility() == Visibility.VISIBLE, "the fixture guest must be visible: " + before);
        h.assertTrue(
                OwnerFocusBuilder.lookedAtBlock(companion, guestId).isPresent(),
                "the online guest's look must resolve");

        h.getLevel().getServer().getPlayerList().remove(guest);

        OwnerFocus gone = OwnerFocusBuilder.of(companion, guestId);
        h.assertTrue(gone.visibility() == Visibility.OFFLINE, "a gone speaker must be offline: " + gone);
        h.assertTrue(gone.label().equals("Speaker"), "a gone guest is not the owner: " + gone.label());
        h.assertTrue(gone.lookingAt() == null, "a gone speaker has no aim to report: " + gone);
        h.assertTrue(
                OwnerFocusBuilder.lookedAtBlock(companion, guestId).isEmpty(),
                "the owner's target must not answer for a gone guest");
        h.assertTrue(
                OwnerFocusBuilder.speakerBlock(companion, guestId).isEmpty(),
                "the owner's position must not answer for a gone guest");

        OwnerFocus ownerFocus = OwnerFocusBuilder.of(companion, owner.getUUID());
        h.assertTrue(ownerFocus.visibility() == Visibility.VISIBLE, "the owner is still visible: " + ownerFocus);
        OwnerFocus unnamed = OwnerFocusBuilder.of(companion, null);
        h.assertTrue(unnamed.visibility() == Visibility.VISIBLE, "no speaker still means the owner: " + unnamed);
        h.succeed();
    }

    /**
     * An order keeps the block the speaker pointed at, even after they look elsewhere: the captured referent is what
     * "this block" means, and the live aim is labelled as the current gaze beside it.
     */
    @GameTest(structure = GameTestArenas.ARENA_16)
    public void theAimWhenTheySpokeOutlivesALaterGaze(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        h.setBlock(8, 3, 2, Blocks.OAK_LOG);
        h.setBlock(2, 3, 8, Blocks.STONE);
        ServerPlayer owner = lookingEast(h, 2.5, 2, 2.5);
        CompanionEntity companion = companionFor(h, owner);
        BlockPos logAt = h.absolutePos(new BlockPos(8, 3, 2));
        BlockPos stoneAt = h.absolutePos(new BlockPos(2, 3, 8));
        java.util.Optional<dev.friendai.agent.turn.UtteranceReferent> spoken = OwnerFocusBuilder.capture(owner);
        h.assertTrue(spoken.isPresent(), "the aim must be captured");
        dev.friendai.agent.turn.UtteranceReferent referent = spoken.get();
        h.assertTrue(referent.dimension().equals("minecraft:overworld"), "dimension: " + referent.dimension());
        h.assertTrue(referent.kind() == dev.friendai.agent.turn.UtteranceReferent.Kind.BLOCK, "kind: " + referent);
        h.assertTrue(referent.target().equals("minecraft:oak_log"), "target: " + referent.target());
        h.assertTrue(
                referent.x() == logAt.getX() && referent.y() == logAt.getY() && referent.z() == logAt.getZ(),
                "position: " + referent);

        owner.setYRot(0F); // now look south at the stone
        owner.setYHeadRot(0F);
        OwnerFocus focus = OwnerFocusBuilder.of(companion, owner.getUUID(), spoken);
        String text = focus.toPromptText();
        h.assertTrue(text.contains("\n  looking at now: block stone at " + logLine(stoneAt)), text);
        h.assertTrue(
                text.contains("\n  when they spoke: block minecraft:oak_log at " + logLine(logAt) + ", still there"),
                text);
        h.succeed();
    }

    /** A block replaced between the order and the turn is reported as changed; the same turn keeps the live aim. */
    @GameTest(structure = GameTestArenas.ARENA_16)
    public void aReplacedPointedBlockIsReportedAsChanged(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        h.setBlock(8, 3, 2, Blocks.OAK_LOG);
        ServerPlayer owner = lookingEast(h, 2.5, 2, 2.5);
        CompanionEntity companion = companionFor(h, owner);
        BlockPos at = h.absolutePos(new BlockPos(8, 3, 2));
        java.util.Optional<dev.friendai.agent.turn.UtteranceReferent> spoken = OwnerFocusBuilder.capture(owner);
        h.setBlock(8, 3, 2, Blocks.DIAMOND_BLOCK);
        OwnerFocus focus = OwnerFocusBuilder.of(companion, owner.getUUID(), spoken);
        h.assertTrue(
                focus.toPromptText()
                        .contains("\n  when they spoke: block minecraft:oak_log at " + logLine(at)
                                + ", now minecraft:diamond_block — it changed since they spoke"),
                focus.toPromptText());
        h.succeed();
    }

    private static String logLine(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void viewSpeakerLabel(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = lookingEast(h, 8.5, 2, 8.5);
        ServerPlayer speaker = lookingEast(h, 2.5, 2, 2.5);
        CompanionEntity companion = companionFor(h, owner);
        OwnerFocus speakerFocus = OwnerFocusBuilder.of(companion, speaker.getUUID());
        h.assertTrue(speakerFocus.label().startsWith("Speaker ("), "label: " + speakerFocus.label());
        h.assertTrue(speakerFocus.visibility() == Visibility.VISIBLE, "expected VISIBLE: " + speakerFocus);
        OwnerFocus ownerFocus = OwnerFocusBuilder.of(companion, owner.getUUID());
        h.assertTrue(
                ownerFocus.label().equals("Your owner " + owner.getName().getString()), "label: " + ownerFocus.label());
        OwnerFocus fallback = OwnerFocusBuilder.of(companion, null);
        h.assertTrue(
                fallback.label().equals("Your owner " + owner.getName().getString()),
                "null principal falls back to the owner: " + fallback.label());
        h.succeed();
    }
}
