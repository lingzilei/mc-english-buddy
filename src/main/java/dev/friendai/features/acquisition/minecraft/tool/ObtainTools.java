package dev.friendai.features.acquisition.minecraft.tool;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.acquisition.ObtainOptions;
import dev.friendai.features.acquisition.ObtainPlan;
import dev.friendai.features.acquisition.ObtainPlanner;
import dev.friendai.features.acquisition.ObtainText;
import dev.friendai.features.acquisition.SearchScope;
import dev.friendai.features.acquisition.TradingContext;
import dev.friendai.features.acquisition.WorldFacts;
import dev.friendai.features.acquisition.minecraft.ObtainSubtaskFactory;
import dev.friendai.features.acquisition.minecraft.search.DropIndex;
import dev.friendai.features.acquisition.minecraft.search.WorldScan;
import dev.friendai.features.acquisition.minecraft.task.BatchObtainTask;
import dev.friendai.features.acquisition.minecraft.task.ObtainCheckpoints;
import dev.friendai.features.acquisition.minecraft.task.ObtainTask;
import dev.friendai.features.crafting.CraftPlanner;
import dev.friendai.features.crafting.minecraft.RecipeIndex;
import dev.friendai.features.trading.TradeAuthority;
import dev.friendai.features.trading.TraderRecord;
import dev.friendai.server.execution.tools.FeatureToolContributor;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import dev.friendai.task.TaskContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;

/** Getting an item by any means, and explaining the plan before committing to it. */
public final class ObtainTools implements FeatureToolContributor {
    /** One delivery may need a full owner stack and a full reserve in the same acquisition. */
    public static final int MAX_ITEM_COUNT = 128;
    /**
     * A fresh companion has looked at little, so with exploring off a block in plain view still counts as missing; a
     * live "get some stone" failed that way when a plan turned it off without being asked to.
     */
    private static final String EXPLORE = "Default true: look around, search further away and dig down when a resource"
            + " is not known yet. Set false only when the player forbids leaving this spot; with false, anything the"
            + " companion has not seen yet counts as missing.";

    private final ObtainSubtaskFactory subtaskFactory;

    public ObtainTools(ObtainSubtaskFactory subtaskFactory) {
        this.subtaskFactory = subtaskFactory;
    }

    @Override
    public void register(FeatureToolRegistry registry) {
        JsonObject schema = SchemaBuilder.object()
                .string(
                        "item",
                        "Item id like minecraft:iron_pickaxe; tags are not accepted. For a crafting goal, request the finished item so the acquisition planner computes its ingredients.")
                .integer("count", "How many to get", 1, MAX_ITEM_COUNT)
                .bool("use_containers", "Allow taking items from nearby chests and barrels")
                .bool("explore", EXPLORE)
                .enumeration("scope", "Search budget", "local", "expedition")
                .required("item", "count")
                .build();
        TaskToolDefinition obtain = new TaskToolDefinition(
                        "obtain_item",
                        "Get an item by any means: take it from nearby chests, mine, hunt, farm, smelt and craft, making the tools needed on the way, and explore if a resource is not nearby. For a crafting goal, request the finished item instead of hand-counting plank, stick or log ingredients; the planner computes the chain and replans from the live inventory after every step. It can use any recipe-compatible nearby log for wood ingredients. Use a specific log id only when the player named that species. For several items that share materials, use obtain_items so the raw materials are gathered once. When the player asks you to bring or fetch an item for them, it is not delivered until you hand it over: queue obtain_item and then give_items to that player in one queue_add. Ask for what the block drops: plain \"stone\" or \"rock\" from a player means minecraft:cobblestone (minecraft:stone is the smelted block), and iron or gold ore means minecraft:raw_iron or minecraft:raw_gold (the ore block itself needs Silk Touch).",
                        schema,
                        (c, a) -> new ObtainTask(
                                itemId(a.get("item").getAsString()),
                                a.get("count").getAsInt(),
                                ObtainOptions.useContainers(a),
                                ObtainOptions.explore(a),
                                subtaskFactory),
                        (c, caller, a) -> callerObtain(c, caller, a, subtaskFactory),
                        true,
                        AccessLevel.TRUSTED,
                        TaskToolDefinition.QueueTraits.DEFAULT,
                        true,
                        true,
                        metadata("obtain_item"))
                .withCheckpoint(
                        ObtainTask.TYPE,
                        (state, context) -> ObtainCheckpoints.obtain(
                                state, context, subtaskFactory, ObtainCheckpoints::currentTrading));
        registry.registerTask(obtain);
        JsonObject itemsSchema = SchemaBuilder.object()
                .string("item", "Item id like minecraft:stone_pickaxe")
                .integer("count", "How many to get", 1, 64)
                .required("item", "count")
                .build();
        JsonObject batchSchema = SchemaBuilder.object()
                .array("items", "Finished items to get together", itemsSchema, 1, CraftPlanner.MAX_TARGETS)
                .bool("use_containers", "Allow taking items from nearby chests and barrels")
                .bool("explore", EXPLORE)
                .enumeration("scope", "Search budget", "local", "expedition")
                .required("items")
                .build();
        TaskToolDefinition batch = new TaskToolDefinition(
                        "obtain_items",
                        "Get several finished items together. Computes every raw material the set needs, obtains all of it once, then crafts the items; a material shared by several items is gathered once. For an owner order, include both the owner's share and what the companion must keep in each count, then queue one strict give_items step per owner item. Example: {\"items\":[{\"item\":\"minecraft:stone_pickaxe\",\"count\":2},{\"item\":\"minecraft:stone_axe\",\"count\":2}]}; the single-item form {\"item\":\"minecraft:cobblestone\",\"count\":36} is accepted too.",
                        batchSchema,
                        (c, a) -> new BatchObtainTask(
                                targets(a), ObtainOptions.useContainers(a), ObtainOptions.explore(a), subtaskFactory),
                        (c, caller, a) -> callerObtainItems(c, caller, a, subtaskFactory),
                        true,
                        AccessLevel.TRUSTED,
                        TaskToolDefinition.QueueTraits.DEFAULT,
                        true,
                        true,
                        metadata("obtain_items"))
                .withNormalizer(ObtainTools::normalizeBatchArguments)
                .withCheckpoint(
                        BatchObtainTask.TYPE,
                        (state, context) -> ObtainCheckpoints.batch(
                                state, context, subtaskFactory, ObtainCheckpoints::currentTrading));
        registry.registerTask(batch);
        registry.registerTool(
                new Tool<>() {
                    @Override
                    public String name() {
                        return "plan_obtain";
                    }

                    @Override
                    public String description() {
                        return "Show how the companion would get an item from here, step by step, without doing it. For a crafting goal, preview the finished item instead of guessing ingredient counts. Recipe-compatible nearby logs are interchangeable; request a specific log only when the player named that species.";
                    }

                    @Override
                    public JsonObject schema() {
                        return SchemaBuilder.object()
                                .string(
                                        "item",
                                        "Item id like minecraft:iron_pickaxe; tags are not accepted. For a crafting goal, request the finished item so the acquisition planner computes its ingredients.")
                                .integer("count", "How many to get", 1, 64)
                                .bool("use_containers", "Allow taking items from nearby chests and barrels")
                                .bool("explore", EXPLORE)
                                .enumeration("scope", "Search budget", "local", "expedition")
                                .required("item")
                                .build();
                    }

                    @Override
                    public AccessLevel minAccess() {
                        return AccessLevel.TRUSTED;
                    }

                    @Override
                    public ToolResult execute(CompanionEntity c, JsonObject a) {
                        // A direct call has no caller, so it can authorize no more than a local search.
                        return preview(c, null, a);
                    }

                    @Override
                    public ToolResult execute(CompanionEntity c, Caller caller, JsonObject a) {
                        return preview(c, caller, a);
                    }

                    private ToolResult preview(CompanionEntity c, Caller caller, JsonObject a) {
                        String item = itemId(a.get("item").getAsString());
                        int count = a.has("count") && !a.get("count").isJsonNull()
                                ? a.get("count").getAsInt()
                                : 1;
                        // The preview asks the same question the execution path does, so the scope it names is
                        // the one that will run, and an unauthorized expedition is refused here too.
                        SearchOptions options = searchOptions(c, caller, a);
                        return ToolResult.ok(planText(c, item, count, options));
                    }
                },
                metadata("plan_obtain"));
    }

    private static ObtainTask callerObtain(
            CompanionEntity companion, Caller caller, JsonObject args, ObtainSubtaskFactory subtaskFactory) {
        SearchOptions options = searchOptions(companion, caller, args);
        return new ObtainTask(
                itemId(args.get("item").getAsString()),
                args.get("count").getAsInt(),
                options.useContainers(),
                options.explore(),
                ObtainTask.DEFAULT_MAX_STEPS,
                Math.max(ObtainTask.DEFAULT_MAX_TICKS, options.ticks()),
                options.radius(),
                ObtainTask.DEFAULT_EXPLORE_BLOCKS,
                options.ticks(),
                options.scope(),
                caller,
                options.trading(),
                subtaskFactory);
    }

    private static BatchObtainTask callerObtainItems(
            CompanionEntity companion, Caller caller, JsonObject args, ObtainSubtaskFactory subtaskFactory) {
        SearchOptions options = searchOptions(companion, caller, args);
        return new BatchObtainTask(
                targets(args),
                options.useContainers(),
                options.explore(),
                BatchObtainTask.DEFAULT_MAX_CHILDREN,
                Math.max(BatchObtainTask.DEFAULT_MAX_TICKS, options.ticks()),
                options.radius(),
                BatchObtainTask.DEFAULT_EXPLORE_BLOCKS,
                options.ticks(),
                options.scope(),
                caller,
                options.trading(),
                subtaskFactory);
    }

    /**
     * Accepts the documented single-item alias for {@code obtain_items}: {@code item} with an optional {@code count}
     * becomes one entry of {@code items}. The canonical {@code items} form is returned untouched.
     */
    static JsonObject normalizeBatchArguments(JsonObject args) {
        if (args == null || args.has("items") || !args.has("item")) {
            return args;
        }
        JsonObject entry = new JsonObject();
        entry.add("item", args.get("item"));
        if (args.has("count") && !args.get("count").isJsonNull()) {
            entry.add("count", args.get("count"));
        } else {
            entry.addProperty("count", 1);
        }
        JsonObject normalized = args.deepCopy();
        normalized.remove("item");
        normalized.remove("count");
        JsonArray items = new JsonArray();
        items.add(entry);
        normalized.add("items", items);
        return normalized;
    }

    /** The finished items of an {@code obtain_items} call, in the order the model asked for them. */
    private static List<CraftPlanner.Target> targets(JsonObject args) {
        JsonElement raw = args.get("items");
        if (raw == null
                || !raw.isJsonArray()
                || raw.getAsJsonArray().isEmpty()
                || raw.getAsJsonArray().size() > CraftPlanner.MAX_TARGETS) {
            throw new IllegalArgumentException("items must have 1 to " + CraftPlanner.MAX_TARGETS + " entries");
        }
        List<CraftPlanner.Target> targets = new ArrayList<>();
        for (JsonElement element : raw.getAsJsonArray()) {
            if (!element.isJsonObject()) {
                throw new IllegalArgumentException("items must have 1 to " + CraftPlanner.MAX_TARGETS + " entries");
            }
            JsonObject entry = element.getAsJsonObject();
            JsonElement item = entry.get("item");
            if (item == null || item.isJsonNull()) {
                throw new IllegalArgumentException("every item needs an item id");
            }
            int count = entry.has("count") && !entry.get("count").isJsonNull()
                    ? entry.get("count").getAsInt()
                    : 1;
            targets.add(new CraftPlanner.Target(itemId(item.getAsString()), count));
        }
        return targets;
    }

    /** The search budget and trading scope one acquisition call asked for. */
    private record SearchOptions(
            boolean useContainers, boolean explore, String scope, int radius, int ticks, TradingContext trading) {}

    private static SearchOptions searchOptions(CompanionEntity companion, Caller caller, JsonObject args) {
        boolean owner = caller != null && caller.access() == AccessLevel.OWNER;
        TaskContext context = taskContext(companion);
        SearchScope scope = SearchScope.resolve(
                args.has("scope") && !args.get("scope").isJsonNull()
                        ? args.get("scope").getAsString()
                        : SearchScope.LOCAL,
                owner,
                context.resourceSearchSettings());
        int radius = scope.radius();
        int ticks = scope.ticks();
        return new SearchOptions(
                ObtainOptions.useContainers(args),
                ObtainOptions.explore(args),
                scope.token(),
                radius,
                ticks,
                trading(companion, caller));
    }

    /**
     * The owner's current trade authority for one acquisition: the offers the authority still permits, the budget it
     * allows and the pricing actor. Null when trading is not available to this caller, so a reloaded order trades only
     * under a scope that still exists.
     */
    public static TradingContext trading(CompanionEntity companion, Caller caller) {
        if (companion == null
                || caller == null
                || caller.access() != AccessLevel.OWNER
                || caller.uuid() == null
                || caller.tradingScope() == null) {
            return null;
        }
        TaskContext context = taskContext(companion);
        TradeAuthority authority = context.tradeAuthorityFor(caller.uuid());
        var budget = authority.budgetFor(caller.tradingScope()).orElse(null);
        if (budget == null) {
            return null;
        }
        List<TraderRecord> eligible = context.tradeBook(caller.uuid()).snapshot().traders().stream()
                .map(trader -> {
                    var offers = trader.offers().stream()
                            .filter(offer -> authority.permitsPayment(caller.tradingScope(), offer.fingerprint()))
                            .toList();
                    return new TraderRecord(
                            trader.id(),
                            trader.entityType(),
                            trader.dimension(),
                            trader.x(),
                            trader.y(),
                            trader.z(),
                            trader.label(),
                            trader.profession(),
                            trader.level(),
                            trader.firstSeen(),
                            trader.lastSeen(),
                            trader.offersSeen(),
                            trader.revision(),
                            trader.status(),
                            offers);
                })
                .filter(trader -> !trader.offers().isEmpty())
                .toList();
        if (eligible.isEmpty()) {
            return null;
        }
        return new TradingContext(
                caller.tradingScope(),
                eligible,
                budget,
                companion.hands().player().getUUID(),
                ((ServerLevel) companion.level()).getServer().overworld().getGameTime());
    }

    private static String planText(CompanionEntity companion, String item, int count, SearchOptions options) {
        ServerLevel level = (ServerLevel) companion.level();
        Map<String, Integer> inventory = inventoryMap(companion);
        WorldFacts world = WorldScan.scan(
                taskContext(companion), WorldScan.BLOCK_RADIUS, options.useContainers(), options.explore());
        ObtainPlan plan = ObtainPlanner.plan(
                item, count, inventory, RecipeIndex.of(level), DropIndex.of(level), world, options.trading());
        if (!plan.actionable()) {
            return ObtainText.failureText(plan, item, count, !options.explore())
                    + ObtainText.scopeNote(options.scope(), options.radius(), options.ticks());
        }
        return ObtainText.previewText(plan, item, count, inventory, options.scope(), options.radius(), options.ticks());
    }

    private static TaskContext taskContext(CompanionEntity companion) {
        return new TaskContext(companion, (ServerLevel) companion.level());
    }

    private static ToolMeta metadata(String name) {
        String hint = switch (name) {
            case "obtain_item" ->
                "- To get an item you don't have, prefer obtain_item over long hand-written plans; use plan_obtain to explain what it will take.\n"
                        + "- In creative mode, obtain_item can supply a registered item directly for an authorized owner.\n"
                        + "- For several items that share materials, use obtain_items so the raw materials are gathered once.";
            case "obtain_items" ->
                "- For a set of items that share materials, use one obtain_items batch with the owner share plus"
                        + " retained share in each count; then add one strict give_items step per owner item.";
            default -> "";
        };
        return new ToolMeta(name, ToolGroup.OBTAIN, false, hint, List.of(), Cost.HIGH);
    }

    private static String itemId(String text) {
        Identifier id = Identifier.tryParse(text.strip());
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
            throw new IllegalArgumentException("unknown item: " + text);
        }
        return id.toString();
    }

    private static Map<String, Integer> inventoryMap(CompanionEntity companion) {
        Map<String, Integer> items = new LinkedHashMap<>();
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            account(items, companion.inventory().getItem(slot));
        }
        account(items, companion.getMainHandItem());
        return items;
    }

    private static void account(Map<String, Integer> items, ItemStack stack) {
        if (!stack.isEmpty()) {
            items.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount(), Integer::sum);
        }
    }
}
