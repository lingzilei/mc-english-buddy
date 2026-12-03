package dev.friendai.features.acquisition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.crafting.FakeRecipeBook;
import dev.friendai.features.crafting.Ingredient;
import dev.friendai.features.crafting.Recipe;
import dev.friendai.features.crafting.Station;
import dev.friendai.foundation.item.Tier;
import dev.friendai.foundation.spatial.Pos;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

class ObtainPlannerTest {
    private static final String OAK_LOG = "minecraft:oak_log";
    private static final String ACACIA_LOG = "minecraft:acacia_log";
    private static final String COBBLESTONE = "minecraft:cobblestone";
    private static final String STONE = "minecraft:stone";
    private static final String STONECUTTER = "minecraft:stonecutter";
    private static final String GRAVEL = "minecraft:gravel";
    private static final String FURNACE = "minecraft:furnace";
    private static final String COAL = "minecraft:coal";
    private static final String IRON_ORE = "minecraft:iron_ore";
    private static final String COAL_ORE = "minecraft:coal_ore";
    private static final String RAW_IRON = "minecraft:raw_iron";
    private static final String IRON_INGOT = "minecraft:iron_ingot";
    private static final String STICK = "minecraft:stick";
    private static final String STONE_PICKAXE = "minecraft:stone_pickaxe";
    private static final String WOODEN_PICKAXE = "minecraft:wooden_pickaxe";
    private static final String IRON_PICKAXE = "minecraft:iron_pickaxe";

    private static FakeRecipeBook book() {
        Ingredient cobblestone = Ingredient.of("minecraft:cobblestone");
        Ingredient stick = Ingredient.of(STICK);
        Ingredient ironIngot = Ingredient.of(IRON_INGOT);
        Ingredient rawIron = Ingredient.of(RAW_IRON);
        return FakeRecipeBook.vanillaLike()
                .add(new Recipe(
                        "test:stone_pickaxe",
                        STONE_PICKAXE,
                        1,
                        List.of(cobblestone, cobblestone, cobblestone, stick, stick),
                        Station.CRAFTING_TABLE))
                .add(new Recipe(
                        "minecraft:shears", "minecraft:shears", 1, List.of(ironIngot, ironIngot), Station.INVENTORY))
                .add(new Recipe(
                        "test:furnace",
                        "minecraft:furnace",
                        1,
                        java.util.Collections.nCopies(8, cobblestone),
                        Station.CRAFTING_TABLE))
                .add(new Recipe("test:iron_ingot", IRON_INGOT, 1, List.of(rawIron), Station.FURNACE, 200))
                .add(new Recipe(
                        "test:gold_ingot",
                        "minecraft:gold_ingot",
                        1,
                        List.of(Ingredient.of("minecraft:raw_gold")),
                        Station.FURNACE,
                        200));
    }

    /** A vanilla-like book plus the stonecutter route from stone, the recipe that trapped a real session. */
    private static FakeRecipeBook bookWithStonecutterCobblestone() {
        return book().add(new Recipe(
                "minecraft:cobblestone_from_stone_stonecutting",
                COBBLESTONE,
                1,
                List.of(Ingredient.of(STONE)),
                Station.STONECUTTER));
    }

    /** A vanilla-like book plus a hand recipe for cobblestone, which needs no station at all. */
    private static FakeRecipeBook bookWithHandCobblestone() {
        return book().add(new Recipe(
                "test:cobblestone_from_gravel", COBBLESTONE, 1, List.of(Ingredient.of(GRAVEL)), Station.INVENTORY));
    }

    /** A vanilla-like book plus the furnace route from cobblestone to stone. */
    private static FakeRecipeBook bookWithSmeltableStone() {
        return book().add(new Recipe(
                "test:stone_from_smelting_cobblestone",
                STONE,
                1,
                List.of(Ingredient.of(COBBLESTONE)),
                Station.FURNACE,
                200));
    }

    /** Vanilla-like sources plus a stone block that drops stone, so the mine gate can be exercised. */
    private static FakeSourceBook sourcesWithStoneBlock() {
        return FakeSourceBook.vanillaLike()
                .add(STONE, new Source.Mine(STONE, new ToolNeed(ToolKind.PICKAXE, Tier.WOOD), 1, true, 0));
    }

    private static WorldFacts worldWith(Set<String> stations, Map<String, Integer> blocks, boolean explore) {
        return new WorldFacts(blocks, Map.of(), Map.of(), Map.of(), stations, explore, true);
    }

    private static WorldFacts world(
            Map<String, Integer> blocks, Map<String, Integer> mobs, Map<String, Integer> containers, boolean explore) {
        return new WorldFacts(blocks, mobs, containers, Map.of(), Set.of(Station.CRAFTING_TABLE.noun()), explore, true);
    }

    private static WorldFacts world(Map<String, Integer> blocks, boolean explore) {
        return world(blocks, Map.of(), Map.of(), explore);
    }

    private static ObtainPlan plan(String target, int count, Map<String, Integer> inventory, WorldFacts world) {
        return ObtainPlanner.plan(target, count, inventory, book(), FakeSourceBook.vanillaLike(), world);
    }

    private static int indexOf(ObtainPlan plan, Predicate<ObtainStep> test) {
        for (int i = 0; i < plan.steps().size(); i++) {
            if (test.test(plan.steps().get(i))) {
                return i;
            }
        }
        return -1;
    }

    private static boolean hasCraft(ObtainPlan plan, String item) {
        return indexOf(
                        plan,
                        step -> step instanceof ObtainStep.Craft craft
                                && craft.item().equals(item))
                >= 0;
    }

    @Test
    void woodenPickaxeFromLogs() {
        ObtainPlan plan = plan(WOODEN_PICKAXE, 1, Map.of(), world(Map.of(OAK_LOG, 6), false));
        assertTrue(plan.ok(), plan.missing().toString());
        assertEquals(2, plan.steps().size(), plan.steps().toString());
        assertEquals(OAK_LOG, ((ObtainStep.Mine) plan.steps().get(0)).block());
        assertEquals(WOODEN_PICKAXE, ((ObtainStep.Craft) plan.steps().get(1)).item());
    }

    @Test
    void localWoodBeatsExploringForTheFirstSpecies() {
        ObtainPlan plan = plan(WOODEN_PICKAXE, 1, Map.of(), world(Map.of(ACACIA_LOG, 6), true));

        assertTrue(plan.ok(), plan.missing().toString());
        assertFalse(
                plan.steps().stream().anyMatch(step -> step instanceof ObtainStep.Explore),
                plan.steps().toString());
        assertEquals(ACACIA_LOG, ((ObtainStep.Mine) plan.steps().get(0)).block());
    }

    @Test
    void planksTagExploresAnyWood() {
        ObtainPlan plan = plan(WOODEN_PICKAXE, 1, Map.of(), world(Map.of(STONE, 8), true));

        assertTrue(plan.ok(), plan.missing().toString());
        assertEquals(
                ObtainStep.Explore.class,
                plan.steps().get(0).getClass(),
                plan.steps().toString());
        ObtainStep.Explore explore = (ObtainStep.Explore) plan.steps().get(0);
        assertEquals("#minecraft:logs", explore.block());
        assertFalse(explore.down());
        assertFalse(
                plan.steps().stream()
                        .anyMatch(step -> step instanceof ObtainStep.Explore other
                                && !other.block().startsWith("#")),
                plan.steps().toString());
    }

    @Test
    void specificLogItemExploresTheSpecies() {
        ObtainPlan plan = plan(OAK_LOG, 1, Map.of(), world(Map.of(ACACIA_LOG, 6), true));

        assertTrue(plan.ok(), plan.missing().toString());
        assertEquals(OAK_LOG, ((ObtainStep.Explore) plan.steps().get(0)).block());
    }

    @Test
    void woodTagIngredientDoesNotExplorePerSpecies() {
        ObtainPlan plan = plan(WOODEN_PICKAXE, 1, Map.of(), world(Map.of(STONE, 8), true));

        List<ObtainStep> explores = plan.steps().stream()
                .filter(ObtainStep.Explore.class::isInstance)
                .toList();
        assertEquals(1, explores.size(), plan.steps().toString());
        assertEquals("#minecraft:logs", ((ObtainStep.Explore) explores.get(0)).block());
    }

    @Test
    void mineCapacityIsNotDoubleCounted() {
        ObtainPlan plan = plan(WOODEN_PICKAXE, 1, Map.of(), world(Map.of(ACACIA_LOG, 1), true));

        List<ObtainStep.Mine> mines = plan.steps().stream()
                .filter(ObtainStep.Mine.class::isInstance)
                .map(ObtainStep.Mine.class::cast)
                .filter(mine -> mine.block().equals(ACACIA_LOG))
                .toList();
        assertEquals(1, mines.size(), plan.steps().toString());
        assertTrue(
                plan.steps().stream()
                        .anyMatch(
                                step -> step instanceof ObtainStep.Explore || step instanceof ObtainStep.VisitResource),
                plan.steps().toString());
    }

    @Test
    void oneAcaciaTreeSuppliesMultiplePlanksCrafts() {
        ObtainPlan plan = plan(WOODEN_PICKAXE, 1, Map.of(), world(Map.of(ACACIA_LOG, 4), true));

        List<ObtainStep.Mine> mines = plan.steps().stream()
                .filter(ObtainStep.Mine.class::isInstance)
                .map(ObtainStep.Mine.class::cast)
                .filter(mine -> mine.block().equals(ACACIA_LOG))
                .toList();
        assertEquals(1, mines.size(), plan.steps().toString());
        assertEquals(2, mines.get(0).count(), plan.steps().toString());
    }

    @Test
    void conditionalSiteIsUsedOnlyWhenNoLocalPlanExists() {
        ResourceCandidate remembered = new ResourceCandidate(
                41,
                ACACIA_LOG,
                "minecraft:overworld",
                new Pos(40, 64, 0),
                new Pos(39, 64, 0),
                5,
                1_200,
                false,
                false,
                184.0);
        WorldFacts facts = new WorldFacts(
                Map.of(ACACIA_LOG, 6),
                Map.of(),
                Map.of(),
                Map.of(),
                Set.of(Station.CRAFTING_TABLE.noun()),
                true,
                true,
                List.of(remembered));

        ObtainPlan plan = plan(WOODEN_PICKAXE, 1, Map.of(), facts);

        assertTrue(plan.ok(), plan.missing().toString());
        assertFalse(
                plan.steps().stream().anyMatch(step -> step instanceof ObtainStep.VisitResource),
                plan.steps().toString());
        assertEquals(ACACIA_LOG, ((ObtainStep.Mine) plan.steps().get(0)).block());
    }

    @Test
    void rememberedResourceProducesConditionalVisitPrefix() {
        ResourceCandidate candidate = new ResourceCandidate(
                41,
                OAK_LOG,
                "minecraft:overworld",
                new Pos(40, 64, 0),
                new Pos(39, 64, 0),
                5,
                1_200,
                false,
                false,
                184.0);
        ResourceCandidate tied = new ResourceCandidate(
                42,
                OAK_LOG,
                "minecraft:overworld",
                new Pos(40, 64, 0),
                new Pos(39, 64, 0),
                5,
                1_200,
                false,
                false,
                184.0);
        WorldFacts facts = new WorldFacts(
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Set.of(Station.CRAFTING_TABLE.noun()),
                true,
                true,
                List.of(tied, candidate));

        ObtainPlan plan = plan("minecraft:oak_planks", 1, Map.of(), facts);

        assertFalse(plan.ok());
        assertTrue(plan.conditional());
        assertTrue(plan.actionable());
        assertEquals(Map.of(OAK_LOG, 1), plan.missing());
        assertEquals(List.of(new ObtainStep.VisitResource(41, "minecraft:overworld", OAK_LOG)), plan.steps());
        assertEquals(1, plan.supplied(), "a conditional pass claims the count its child replans for");
    }

    @Test
    void reachableSiteWithEnoughStoneAndUsablePickaxeWinsOverNearUnverifiedSite() {
        ResourceCandidate reachableStone = new ResourceCandidate(
                42,
                "test:stone_ore",
                "minecraft:overworld",
                new Pos(40, 64, 0),
                new Pos(39, 64, 0),
                6,
                10,
                false,
                false,
                120.0,
                ResourceCandidate.ToolReadiness.READY,
                ResourceCandidate.ApproachEvidence.VERIFIED,
                115.0);
        ResourceCandidate nearerUnverifiedExposure = new ResourceCandidate(
                41,
                "test:deep_ore",
                "minecraft:overworld",
                new Pos(4, 64, 0),
                new Pos(3, 64, 0),
                6,
                10,
                false,
                false,
                1.0,
                ResourceCandidate.ToolReadiness.MISSING,
                ResourceCandidate.ApproachEvidence.UNKNOWN,
                1.0);
        FakeSourceBook sources = new FakeSourceBook()
                .add(
                        "test:ore",
                        new Source.Mine("test:stone_ore", new ToolNeed(ToolKind.PICKAXE, Tier.WOOD), 1, true, 0))
                .add(
                        "test:ore",
                        new Source.Mine("test:deep_ore", new ToolNeed(ToolKind.PICKAXE, Tier.STONE), 1, true, 0));
        WorldFacts facts = new WorldFacts(
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Set.of(Station.CRAFTING_TABLE.noun()),
                true,
                true,
                List.of(nearerUnverifiedExposure, reachableStone));

        ObtainPlan plan = ObtainPlanner.plan(
                "test:ore", 6, Map.of(WOODEN_PICKAXE, 1), FakeRecipeBook.vanillaLike(), sources, facts);

        assertTrue(plan.conditional(), plan.steps().toString());
        assertEquals(
                new ObtainStep.VisitResource(42, "minecraft:overworld", "test:stone_ore"),
                plan.steps().getFirst());
    }

    @Test
    void rememberedResourceIsIgnoredWhenExplorationIsDisabled() {
        ResourceCandidate candidate = new ResourceCandidate(
                41,
                OAK_LOG,
                "minecraft:overworld",
                new Pos(40, 64, 0),
                new Pos(39, 64, 0),
                5,
                1_200,
                false,
                false,
                184.0);
        WorldFacts facts = new WorldFacts(
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Set.of(Station.CRAFTING_TABLE.noun()),
                false,
                true,
                List.of(candidate));

        ObtainPlan plan = plan(WOODEN_PICKAXE, 1, Map.of(), facts);

        assertFalse(plan.actionable());
        assertFalse(plan.conditional());
        assertTrue(plan.steps().isEmpty());
    }

    @Test
    void excludedSiteFallsBackToNextRememberedSite() {
        ResourceCandidate first = new ResourceCandidate(
                41,
                OAK_LOG,
                "minecraft:overworld",
                new Pos(40, 64, 0),
                new Pos(39, 64, 0),
                5,
                1_200,
                false,
                false,
                184.0);
        ResourceCandidate second = new ResourceCandidate(
                42,
                OAK_LOG,
                "minecraft:overworld",
                new Pos(50, 64, 0),
                new Pos(49, 64, 0),
                5,
                1_200,
                false,
                false,
                220.0);
        WorldFacts facts = new WorldFacts(
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Set.of(Station.CRAFTING_TABLE.noun()),
                true,
                true,
                List.of(first, second),
                Set.of(),
                Set.of(41L));

        ObtainPlan plan = plan("minecraft:oak_planks", 1, Map.of(), facts);

        assertEquals(
                new ObtainStep.VisitResource(42, "minecraft:overworld", OAK_LOG),
                plan.steps().get(0));
    }

    @Test
    void ironPickaxeChain() {
        ObtainPlan plan =
                plan(IRON_PICKAXE, 1, Map.of(), world(Map.of(OAK_LOG, 8, STONE, 16, IRON_ORE, 4, COAL_ORE, 4), false));
        assertTrue(plan.ok(), plan.missing().toString());
        int wooden = indexOf(
                plan,
                step -> step instanceof ObtainStep.Craft craft && craft.item().equals(WOODEN_PICKAXE));
        int mineStone = indexOf(
                plan,
                step -> step instanceof ObtainStep.Mine mine && mine.block().equals(STONE));
        int stone = indexOf(
                plan,
                step -> step instanceof ObtainStep.Craft craft && craft.item().equals(STONE_PICKAXE));
        int mineIron = indexOf(
                plan,
                step -> step instanceof ObtainStep.Mine mine && mine.block().equals(IRON_ORE));
        int smelt = indexOf(plan, step -> step instanceof ObtainStep.Smelt);
        int iron = indexOf(
                plan,
                step -> step instanceof ObtainStep.Craft craft && craft.item().equals(IRON_PICKAXE));
        assertTrue(
                wooden >= 0
                        && mineStone > wooden
                        && stone > mineStone
                        && mineIron > stone
                        && smelt > mineIron
                        && iron > smelt,
                plan.steps().toString());
        assertTrue(hasCraft(plan, "minecraft:furnace"), plan.steps().toString());
    }

    @Test
    void carriedStonePickaxeSkipsToolChain() {
        ObtainPlan plan = plan(
                IRON_PICKAXE,
                1,
                Map.of(STONE_PICKAXE, 1, STICK, 2),
                world(Map.of(OAK_LOG, 8, STONE, 16, IRON_ORE, 4, COAL_ORE, 4), false));
        assertTrue(plan.ok(), plan.missing().toString());
        assertFalse(hasCraft(plan, WOODEN_PICKAXE), plan.steps().toString());
        assertFalse(hasCraft(plan, STONE_PICKAXE), plan.steps().toString());
    }

    @Test
    void containersCheaperThanMining() {
        ObtainPlan plan = plan(
                IRON_PICKAXE, 1, Map.of(STICK, 2), world(Map.of(IRON_ORE, 4), Map.of(), Map.of(IRON_INGOT, 3), false));
        assertTrue(plan.ok(), plan.missing().toString());
        assertEquals(2, plan.steps().size(), plan.steps().toString());
        ObtainStep.Take take = (ObtainStep.Take) plan.steps().get(0);
        assertEquals(IRON_INGOT, take.item());
        assertEquals(3, take.count());
        assertEquals(IRON_PICKAXE, ((ObtainStep.Craft) plan.steps().get(1)).item());
    }

    @Test
    void containersOff() {
        ObtainPlan plan = plan(
                IRON_PICKAXE,
                1,
                Map.of(STICK, 2),
                world(Map.of(OAK_LOG, 8, STONE, 16, IRON_ORE, 4, COAL_ORE, 4), false));
        assertTrue(plan.ok(), plan.missing().toString());
        assertFalse(
                plan.steps().stream().anyMatch(step -> step instanceof ObtainStep.Take),
                plan.steps().toString());
        assertTrue(
                plan.steps().stream().anyMatch(step -> step instanceof ObtainStep.Smelt),
                plan.steps().toString());
    }

    @Test
    void partialFromContainers() {
        ObtainPlan plan = plan(
                IRON_INGOT,
                3,
                Map.of(STICK, 2),
                world(Map.of(OAK_LOG, 8, STONE, 16, IRON_ORE, 4, COAL_ORE, 4), Map.of(), Map.of(IRON_INGOT, 2), false));
        assertTrue(plan.ok(), plan.missing().toString());
        ObtainStep.Take take = plan.steps().stream()
                .filter(step -> step instanceof ObtainStep.Take)
                .map(step -> (ObtainStep.Take) step)
                .findFirst()
                .orElseThrow();
        assertEquals(2, take.count());
        ObtainStep.Smelt smelt = plan.steps().stream()
                .filter(step -> step instanceof ObtainStep.Smelt)
                .map(step -> (ObtainStep.Smelt) step)
                .findFirst()
                .orElseThrow();
        assertEquals(1, smelt.count());
        assertEquals(RAW_IRON, smelt.input());
    }

    @Test
    void huntForLeather() {
        ObtainPlan plan =
                plan("minecraft:leather", 1, Map.of(), world(Map.of(), Map.of("minecraft:cow", 2), Map.of(), false));
        assertTrue(plan.ok(), plan.missing().toString());
        assertEquals(1, plan.steps().size());
        assertEquals(1, ((ObtainStep.Hunt) plan.steps().get(0)).count());

        ObtainPlan missing = plan("minecraft:leather", 1, Map.of(), world(Map.of(), false));
        assertFalse(missing.ok());
        assertEquals(Map.of("minecraft:leather", 1), missing.missing());
    }

    @Test
    void exploreDownForIron() {
        ObtainPlan plan = plan(RAW_IRON, 1, Map.of(STONE_PICKAXE, 1), world(Map.of(STONE, 8), true));
        assertTrue(plan.ok(), plan.missing().toString());
        int explore = indexOf(plan, step -> step instanceof ObtainStep.Explore);
        int mine = indexOf(plan, step -> step instanceof ObtainStep.Mine);
        assertTrue(explore >= 0 && mine > explore, plan.steps().toString());
        ObtainStep.Explore step = (ObtainStep.Explore) plan.steps().get(explore);
        assertTrue(step.down());
        assertEquals(16, step.depthY());
        assertEquals(IRON_ORE, step.block());
    }

    @Test
    void exploreOffMeansMissing() {
        ObtainPlan plan = plan(RAW_IRON, 1, Map.of(STONE_PICKAXE, 1), world(Map.of(STONE, 8), false));
        assertFalse(plan.ok());
        assertEquals(Map.of(RAW_IRON, 1), plan.missing());
        assertTrue(plan.steps().isEmpty(), plan.steps().toString());
    }

    @Test
    void otherDimensionMeansMissing() {
        WorldFacts world = new WorldFacts(
                Map.of(STONE, 8), Map.of(), Map.of(), Map.of(), Set.of(Station.CRAFTING_TABLE.noun()), true, false);
        ObtainPlan plan = plan(RAW_IRON, 1, Map.of(STONE_PICKAXE, 1), world);
        assertFalse(plan.ok());
        assertEquals(Map.of(RAW_IRON, 1), plan.missing());
        assertFalse(
                plan.steps().stream().anyMatch(step -> step instanceof ObtainStep.Explore),
                plan.steps().toString());
    }

    @Test
    void surfaceExploreForLogs() {
        ObtainPlan plan = plan(OAK_LOG, 1, Map.of(), world(Map.of(STONE, 8), true));
        assertTrue(plan.ok(), plan.missing().toString());
        assertEquals(2, plan.steps().size(), plan.steps().toString());
        ObtainStep.Explore explore = (ObtainStep.Explore) plan.steps().get(0);
        assertFalse(explore.down());
        assertEquals(OAK_LOG, ((ObtainStep.Mine) plan.steps().get(1)).block());
    }

    @Test
    void toolMissingAfterBreakIsPlannedAgain() {
        WorldFacts world = world(Map.of(OAK_LOG, 8, STONE, 8, IRON_ORE, 4), false);
        ObtainPlan plan = plan(RAW_IRON, 3, Map.of(RAW_IRON, 2), world);
        assertTrue(plan.ok(), plan.missing().toString());
        int stonePickaxe = indexOf(
                plan,
                step -> step instanceof ObtainStep.Craft craft && craft.item().equals(STONE_PICKAXE));
        int mineIron = indexOf(
                plan,
                step -> step instanceof ObtainStep.Mine mine && mine.block().equals(IRON_ORE));
        assertTrue(stonePickaxe >= 0 && mineIron > stonePickaxe, plan.steps().toString());
        assertEquals(1, ((ObtainStep.Mine) plan.steps().get(mineIron)).count());

        ObtainPlan nothing = plan(RAW_IRON, 2, Map.of(RAW_IRON, 2), world);
        assertTrue(nothing.ok());
        assertTrue(nothing.steps().isEmpty(), nothing.steps().toString());
    }

    @Test
    void goldIngotFromScratchNeedsAnIronPickaxe() {
        ObtainPlan plan = plan(
                "minecraft:gold_ingot",
                1,
                Map.of(),
                world(Map.of(OAK_LOG, 8, STONE, 16, IRON_ORE, 4, "minecraft:gold_ore", 4, COAL_ORE, 4), false));
        assertTrue(plan.ok(), plan.missing().toString());
        int ironPickaxe = indexOf(
                plan,
                step -> step instanceof ObtainStep.Craft craft && craft.item().equals(IRON_PICKAXE));
        int gold = indexOf(
                plan,
                step -> step instanceof ObtainStep.Mine mine && mine.block().equals("minecraft:gold_ore"));
        assertTrue(ironPickaxe >= 0 && gold > ironPickaxe, plan.steps().toString());
    }

    @Test
    void noSelfLoopThroughTarget() {
        ObtainPlan plan = plan(STICK, 4, Map.of(), world(Map.of(OAK_LOG, 8), false));
        assertTrue(plan.ok(), plan.missing().toString());
        assertTrue(plan.steps().size() <= ObtainPlanner.MAX_DEPTH, plan.steps().toString());
        assertTrue(
                plan.steps().stream().anyMatch(step -> step instanceof ObtainStep.Mine),
                plan.steps().toString());
    }

    @Test
    void cobblestoneIsMinedInsteadOfStonecutFromStone() {
        // The carried stone and iron would let the planner craft a stonecutter, which is exactly the trap:
        // the route compiles into a Craft step that needs a station the world may not have.
        ObtainPlan plan = ObtainPlanner.plan(
                COBBLESTONE,
                36,
                Map.of(STONE, 39, IRON_INGOT, 1),
                bookWithStonecutterCobblestone(),
                FakeSourceBook.vanillaLike(),
                world(Map.of(), true));

        assertTrue(plan.ok(), plan.missing().toString());
        assertTrue(
                plan.steps().stream()
                        .anyMatch(step -> step instanceof ObtainStep.Mine mine
                                && mine.block().equals(STONE)),
                plan.steps().toString());
        assertFalse(hasCraft(plan, COBBLESTONE), plan.steps().toString());
        assertFalse(hasCraft(plan, STONECUTTER), plan.steps().toString());
        assertFalse(
                plan.steps().toString().contains("stonecutter"), plan.steps().toString());
    }

    @Test
    void cobblestoneWithoutMineOrExploreReportsTheBlock() {
        ObtainPlan plan = ObtainPlanner.plan(
                COBBLESTONE,
                36,
                Map.of(),
                bookWithStonecutterCobblestone(),
                FakeSourceBook.vanillaLike(),
                world(Map.of(), false));

        assertFalse(plan.ok());
        assertTrue(plan.missing().containsKey(COBBLESTONE), plan.missing().toString());
        assertFalse(plan.missing().containsKey(STONECUTTER), plan.missing().toString());
    }

    @Test
    void craftRouteSurvivesWhenNothingCanBeMined() {
        ObtainPlan plan = ObtainPlanner.plan(
                COBBLESTONE,
                36,
                Map.of(STONE, 39, IRON_INGOT, 1),
                bookWithStonecutterCobblestone(),
                FakeSourceBook.vanillaLike(),
                world(Map.of(), false));

        assertTrue(plan.ok(), plan.missing().toString());
        assertTrue(hasCraft(plan, COBBLESTONE), plan.steps().toString());
    }

    @Test
    void stationBesideTheCompanionKeepsTheCraftRoute() {
        // A stonecutter right there must not be ignored just because the block can also be mined: carrying
        // the stone already makes the stonecutting route the cheaper one.
        ObtainPlan plan = ObtainPlanner.plan(
                COBBLESTONE,
                36,
                Map.of(STONE, 36),
                bookWithStonecutterCobblestone(),
                FakeSourceBook.vanillaLike(),
                worldWith(Set.of(Station.CRAFTING_TABLE.noun(), Station.STONECUTTER.noun()), Map.of(), true));

        assertTrue(plan.ok(), plan.missing().toString());
        assertTrue(hasCraft(plan, COBBLESTONE), plan.steps().toString());
        assertFalse(
                plan.steps().stream().anyMatch(step -> step instanceof ObtainStep.Mine),
                plan.steps().toString());
    }

    @Test
    void handRecipeStaysWhenTheBlockCanBeMined() {
        ObtainPlan plan = ObtainPlanner.plan(
                COBBLESTONE,
                36,
                Map.of(GRAVEL, 36),
                bookWithHandCobblestone(),
                FakeSourceBook.vanillaLike(),
                worldWith(Set.of(Station.CRAFTING_TABLE.noun()), Map.of(STONE, 10), false));

        assertTrue(plan.ok(), plan.missing().toString());
        assertTrue(hasCraft(plan, COBBLESTONE), plan.steps().toString());
    }

    @Test
    void rememberedSiteDoesNotSuppressAnIngredientCraft() {
        // The first ingredient pass resolves without exploration consent: a remembered site alone must not
        // hide the hand recipe that actually obtains the cobblestone.
        ResourceCandidate remembered = new ResourceCandidate(
                41,
                STONE,
                "minecraft:overworld",
                new Pos(40, 64, 0),
                new Pos(39, 64, 0),
                5,
                1_200,
                false,
                false,
                184.0);
        WorldFacts facts = new WorldFacts(
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Set.of(Station.CRAFTING_TABLE.noun()),
                true,
                true,
                List.of(remembered));

        ObtainPlan plan = ObtainPlanner.plan(
                FURNACE, 1, Map.of(GRAVEL, 8), bookWithHandCobblestone(), FakeSourceBook.vanillaLike(), facts);

        assertTrue(plan.ok(), plan.missing().toString());
        assertFalse(plan.conditional(), plan.steps().toString());
        assertTrue(hasCraft(plan, FURNACE), plan.steps().toString());
    }

    @Test
    void furnaceBesideTheCompanionKeepsTheSmeltRoute() {
        ObtainPlan plan = ObtainPlanner.plan(
                STONE,
                4,
                Map.of(COBBLESTONE, 4, COAL, 1),
                bookWithSmeltableStone(),
                sourcesWithStoneBlock(),
                worldWith(Set.of(Station.FURNACE.noun()), Map.of(STONE, 10), false));

        assertTrue(plan.ok(), plan.missing().toString());
        assertTrue(
                plan.steps().stream().anyMatch(ObtainStep.Smelt.class::isInstance),
                plan.steps().toString());
    }

    @Test
    void carriedFurnaceKeepsTheSmeltRoute() {
        // A furnace in the bag is a station the batch layer would have used, so the plan must not mine.
        ObtainPlan plan = ObtainPlanner.plan(
                STONE,
                4,
                Map.of(COBBLESTONE, 4, COAL, 1, FURNACE, 1),
                bookWithSmeltableStone(),
                sourcesWithStoneBlock(),
                worldWith(Set.of(Station.CRAFTING_TABLE.noun()), Map.of(STONE, 10), false));

        assertTrue(plan.ok(), plan.missing().toString());
        assertTrue(
                plan.steps().stream().anyMatch(ObtainStep.Smelt.class::isInstance),
                plan.steps().toString());
    }

    @Test
    void smeltRouteIsDroppedWithoutItsStation() {
        ObtainPlan plan = ObtainPlanner.plan(
                STONE,
                4,
                Map.of(COBBLESTONE, 4, COAL, 1),
                bookWithSmeltableStone(),
                sourcesWithStoneBlock(),
                worldWith(Set.of(Station.CRAFTING_TABLE.noun()), Map.of(STONE, 10), false));

        assertFalse(plan.ok());
        assertTrue(plan.missing().containsKey(STONE), plan.missing().toString());
        assertFalse(
                plan.steps().stream().anyMatch(ObtainStep.Smelt.class::isInstance),
                plan.steps().toString());
    }

    @Test
    void fuelIsBudgetedByBurnTimeRatherThanOnePerEightInputs() {
        FakeRecipeBook book = bookWithSmeltableStone();
        WorldFacts furnaceOnly = worldWith(Set.of(Station.FURNACE.noun()), Map.of(), false);
        Map<String, Integer> inventory = Map.of(COBBLESTONE, 8, "minecraft:oak_planks", 2);

        ObtainPlan shortBurning = ObtainPlanner.plan(
                STONE,
                8,
                inventory,
                book,
                FakeSourceBook.vanillaLike(),
                furnaceOnly.withFuelBurnTicks(Map.of("minecraft:oak_planks", 300)));
        assertFalse(
                shortBurning.ok(),
                "eight 200-tick smelts need 1600 ticks; two planks at 300 ticks cannot cover them: "
                        + shortBurning.steps());

        ObtainPlan longBurning = ObtainPlanner.plan(
                STONE,
                8,
                inventory,
                book,
                FakeSourceBook.vanillaLike(),
                furnaceOnly.withFuelBurnTicks(Map.of("minecraft:oak_planks", 1600)));
        assertTrue(longBurning.ok(), longBurning.missing().toString());
        assertTrue(
                longBurning.steps().stream().anyMatch(ObtainStep.Smelt.class::isInstance),
                longBurning.steps().toString());
    }

    @Test
    void aCampfireRecipeNeedsNoCarriedFuel() {
        FakeRecipeBook book = book().add(new Recipe(
                "test:stone_from_campfire", STONE, 1, List.of(Ingredient.of(COBBLESTONE)), Station.CAMPFIRE, 600));

        ObtainPlan plan = ObtainPlanner.plan(
                STONE,
                4,
                Map.of(COBBLESTONE, 4),
                book,
                FakeSourceBook.vanillaLike(),
                worldWith(Set.of(Station.CAMPFIRE.noun()), Map.of(), false));

        assertTrue(plan.ok(), plan.missing().toString());
        assertTrue(
                plan.steps().stream().anyMatch(ObtainStep.Smelt.class::isInstance),
                plan.steps().toString());
    }

    @Test
    void aFuelTheRuntimeKnowsButTheLegacyListDoesNotIsUsed() {
        ObtainPlan plan = ObtainPlanner.plan(
                STONE,
                8,
                Map.of(COBBLESTONE, 8, "minecraft:dried_kelp", 8),
                bookWithSmeltableStone(),
                FakeSourceBook.vanillaLike(),
                worldWith(Set.of(Station.FURNACE.noun()), Map.of(), false)
                        .withFuelBurnTicks(Map.of("minecraft:dried_kelp", 200)));

        assertTrue(plan.ok(), plan.missing().toString());
        assertTrue(
                plan.steps().stream().anyMatch(ObtainStep.Smelt.class::isInstance),
                plan.steps().toString());
    }

    @Test
    void mergesConsecutiveSteps() {
        ObtainPlan plan = plan(WOODEN_PICKAXE, 1, Map.of(), world(Map.of(OAK_LOG, 8), false));
        List<ObtainStep> mines = plan.steps().stream()
                .filter(step ->
                        step instanceof ObtainStep.Mine mine && mine.block().equals(OAK_LOG))
                .toList();
        assertEquals(1, mines.size(), plan.steps().toString());
        assertTrue(((ObtainStep.Mine) mines.get(0)).count() >= 2, plan.steps().toString());
    }

    private static final String DEEPSLATE = "minecraft:deepslate";
    private static final String COBBLED_DEEPSLATE = "minecraft:cobbled_deepslate";

    /** A stone-tool recipe whose material slot accepts two valid members, as the vanilla tag does. */
    private static FakeRecipeBook bookWithTwoStoneMaterials() {
        Ingredient materials = Ingredient.tag("#minecraft:stone_tool_materials", COBBLED_DEEPSLATE, COBBLESTONE);
        return new FakeRecipeBook()
                .add(new Recipe(
                        "test:stone_pickaxe",
                        STONE_PICKAXE,
                        1,
                        List.of(materials, materials, materials, Ingredient.of(STICK), Ingredient.of(STICK)),
                        Station.CRAFTING_TABLE));
    }

    private static FakeSourceBook sourcesWithTwoStoneMaterials() {
        ToolNeed woodenPickaxe = new ToolNeed(ToolKind.PICKAXE, Tier.WOOD);
        return new FakeSourceBook()
                .add(COBBLED_DEEPSLATE, new Source.Mine(DEEPSLATE, woodenPickaxe, 1, false, -16))
                .add(COBBLESTONE, new Source.Mine(STONE, woodenPickaxe, 1, false, 0))
                .tool(woodenPickaxe, WOODEN_PICKAXE)
                .toolOf(WOODEN_PICKAXE, woodenPickaxe);
    }

    private static WorldFacts twoStoneWorld(Map<String, Integer> attempts) {
        return new WorldFacts(
                        Map.of(DEEPSLATE, 8, STONE, 8),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Set.of(Station.CRAFTING_TABLE.noun()),
                        false,
                        true)
                .withAttemptedSources(attempts);
    }

    private static ObtainPlan twoStonePlan(WorldFacts facts) {
        return ObtainPlanner.plan(
                STONE_PICKAXE,
                1,
                Map.of(STICK, 2, WOODEN_PICKAXE, 1),
                bookWithTwoStoneMaterials(),
                sourcesWithTwoStoneMaterials(),
                facts);
    }

    @Test
    void aFailedStoneMaterialYieldsToAnotherValidMember() {
        ObtainPlan untried = twoStonePlan(twoStoneWorld(Map.of()));
        assertTrue(untried.ok(), untried.missing().toString());
        assertEquals(
                DEEPSLATE,
                untried.steps().stream()
                        .filter(ObtainStep.Mine.class::isInstance)
                        .map(ObtainStep.Mine.class::cast)
                        .findFirst()
                        .orElseThrow()
                        .block(),
                "the fixture must prefer the first member while it is untried: " + untried.steps());

        ObtainPlan afterOneFailure = twoStonePlan(twoStoneWorld(Map.of(DEEPSLATE, 1)));

        assertTrue(afterOneFailure.ok(), afterOneFailure.missing().toString());
        assertTrue(
                afterOneFailure.steps().stream()
                        .filter(ObtainStep.Mine.class::isInstance)
                        .map(ObtainStep.Mine.class::cast)
                        .noneMatch(mine -> mine.block().equals(DEEPSLATE)),
                "one failure must make the alternative member cheaper: " + afterOneFailure.steps());
        assertEquals(
                STONE,
                afterOneFailure.steps().stream()
                        .filter(ObtainStep.Mine.class::isInstance)
                        .map(ObtainStep.Mine.class::cast)
                        .findFirst()
                        .orElseThrow()
                        .block());
    }

    @Test
    void aTwiceFailedSoleSourceStaysPlannable() {
        WorldFacts facts = new WorldFacts(
                        Map.of(DEEPSLATE, 8),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Set.of(Station.CRAFTING_TABLE.noun()),
                        false,
                        true)
                .withAttemptedSources(Map.of(DEEPSLATE, 2));
        ObtainPlan plan = ObtainPlanner.plan(
                STONE_PICKAXE,
                1,
                Map.of(STICK, 2, WOODEN_PICKAXE, 1),
                bookWithTwoStoneMaterials(),
                sourcesWithTwoStoneMaterials(),
                facts);

        assertTrue(plan.ok(), plan.missing().toString());
        assertTrue(
                plan.steps().stream()
                        .filter(ObtainStep.Mine.class::isInstance)
                        .map(ObtainStep.Mine.class::cast)
                        .anyMatch(mine -> mine.block().equals(DEEPSLATE)),
                "a failed source that is the only route must stay plannable: " + plan.steps());
    }

    // --- Tool life (TODO 162) ---

    private static int craftCount(ObtainPlan plan, String item) {
        return plan.steps().stream()
                .filter(step ->
                        step instanceof ObtainStep.Craft craft && craft.item().equals(item))
                .mapToInt(step -> ((ObtainStep.Craft) step).count())
                .sum();
    }

    private static final String WHITE_WOOL = "minecraft:white_wool";

    private static WorldFacts woolWorld(int whiteSheep, int blackSheep, boolean shears) {
        Map<String, Integer> mobs = new java.util.LinkedHashMap<>();
        mobs.put("minecraft:sheep", whiteSheep + blackSheep);
        Map<String, Integer> shearable = new java.util.LinkedHashMap<>();
        if (whiteSheep > 0) shearable.put("minecraft:sheep|white", whiteSheep);
        if (blackSheep > 0) shearable.put("minecraft:sheep|black", blackSheep);
        Map<String, Integer> inventory = shears
                ? Map.of("minecraft:shears", 1)
                : Map.of("minecraft:iron_ingot", 2, "minecraft:oak_planks", 3, STICK, 2);
        return new WorldFacts(
                        Map.of(OAK_LOG, 6),
                        mobs,
                        Map.of(),
                        Map.of(),
                        Set.of(Station.CRAFTING_TABLE.noun()),
                        false,
                        true)
                .withShearableNearby(shearable);
    }

    @Test
    void aWhiteWoolOrderShearsOnlyWhiteSheep() {
        ObtainPlan plan = plan(WHITE_WOOL, 2, Map.of("minecraft:shears", 1), woolWorld(3, 9, true));

        assertTrue(plan.ok(), plan.missing().toString());
        assertEquals(
                List.of(new ObtainStep.Shear("minecraft:sheep", 2, "white")),
                plan.steps(),
                plan.steps().toString());
    }

    @Test
    void blackSheepAreNotSupplyForWhiteWool() {
        ObtainPlan plan = plan(WHITE_WOOL, 2, Map.of("minecraft:shears", 1), woolWorld(0, 9, true));

        assertFalse(plan.ok(), plan.steps().toString());
        assertTrue(plan.missing().containsKey(WHITE_WOOL), plan.missing().toString());
    }

    @Test
    void aShearingOrderObtainsItsShearsFirst() {
        WorldFacts facts = woolWorld(2, 0, false);
        ObtainPlan plan =
                plan(WHITE_WOOL, 2, Map.of("minecraft:iron_ingot", 2, "minecraft:oak_planks", 3, STICK, 2), facts);

        assertTrue(plan.ok(), plan.missing().toString());
        assertTrue(hasCraft(plan, "minecraft:shears"), plan.steps().toString());
        assertTrue(
                indexOf(
                                plan,
                                step -> step instanceof ObtainStep.Craft made
                                        && made.item().equals("minecraft:shears"))
                        < indexOf(plan, step -> step instanceof ObtainStep.Shear),
                "the shears come before the sheep: " + plan.steps());
    }

    @Test
    void aShearingOrderWithNoWayToGetShearsReportsThePrerequisite() {
        ObtainPlan plan = plan(WHITE_WOOL, 2, Map.of(), woolWorld(2, 0, false));

        assertFalse(plan.ok(), plan.steps().toString());
        assertTrue(plan.missing().containsKey(WHITE_WOOL), plan.missing().toString());
    }

    @Test
    void aShornFlockIsNotSupply() {
        // The visible mob count still names two sheep, but the scan saw neither as ready to shear.
        WorldFacts facts = new WorldFacts(
                        Map.of(OAK_LOG, 6), Map.of("minecraft:sheep", 2), Map.of(), Map.of(), Set.of(), false, true)
                .withShearableNearby(Map.of());
        ObtainPlan plan = plan(WHITE_WOOL, 1, Map.of("minecraft:shears", 1), facts);

        assertFalse(plan.ok(), plan.steps().toString());
        assertTrue(plan.missing().containsKey(WHITE_WOOL), plan.missing().toString());
    }

    @Test
    void aWornPickaxeWithAFreshSpareCoversTheWholeSupply() {
        WorldFacts facts = world(Map.of(STONE, 40), false).withToolBlocks(Map.of(WOODEN_PICKAXE, 64));
        ObtainPlan plan = plan(COBBLESTONE, 40, Map.of(WOODEN_PICKAXE, 2), facts);

        assertTrue(plan.ok(), plan.missing().toString());
        assertEquals(0, craftCount(plan, WOODEN_PICKAXE), "a spare covers the job: " + plan.steps());
        assertEquals(1, plan.steps().size(), plan.steps().toString());
    }

    @Test
    void aNearlyWornPickaxePlansAReplacementBeforeTheTrip() {
        WorldFacts facts = worldWith(Set.of(Station.CRAFTING_TABLE.noun()), Map.of(STONE, 40), false)
                .withToolBlocks(Map.of(WOODEN_PICKAXE, 5));
        ObtainPlan plan = plan(COBBLESTONE, 40, Map.of(WOODEN_PICKAXE, 1, "minecraft:oak_planks", 3, STICK, 2), facts);

        assertTrue(plan.ok(), plan.missing().toString());
        assertEquals(1, craftCount(plan, WOODEN_PICKAXE), plan.steps().toString());
        int craft = indexOf(
                plan,
                step -> step instanceof ObtainStep.Craft made && made.item().equals(WOODEN_PICKAXE));
        int mine = indexOf(
                plan, step -> step instanceof ObtainStep.Mine dug && dug.block().equals(STONE));
        assertTrue(mine > craft, "the replacement comes before the trip: " + plan.steps());
    }

    @Test
    void aWornPickaxeWithNoMaterialForAReplacementLeavesTheTargetMissing() {
        WorldFacts facts = world(Map.of(STONE, 40), false).withToolBlocks(Map.of(WOODEN_PICKAXE, 5));
        ObtainPlan plan = plan(COBBLESTONE, 40, Map.of(WOODEN_PICKAXE, 1), facts);

        assertFalse(plan.ok());
        assertTrue(plan.missing().containsKey(COBBLESTONE), plan.missing().toString());
    }

    @Test
    void aLongJobPlansOnlyUpToTheToolCap() {
        WorldFacts facts = worldWith(Set.of(Station.CRAFTING_TABLE.noun()), Map.of(STONE, 400), false);
        ObtainPlan plan = plan(COBBLESTONE, 400, Map.of("minecraft:oak_planks", 12, STICK, 8), facts);

        assertTrue(plan.ok(), plan.missing().toString());
        // A fresh wooden pickaxe breaks 59 blocks, so 400 would need seven; one plan arranges four.
        assertEquals(
                ToolCharge.MAX_PLANNED_TOOLS,
                craftCount(plan, WOODEN_PICKAXE),
                plan.steps().toString());
    }

    @Test
    void anUnmeasuredToolIsStillTreatedAsReady() {
        WorldFacts facts = world(Map.of(STONE, 40), false);
        ObtainPlan plan = plan(COBBLESTONE, 40, Map.of(WOODEN_PICKAXE, 1), facts);

        assertTrue(plan.ok(), plan.missing().toString());
        assertEquals(0, craftCount(plan, WOODEN_PICKAXE), "no measurement keeps the old readiness: " + plan.steps());
    }

    @Test
    void aTripAwayReservesToolLifeForTheApproach() {
        int blocks = 40;
        int withReserve = blocks + ToolCharge.APPROACH_RESERVE;

        ObtainPlan enough = plan(
                RAW_IRON,
                blocks,
                Map.of(STONE_PICKAXE, 1),
                world(Map.of(), true).withToolBlocks(Map.of(STONE_PICKAXE, withReserve)));
        assertTrue(enough.ok(), enough.missing().toString());
        assertEquals(0, craftCount(enough, STONE_PICKAXE), enough.steps().toString());

        ObtainPlan shortByOne = plan(
                RAW_IRON,
                blocks,
                Map.of(STONE_PICKAXE, 1),
                world(Map.of(), true).withToolBlocks(Map.of(STONE_PICKAXE, withReserve - 1)));
        assertTrue(shortByOne.ok(), shortByOne.missing().toString());
        assertTrue(
                craftCount(shortByOne, STONE_PICKAXE) > 0,
                "the reserve is part of the tool need: " + shortByOne.steps());
    }

    /**
     * A cake returns its three buckets, so a second cake refills the same three instead of needing three more: the
     * plan buys nothing extra, and the milk for the second cake comes after the first craft that hands the buckets
     * back.
     */
    @Test
    void aReturnedContainerIsReusedByTheNextCraft() {
        Ingredient milk = Ingredient.of("minecraft:milk_bucket");
        FakeRecipeBook book = book().add(new Recipe(
                "test:cake",
                "minecraft:cake",
                1,
                List.of(
                        milk,
                        milk,
                        milk,
                        Ingredient.of("minecraft:sugar"),
                        Ingredient.of("minecraft:egg"),
                        Ingredient.of("minecraft:wheat")),
                List.of("minecraft:bucket", "minecraft:bucket", "minecraft:bucket", "", "", ""),
                Station.CRAFTING_TABLE,
                0));

        ObtainPlan plan = ObtainPlanner.plan(
                "minecraft:cake",
                2,
                Map.of("minecraft:bucket", 3, "minecraft:sugar", 2, "minecraft:egg", 2, "minecraft:wheat", 6),
                book,
                FakeSourceBook.vanillaLike(),
                world(Map.of(), Map.of("minecraft:cow", 6), Map.of(), false));

        assertTrue(plan.ok(), plan.missing().toString());
        int cakes = 0;
        int milked = 0;
        java.util.List<Integer> milkSteps = new java.util.ArrayList<>();
        java.util.List<Integer> cakeSteps = new java.util.ArrayList<>();
        for (int i = 0; i < plan.steps().size(); i++) {
            ObtainStep step = plan.steps().get(i);
            if (step instanceof ObtainStep.Craft craft && craft.item().equals("minecraft:cake")) {
                cakes += craft.count();
                cakeSteps.add(i);
            }
            if (step instanceof ObtainStep.Milk milkStep) {
                milked += milkStep.count();
                milkSteps.add(i);
            }
        }
        assertEquals(2, cakes, plan.steps().toString());
        assertEquals(6, milked, plan.steps().toString());
        assertEquals(2, milkSteps.size(), "the milk is split around the first cake: " + plan.steps());
        assertTrue(
                milkSteps.get(0) < cakeSteps.get(0) && cakeSteps.get(0) < milkSteps.get(1),
                "the buckets return before the second milking: " + plan.steps());
    }

    /**
     * A save between two crafts replans from the live bag, where the first craft already handed its buckets back.
     * The resumed order milks into those same buckets and never asks for another one.
     */
    @Test
    void anOrderInterruptedBetweenCraftsReplansFromTheReturnedContainers() {
        Ingredient milk = Ingredient.of("minecraft:milk_bucket");
        FakeRecipeBook book = book().add(new Recipe(
                "test:cake",
                "minecraft:cake",
                1,
                List.of(
                        milk,
                        milk,
                        milk,
                        Ingredient.of("minecraft:sugar"),
                        Ingredient.of("minecraft:egg"),
                        Ingredient.of("minecraft:wheat")),
                List.of("minecraft:bucket", "minecraft:bucket", "minecraft:bucket", "", "", ""),
                Station.CRAFTING_TABLE,
                0));

        ObtainPlan resumed = ObtainPlanner.plan(
                "minecraft:cake",
                1,
                Map.of("minecraft:bucket", 3, "minecraft:sugar", 1, "minecraft:egg", 1, "minecraft:wheat", 3),
                book,
                FakeSourceBook.vanillaLike(),
                world(Map.of(), Map.of("minecraft:cow", 3), Map.of(), false));

        assertTrue(resumed.ok(), resumed.missing().toString());
        assertTrue(
                resumed.steps().stream().noneMatch(step -> switch (step) {
                    case ObtainStep.Take take -> take.item().equals("minecraft:bucket");
                    case ObtainStep.Craft craft -> craft.item().equals("minecraft:bucket");
                    default -> false;
                }),
                "the resumed order refills the carried buckets: " + resumed.steps());
        assertEquals(
                1,
                resumed.steps().stream()
                        .filter(step -> step instanceof ObtainStep.Milk)
                        .count(),
                resumed.steps().toString());
    }
}
