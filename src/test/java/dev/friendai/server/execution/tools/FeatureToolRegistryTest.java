package dev.friendai.server.execution.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolCatalog;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolRegistry;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.acquisition.minecraft.tool.ObtainTools;
import dev.friendai.features.acquisition.minecraft.tool.ResourceTools;
import dev.friendai.features.construction.minecraft.tool.ConstructionTools;
import dev.friendai.features.cooking.minecraft.tool.CookingTools;
import dev.friendai.features.crafting.CraftPlanner;
import dev.friendai.features.crafting.minecraft.tool.CraftingTools;
import dev.friendai.features.farming.minecraft.tool.FarmingTools;
import dev.friendai.features.interaction.minecraft.task.WaitTask;
import dev.friendai.features.interaction.minecraft.tool.BodyTools;
import dev.friendai.features.interaction.minecraft.tool.InteractionTools;
import dev.friendai.features.inventory.minecraft.tool.InventoryTools;
import dev.friendai.features.inventory.minecraft.tool.StorageTools;
import dev.friendai.features.mining.minecraft.tool.GatheringTools;
import dev.friendai.features.navigation.minecraft.tool.MovementTools;
import dev.friendai.features.navigation.minecraft.tool.RelativeMovementTools;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FeatureToolRegistryTest {
    @Test
    void navigationContributionsKeepRuntimeTaskAndCatalogNamesAligned() {
        ToolRegistry<CompanionEntity> tools = new ToolRegistry<>();
        FeatureToolRegistry registry = new FeatureToolRegistry(tools, FeatureToolRegistryTest::taskTool);
        new MovementTools().register(registry);
        new RelativeMovementTools().register(registry);

        Set<String> expectedNames = Set.of(
                "follow_player",
                "stay",
                "go_to",
                "travel_through_portal",
                "jump",
                "set_pace",
                "step",
                "back_away",
                "approach",
                "circle");
        Set<String> runtimeNames =
                tools.specs().stream().map(spec -> spec.name()).collect(java.util.stream.Collectors.toSet());
        Set<String> metadataNames = registry.catalogMetadata().stream()
                .map(meta -> meta.name())
                .collect(java.util.stream.Collectors.toSet());

        assertEquals(expectedNames, runtimeNames);
        assertEquals(expectedNames, metadataNames);
        assertEquals(
                expectedNames.stream()
                        .filter(name -> !name.equals("set_pace"))
                        .collect(java.util.stream.Collectors.toSet()),
                registry.taskDefinitions().keySet());
        assertEquals(registry.taskDefinitions().keySet(), registry.restorableTaskNames());
        assertEquals("follow", registry.taskDefinitions().get("follow_player").checkpointType());
        assertEquals("stay", registry.taskDefinitions().get("stay").checkpointType());
        assertEquals("go_to", registry.taskDefinitions().get("go_to").checkpointType());
        assertEquals(
                Set.of("go_to", "jump", "step", "back_away", "approach", "circle"),
                registry.taskDefinitions().values().stream()
                        .filter(TaskToolDefinition::plannable)
                        .map(TaskToolDefinition::name)
                        .collect(java.util.stream.Collectors.toSet()));

        ToolCatalog catalog = ToolCatalog.defaults();
        for (var metadata : registry.catalogMetadata()) {
            assertEquals(catalog.meta(metadata.name()).orElseThrow(), metadata);
        }
    }

    @Test
    void interactionContributionsKeepRuntimeTaskAndCatalogNamesAligned() {
        ToolRegistry<CompanionEntity> tools = new ToolRegistry<>();
        FeatureToolRegistry registry = new FeatureToolRegistry(tools, FeatureToolRegistryTest::taskTool);
        new BodyTools().register(registry);
        new InteractionTools().register(registry);

        Set<String> expectedNames = Set.of(
                "look_at",
                "point_at",
                "turn",
                "sneak",
                "emote",
                "sit",
                "stand",
                "wait",
                "swap_hands",
                "set_idle_behavior",
                "set_follow_distance",
                "interact_entity",
                "mount",
                "dismount",
                "use_block");
        Set<String> taskNames = Set.of("turn", "emote", "sit", "wait", "interact_entity", "mount", "use_block");
        Set<String> plannableNames = Set.of("turn", "emote", "wait", "interact_entity", "mount", "use_block");
        Set<String> runtimeNames =
                tools.specs().stream().map(spec -> spec.name()).collect(java.util.stream.Collectors.toSet());
        Set<String> metadataNames = registry.catalogMetadata().stream()
                .map(meta -> meta.name())
                .collect(java.util.stream.Collectors.toSet());

        assertEquals(expectedNames, runtimeNames);
        assertEquals(expectedNames, metadataNames);
        assertEquals(taskNames, registry.taskDefinitions().keySet());
        assertEquals(taskNames, registry.restorableTaskNames());
        assertEquals(
                plannableNames,
                registry.taskDefinitions().values().stream()
                        .filter(TaskToolDefinition::plannable)
                        .map(TaskToolDefinition::name)
                        .collect(java.util.stream.Collectors.toSet()));

        ToolCatalog catalog = ToolCatalog.defaults();
        for (var metadata : registry.catalogMetadata()) {
            assertEquals(catalog.meta(metadata.name()).orElseThrow(), metadata);
        }
    }

    @Test
    void inventoryContributionsKeepRuntimeTaskAndCatalogNamesAligned() {
        ToolRegistry<CompanionEntity> tools = new ToolRegistry<>();
        FeatureToolRegistry registry = new FeatureToolRegistry(tools, FeatureToolRegistryTest::taskTool);
        new InventoryTools().register(registry);
        new StorageTools(dev.friendai.features.inventory.minecraft.storage.StorageAccess.UNAVAILABLE)
                .register(registry);

        Set<String> expectedNames = Set.of(
                "get_inventory",
                "give_items",
                "drop_items",
                "pickup_items",
                "equip_item",
                "throw_item",
                "store_items",
                "take_items",
                "check_container",
                "check_containers",
                "deposit_items",
                "find_stored_item",
                "move_items");
        Set<String> taskNames = Set.of(
                "give_items",
                "drop_items",
                "pickup_items",
                "equip_item",
                "throw_item",
                "store_items",
                "take_items",
                "check_container",
                "check_containers",
                "deposit_items",
                "move_items");
        Set<String> runtimeNames =
                tools.specs().stream().map(spec -> spec.name()).collect(java.util.stream.Collectors.toSet());
        Set<String> metadataNames = registry.catalogMetadata().stream()
                .map(meta -> meta.name())
                .collect(java.util.stream.Collectors.toSet());

        assertEquals(expectedNames, runtimeNames);
        assertEquals(expectedNames, metadataNames);
        assertEquals(taskNames, registry.taskDefinitions().keySet());
        assertEquals(taskNames, registry.restorableTaskNames());
        assertEquals("move_items", registry.taskDefinitions().get("move_items").checkpointType());
        assertEquals(
                taskNames,
                registry.taskDefinitions().values().stream()
                        .filter(TaskToolDefinition::plannable)
                        .map(TaskToolDefinition::name)
                        .collect(java.util.stream.Collectors.toSet()));

        ToolCatalog catalog = ToolCatalog.defaults();
        for (var metadata : registry.catalogMetadata()) {
            assertMetadataContract(catalog, metadata);
        }
    }

    @Test
    void resourceConstructionCraftingCookingAndFarmingContributionsStayAligned() {
        ToolRegistry<CompanionEntity> tools = new ToolRegistry<>();
        FeatureToolRegistry registry = new FeatureToolRegistry(tools, FeatureToolRegistryTest::taskTool);
        var subtaskFactory = new MinecraftObtainSubtaskFactory();
        List.of(
                        new GatheringTools(() -> 16, () -> 16),
                        new ObtainTools(subtaskFactory),
                        new ResourceTools(subtaskFactory),
                        new ConstructionTools(subtaskFactory::createForBuild),
                        new CraftingTools(),
                        new CookingTools(subtaskFactory),
                        new FarmingTools())
                .forEach(contributor -> contributor.register(registry));

        Set<String> expectedNames = Set.of(
                "fell_tree",
                "mine_blocks",
                "mine_block_at",
                "obtain_item",
                "obtain_items",
                "plan_obtain",
                "search_resource",
                "find_target",
                "find_structure",
                "search_structure",
                "search_hint",
                "known_resources",
                "place_block",
                "light_area",
                "clear_area",
                "blueprint_help",
                "preview_structure",
                "build_structure",
                "save_blueprint",
                "list_blueprints",
                "build_special",
                "plan_special",
                "craft_item",
                "get_recipe",
                "smelt_items",
                "cook_food",
                "collect_smelted",
                "farm",
                "plan_farm",
                "tend_farm",
                "use_bonemeal");
        Set<String> runtimeNames =
                tools.specs().stream().map(spec -> spec.name()).collect(java.util.stream.Collectors.toSet());
        Set<String> metadataNames = registry.catalogMetadata().stream()
                .map(meta -> meta.name())
                .collect(java.util.stream.Collectors.toSet());

        assertEquals(expectedNames, runtimeNames);
        assertEquals(expectedNames, metadataNames);
        assertEquals(
                registry.taskDefinitions().values().stream()
                        .filter(TaskToolDefinition::restorable)
                        .map(TaskToolDefinition::name)
                        .collect(java.util.stream.Collectors.toSet()),
                registry.restorableTaskNames());
        assertEquals(
                AccessLevel.TRUSTED,
                registry.taskDefinitions().get("obtain_item").minAccess());
        assertEquals(
                List.of("local", "expedition"),
                registry
                        .taskDefinitions()
                        .get("obtain_item")
                        .schema()
                        .getAsJsonObject("properties")
                        .getAsJsonObject("scope")
                        .getAsJsonArray("enum")
                        .asList()
                        .stream()
                        .map(value -> value.getAsString())
                        .toList());
        TaskToolDefinition batch = registry.taskDefinitions().get("obtain_items");
        assertEquals(AccessLevel.TRUSTED, batch.minAccess());
        assertTrue(batch.restorable(), "a batch job survives a restart");
        assertEquals(
                List.of("local", "expedition"),
                batch
                        .schema()
                        .getAsJsonObject("properties")
                        .getAsJsonObject("scope")
                        .getAsJsonArray("enum")
                        .asList()
                        .stream()
                        .map(value -> value.getAsString())
                        .toList());
        var items = batch.schema().getAsJsonObject("properties").getAsJsonObject("items");
        assertEquals(1, items.get("minItems").getAsInt());
        assertEquals(CraftPlanner.MAX_TARGETS, items.get("maxItems").getAsInt());

        ToolCatalog catalog = ToolCatalog.defaults();
        for (var metadata : registry.catalogMetadata()) {
            assertMetadataContract(catalog, metadata);
        }
        String guidance = registry.catalogMetadata().stream()
                .filter(meta -> meta.name().equals("obtain_items"))
                .findFirst()
                .orElseThrow()
                .whenToUse();
        for (String concept : List.of("owner share", "retained share", "count", "strict", "give_items")) {
            assertTrue(guidance.contains(concept), "missing acquisition guidance for " + concept);
        }
    }

    private static void assertMetadataContract(ToolCatalog catalog, ToolMeta actual) {
        ToolMeta expected = catalog.meta(actual.name()).orElseThrow();
        assertEquals(expected.group(), actual.group(), actual.name());
        assertEquals(expected.core(), actual.core(), actual.name());
        assertEquals(expected.cost(), actual.cost(), actual.name());
        assertEquals(expected.requires(), actual.requires(), actual.name());
        assertEquals(expected.whenToUse().isBlank(), actual.whenToUse().isBlank(), actual.name());
    }

    @Test
    void aTaskContributesItsOwnCheckpointAndDuplicateTypesAreRejected() {
        ToolRegistry<CompanionEntity> tools = new ToolRegistry<>();
        FeatureToolRegistry registry = new FeatureToolRegistry(tools, FeatureToolRegistryTest::taskTool);
        TaskToolDefinition custom = new TaskToolDefinition(
                        "custom_restorable",
                        "A test-only restorable task.",
                        new JsonObject(),
                        (companion, args) -> new WaitTask(5),
                        false,
                        new ToolMeta("custom_restorable", ToolGroup.CORE, false, "", List.of(), Cost.LOW))
                .withCheckpoint("custom_checkpoint", (state, context) -> Optional.empty());

        registry.registerTask(custom);

        assertEquals("custom_checkpoint", custom.checkpointType());
        TaskToolDefinition duplicate = new TaskToolDefinition(
                        "other_restorable",
                        "Another test-only restorable task.",
                        new JsonObject(),
                        (companion, args) -> new WaitTask(5),
                        false,
                        new ToolMeta("other_restorable", ToolGroup.CORE, false, "", List.of(), Cost.LOW))
                .withCheckpoint("custom_checkpoint", (state, context) -> Optional.empty());
        assertThrows(IllegalArgumentException.class, () -> registry.registerTask(duplicate));
    }

    @Test
    void duplicateFeatureTaskNameIsRejected() {
        FeatureToolRegistry registry = new FeatureToolRegistry(new ToolRegistry<>(), FeatureToolRegistryTest::taskTool);
        MovementTools contributor = new MovementTools();
        contributor.register(registry);

        IllegalArgumentException duplicate = assertThrows(IllegalArgumentException.class, () -> {
            TaskToolDefinition definition = registry.taskDefinitions().get("go_to");
            registry.registerTask(definition);
        });

        assertEquals("Tool already registered: go_to", duplicate.getMessage());
        assertTrue(registry.taskDefinitions().containsKey("go_to"));
    }

    private static Tool<CompanionEntity> taskTool(TaskToolDefinition definition) {
        return new Tool<>() {
            @Override
            public String name() {
                return definition.name();
            }

            @Override
            public String description() {
                return definition.description();
            }

            @Override
            public JsonObject schema() {
                return definition.schema();
            }

            @Override
            public AccessLevel minAccess() {
                return definition.minAccess();
            }

            @Override
            public ToolResult execute(CompanionEntity companion, JsonObject args) {
                return ToolResult.ok(definition.name());
            }
        };
    }
}
