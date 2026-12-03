package dev.friendai.server.execution.tools;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.queue.FailurePolicy;
import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.queue.HoldKey;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.execution.queue.JobState;
import dev.friendai.execution.queue.MergePolicy;
import dev.friendai.execution.queue.PlanCodec;
import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.execution.queue.PlanFingerprint;
import dev.friendai.execution.queue.PlanNode;
import dev.friendai.execution.queue.PlanOptions;
import dev.friendai.execution.queue.PlanPatch;
import dev.friendai.execution.queue.PlanPath;
import dev.friendai.execution.queue.QueueHold;
import dev.friendai.execution.queue.QueueOptimizer;
import dev.friendai.execution.queue.QueueText;
import dev.friendai.execution.queue.QueueTradeScope;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.ArgCoercion;
import dev.friendai.execution.tool.ArgValidator;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.QueueParser;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.server.creative.CreativeModeService;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.task.plan.PlanStepFactory;
import dev.friendai.task.plan.StepFactory;
import dev.friendai.task.queue.CompanionGuardFacts;
import dev.friendai.world.block.BlockMatcher;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;

/** LLM-facing queue operations. */
public final class QueueTools implements FeatureToolContributor {
    public static final String TRADING_SCOPE_ARG = dev.friendai.execution.queue.QueueTradeScope.ARG;
    private static final dev.friendai.execution.queue.QueueLimits LIMITS =
            dev.friendai.execution.queue.QueueLimits.DEFAULTS;
    /** The queue_edit actions that change exactly one job; a whole plan has its own paths. */
    private static final Set<String> JOB_ONLY_ACTIONS = Set.of("move", "update", "replace", "retry", "skip");

    private final QueueToolAccess access;

    public QueueTools(QueueToolAccess access) {
        this.access = Objects.requireNonNull(access);
    }

    @Override
    public void register(FeatureToolRegistry registry) {
        Map<String, TaskToolDefinition> all = new LinkedHashMap<>();
        registry.taskDefinitions().values().stream()
                .filter(TaskToolDefinition::plannable)
                .forEach(definition -> all.put(definition.name(), definition));
        JsonObject stepSchema = stepSchema(all);
        registry.registerTool(
                callerTool(
                        "queue_add",
                        "Add a durable multi-step plan. When an ordinary owner order needs new queued work and the available context is sufficient, include the whole plan and a short reply in the same response. If the planner already queued the work, use that plan instead of adding a duplicate. To link to a goal set in this owner turn, use the same objective text in set_goal and queue_add. To link an older goal, pass goal_id and its exact objective text. A later set_goal must pass the known plan id explicitly. Read queue_show when the queue context is insufficient for a safe decision; otherwise skip that round trip. queue_add validates the plan and returns errors; correct the arguments and retry instead of preflighting ordinary work with plan_validate. Use guards for world conditions and after only when priority changes must not bypass a dependency. Example: {\"goal\":\"One stone pickaxe\",\"steps\":[{\"tool\":\"obtain_item\",\"args\":\"{\\\"item\\\":\\\"minecraft:stone_pickaxe\\\",\\\"count\\\":1}\"}]}.",
                        SchemaBuilder.object()
                                .string("goal", "Short goal")
                                .integer("goal_id", "Owner goal this plan serves")
                                .array("steps", "Steps to run", stepSchema, 1, 64)
                                .integer("priority", "Default priority", -10, 10)
                                .enumeration("on_failure", "Default failure policy", "ask", "skip", "stop_plan")
                                .integer("time_limit_min", "Optional plan time limit; zero means none", 0, 1440)
                                .bool("optimize", "Merge adjacent compatible count steps")
                                .bool("auto_repair", "Allow bounded prerequisite insertion; false guarantees none")
                                .required("steps")
                                .build(),
                        AccessLevel.TRUSTED,
                        (c, caller, args) -> add(c, caller, args, all)),
                metadata("queue_add"));
        registry.registerTool(
                instantTool(
                        "plan_help",
                        "Explain the accepted conditional plan grammar and its limits.",
                        SchemaBuilder.object().build(),
                        AccessLevel.TRUSTED,
                        (c, args) -> ToolResult.ok(planHelp())),
                metadata("plan_help"));
        registry.registerTool(
                callerTool(
                        "plan_validate",
                        "Dry-run a structured plan with conditions or repeats without adding it to the queue. Use this for an explicit validation-only request or to inspect a complex tree without committing it. queue_add validates ordinary and structured plans itself; a plan about to be queued does not need a separate dry run.",
                        SchemaBuilder.object()
                                .array("steps", "Plan nodes to validate", stepSchema, 1, 64)
                                .bool("auto_repair", "Report repair consent the queue_add would carry")
                                .required("steps")
                                .build(),
                        AccessLevel.TRUSTED,
                        (c, caller, args) -> validateTool(
                                c,
                                args.getAsJsonArray("steps"),
                                caller,
                                all,
                                !args.has("auto_repair")
                                        || args.get("auto_repair").isJsonNull()
                                        || args.get("auto_repair").getAsBoolean())),
                metadata("plan_validate"));
        registry.registerTool(
                instantTool(
                        "queue_show",
                        "Show queued jobs, plan status, waiting reasons and archives.",
                        SchemaBuilder.object()
                                .integer("plan", "Optional plan id")
                                .integer("limit", "Maximum jobs", 1, 50)
                                .bool("include_done", "Include terminal jobs")
                                .build(),
                        AccessLevel.TRUSTED,
                        (c, args) -> {
                            Long plan = args.has("plan") ? args.get("plan").getAsLong() : null;
                            String text = QueueText.show(
                                    c.executionCoordinator().queue(),
                                    new CompanionGuardFacts(c),
                                    plan,
                                    args.has("limit") ? args.get("limit").getAsInt() : 20,
                                    args.has("include_done")
                                            && args.get("include_done").getAsBoolean());
                            return ToolResult.ok(
                                    plan == null
                                            ? text
                                            : text + "\nfingerprint "
                                                    + PlanFingerprint.of(
                                                            c.executionCoordinator()
                                                                    .queue(),
                                                            plan));
                        }),
                metadata("queue_show"));
        registry.registerTool(
                callerTool(
                        "queue_edit",
                        "Move, reprioritize, update, replace, retry, skip or cancel queued work. Update changes arguments only on a pending job; a failed job can be retried or replaced in place, keeping the rest of the plan. An update reaches the step that is already admitted: a later repeat iteration runs the plan as it was written. Check queue_show before adding work; do not queue a duplicate while a plan is active or waiting for a decision.",
                        SchemaBuilder.object()
                                .enumeration(
                                        "action",
                                        "Queue edit",
                                        "move",
                                        "priority",
                                        "update",
                                        "cancel",
                                        "retry",
                                        "skip",
                                        "replace",
                                        "optimize",
                                        "clear",
                                        "pause",
                                        "resume",
                                        "defer")
                                .integer("job", "Job id")
                                .integer("plan", "Plan id")
                                .integer("before", "Move before this job id")
                                .integer("priority", "Priority", -10, 10)
                                .string("args", "Replacement JSON arguments")
                                .string("reason", "Optional reason for pause or defer")
                                .integer("delay", "Deferral in queue ticks", 1, (int) QueueHold.MAX_DELAY_TICKS)
                                .array("steps", "Replacement steps", stepSchema, 1, 64)
                                .string("expected", "Fingerprint from queue_show; rejects a stale patch")
                                .required("action")
                                .build(),
                        AccessLevel.TRUSTED,
                        (c, caller, args) -> edit(c, caller, args, all)),
                metadata("queue_edit"));
        registry.registerTool(
                callerTool(
                        "plan_patch",
                        "Patch an unstarted structured plan at a node range, keeping its id and cursor. "
                                + "A started plan or an active frame is refused; the fingerprint must match.",
                        SchemaBuilder.object()
                                .integer("plan", "Queued plan id")
                                .string("expected", "Fingerprint from queue_show")
                                .string(
                                        "path",
                                        "Pending action path from queue_show, e.g. step 1 → then #1 or step 1 → repeat → step 2")
                                .string("route", "Parent route as comma-separated indices, empty for the root")
                                .integer("index", "First node index in the sequence", 0, 64)
                                .integer("remove", "How many nodes to remove", 0, 64)
                                .array("steps", "Replacement flat actions", stepSchema, 1, 64)
                                .required("plan", "steps")
                                .build(),
                        AccessLevel.TRUSTED,
                        (c, caller, args) -> patch(c, caller, args, all)),
                metadata("plan_patch"));
    }

    private static JsonObject stepSchema(Map<String, TaskToolDefinition> tools) {
        JsonObject schema = SchemaBuilder.object()
                .enumeration("tool", "Task tool", tools.keySet().toArray(String[]::new))
                .string("args", "JSON object arguments")
                .integer("priority", "Priority", -10, 10)
                .enumeration("on_unmet", "Guard behavior", "wait", "skip")
                .enumeration("on_failure", "Failure policy", "ask", "skip", "stop_plan")
                .integer("max_attempts", "Attempts", 1, 3)
                .build();
        JsonObject props = schema.getAsJsonObject("properties");
        JsonObject guard = new JsonObject();
        guard.addProperty("type", "object");
        JsonObject gp = new JsonObject();
        for (String n : List.of("type", "item", "block", "dimension", "weather", "station")) {
            JsonObject p = new JsonObject();
            p.addProperty("type", "string");
            gp.add(n, p);
        }
        for (String n : List.of(
                "count",
                "slots",
                "percent",
                "blocks",
                "radius",
                "points",
                "levels",
                "plan",
                "goal",
                "ticks",
                "distance",
                "x",
                "y",
                "z")) {
            JsonObject p = new JsonObject();
            p.addProperty("type", "integer");
            gp.add(n, p);
        }
        guard.add("properties", gp);
        JsonObject actionGuards = new JsonObject();
        actionGuards.addProperty("type", "array");
        actionGuards.add("items", guard);
        JsonObject conditionalWhen = new JsonObject();
        conditionalWhen.addProperty("type", "object");
        JsonObject when = new JsonObject();
        JsonArray whenShapes = new JsonArray();
        whenShapes.add(actionGuards);
        whenShapes.add(conditionalWhen);
        when.add("oneOf", whenShapes);
        props.add("when", when);
        JsonObject after = new JsonObject();
        after.addProperty("type", "array");
        JsonObject ai = new JsonObject();
        ai.addProperty("type", "integer");
        after.add("items", ai);
        props.add("after", after);
        JsonObject node = new JsonObject();
        node.addProperty("type", "object");
        JsonObject branches = new JsonObject();
        branches.addProperty("type", "array");
        JsonObject child = new JsonObject();
        child.addProperty("type", "object");
        branches.add("items", child);
        props.add("then", branches);
        props.add("else", branches.deepCopy());
        JsonObject repeat = new JsonObject();
        repeat.addProperty("type", "object");
        JsonObject repeatProps = new JsonObject();
        JsonObject body = branches.deepCopy();
        repeatProps.add("steps", body);
        repeatProps.add("until", node.deepCopy());
        JsonObject iterations = new JsonObject();
        iterations.addProperty("type", "integer");
        iterations.addProperty("minimum", 1);
        iterations.addProperty("maximum", 64);
        repeatProps.add("max_iterations", iterations);
        repeat.add("properties", repeatProps);
        props.add("repeat", repeat);
        return schema;
    }

    private ToolResult add(CompanionEntity c, Caller caller, JsonObject args, Map<String, TaskToolDefinition> all) {
        return addPlan(access, c, caller, args, all, true, Set.of());
    }
    /**
     * Queues a plan like {@code queue_add}. {@code linkGoal} false keeps the plan off the owner's goal board, and a
     * step whose tool is in {@code denied} refuses the whole plan.
     */
    public static ToolResult addPlan(
            QueueToolAccess access,
            CompanionEntity c,
            Caller caller,
            JsonObject args,
            Map<String, TaskToolDefinition> all,
            boolean linkGoal,
            java.util.Set<String> denied) {
        return addPlan(access, c, caller, args, all, linkGoal, denied, null);
    }

    /**
     * The same enqueue, running {@code recordStart} once the plan passed validation and just before it can start its
     * first job. A caller that owns a durable shift record writes it there, so the plan never starts before the shift.
     */
    public static ToolResult addPlan(
            QueueToolAccess access,
            CompanionEntity c,
            Caller caller,
            JsonObject args,
            Map<String, TaskToolDefinition> all,
            boolean linkGoal,
            java.util.Set<String> denied,
            Runnable recordStart) {
        return addPlan(access, c, caller, args, all, linkGoal, denied, recordStart, null);
    }

    /**
     * The same enqueue under an order the caller already resolved. A non-empty {@code order} is the one measurable
     * order this plan is admitted against, so a path that does not resolve it from a goal (the planner answering a
     * spoken order) applies exactly the rule {@code queue_add} applies.
     */
    public static ToolResult addPlan(
            QueueToolAccess access,
            CompanionEntity c,
            Caller caller,
            JsonObject args,
            Map<String, TaskToolDefinition> all,
            boolean linkGoal,
            java.util.Set<String> denied,
            Runnable recordStart,
            dev.friendai.agent.goal.OrderIntent order) {
        return addPlan(access, c, caller, args, all, linkGoal, denied, recordStart, order, null);
    }

    /**
     * The same enqueue, running {@code onQueued} with the new plan id inside the enqueue's own prepare step, after the
     * goal link and before the plan's first job can start. A caller that owns durable state about the plan (the shift
     * of a free-time activity, which must own a failure of its own first activation) records it there, so the queue's
     * synchronous start can never settle a plan its owner has not yet heard of.
     */
    public static ToolResult addPlan(
            QueueToolAccess access,
            CompanionEntity c,
            Caller caller,
            JsonObject args,
            Map<String, TaskToolDefinition> all,
            boolean linkGoal,
            java.util.Set<String> denied,
            Runnable recordStart,
            dev.friendai.agent.goal.OrderIntent order,
            java.util.function.LongConsumer onQueued) {
        JsonArray input = args.getAsJsonArray("steps");
        String forbidden = findDeniedTool(input, denied);
        if (forbidden != null)
            return ToolResult.error("Invalid plan: tool " + forbidden + " is not allowed in free time");
        Map<String, TaskToolDefinition> allowed = allowed(caller, all);
        var parsed = parsePlan(
                input, allowed, all.keySet(), c.serverSettings().tasks().queueMaxStepsPerAdd());
        if (!parsed.ok()) return ToolResult.error("Invalid plan: " + String.join("; ", parsed.errors()));
        String invalidGuard = validatePlanGuards(parsed.plan().nodes(), "");
        if (invalidGuard != null) return ToolResult.error("Invalid plan: " + invalidGuard);
        String goal = args.has("goal") ? args.get("goal").getAsString() : "";
        int priority = args.has("priority") ? args.get("priority").getAsInt() : 0;
        FailurePolicy policy = args.has("on_failure")
                ? QueueParser.policy(args.get("on_failure").getAsString()).orElse(null)
                : FailurePolicy.ASK;
        if (policy == null) return ToolResult.error("Invalid plan: on_failure must be ask, skip or stop_plan");
        long time = args.has("time_limit_min") ? args.get("time_limit_min").getAsLong() * 1200L : 0;
        PlanDefinition bound;
        try {
            bound = bindPlan(parsed.plan(), allowed, caller);
        } catch (IllegalArgumentException e) {
            return ToolResult.error("Invalid plan: " + e.getMessage());
        }
        if (containsCreativeSensitive(bound.nodes())
                && !CreativeModeService.mayStartWorldChangingTask(c, caller.uuid())) {
            return ToolResult.error(
                    "Creative mode is active; only its online operator owner can request world-changing tasks.");
        }
        // A tree whose conditions skip every step right now would finish at once and report success with nothing
        // done, while the model (or the planner's caller) believes the work is under way.
        if (!allActions(bound.nodes()) && finishesIdle(c, bound)) {
            return ToolResult.error("Invalid plan: with the companion's current state every condition skips its"
                    + " steps, so the plan would finish at once without doing anything. If the request is already"
                    + " done, say so; otherwise add the branch that runs now (an else) or queue the steps without a"
                    + " condition.");
        }
        boolean optimize = args.has("optimize") && args.get("optimize").getAsBoolean();
        boolean autoRepair = !args.has("auto_repair")
                || args.get("auto_repair").isJsonNull()
                || args.get("auto_repair").getAsBoolean();
        java.util.Optional<dev.friendai.agent.goal.Goal> selected;
        boolean freshOrder;
        try {
            Long goalId = args.has("goal_id") && !args.get("goal_id").isJsonNull()
                    ? args.get("goal_id").getAsLong()
                    : null;
            selected = linkGoal ? access.goalForPlan(c, caller, goalId) : java.util.Optional.empty();
            freshOrder = goalId == null;
        } catch (IllegalArgumentException invalidGoal) {
            return ToolResult.error("Invalid plan: " + invalidGoal.getMessage());
        }
        if (selected.isPresent() && !selected.get().text().strip().equalsIgnoreCase(goal.strip())) {
            if (args.has("goal_id"))
                return ToolResult.error("Invalid plan: use the exact objective of the selected goal");
        }
        var goalToAttach = selected.filter(chosen -> chosen.text().strip().equalsIgnoreCase(goal.strip()));
        // One admission rule for every path that queues an owner's order: the order is the goal's own stored order
        // when the plan links one, and the line the order answers otherwise. A repair, a shift or a repeat plan is not
        // a new order and is never re-judged as one; a path that is not the owner's tool (free time, a routine) says
        // so by not linking.
        java.util.Optional<dev.friendai.agent.goal.OrderIntent> orderIntent;
        if (order != null) {
            orderIntent = java.util.Optional.of(order);
        } else if (!freshOrder || !linkGoal) {
            orderIntent = java.util.Optional.empty();
        } else {
            orderIntent = access.orderForNewPlan(c, caller, selected, goal, bound);
        }
        // Whatever order this plan was resolved against is the only one it is admitted against; a path that resolves
        // none queues work already accounted for, such as a repair or an existing goal's residual steps.
        if (orderIntent.isPresent() && orderIntent.get().recognised()) {
            var coverage = dev.friendai.agent.goal.GoalCoverage.checkPlan(orderIntent.get(), bound);
            if (!coverage.covered()) {
                return ToolResult.error("Invalid plan: it does not cover the order — "
                        + coverage.describeMissing()
                        + ". Add the step that delivers each requested item and keeps the requested share.");
            }
        }
        java.util.function.LongConsumer attach = planId -> {
            goalToAttach.ifPresent(chosen -> access.linkPlan(c, planId, chosen));
            if (onQueued != null) onQueued.accept(planId);
            // The plan's guards may name a finished goal as evidence; the record must be kept before they can run.
            access.onPlanQueued(c);
        };
        if (recordStart != null) {
            recordStart.run();
        }
        long id;
        try {
            if (optimize && allActions(bound.nodes())) {
                List<QueuedStep> steps = flatActions(bound.nodes());
                List<StepFactory> factories = steps.stream()
                        .map(step -> (StepFactory) ctx -> createTask(
                                allowed.get(step.tool()),
                                ctx.companion(),
                                access.currentCaller(ctx.companion(), step.principal())
                                        .withTradingScope(QueueTradeScope.read(step.args())),
                                step.args()))
                        .toList();
                id = c.executionCoordinator()
                        .enqueuePlan(
                                goal, steps, factories, new PlanOptions(priority, policy, time, autoRepair), planId -> {
                                    QueueOptimizer.apply(
                                            c.executionCoordinator().queue(), planId, mergePolicy(all));
                                    registerFactories(
                                            access,
                                            c,
                                            c.executionCoordinator().queue().jobsOfPlan(planId).stream()
                                                    .map(dev.friendai.execution.queue.Job::id)
                                                    .toList(),
                                            allowed);
                                    attach.accept(planId);
                                });
            } else {
                id = c.executionCoordinator()
                        .enqueuePlan(
                                goal,
                                bound,
                                new PlanOptions(priority, policy, time, autoRepair),
                                // Every registered task tool is available to the plan's steps, so an edit an owner
                                // admits later cannot leave the tree with an action it cannot build; each emission
                                // still re-checks the step's own principal and access before it runs.
                                planFactories(access, all),
                                attach);
            }
        } catch (IllegalArgumentException e) {
            return ToolResult.error("Invalid plan: " + e.getMessage());
        }
        return ToolResult.ok("plan #" + id + (goal.isBlank() ? "" : " \"" + goal + "\"") + " added: "
                + bound.worstCaseActions() + " worst-case actions");
    }

    /** Dry-runs the plan's first step against the companion as it is now, as if the plan started this tick. */
    private static boolean finishesIdle(CompanionEntity companion, PlanDefinition plan) {
        CompanionGuardFacts facts = new CompanionGuardFacts(companion);
        facts.refresh(companion.level().getGameTime(), 0);
        return dev.friendai.execution.queue.PlanInterpreter.finishesIdle(plan, facts);
    }

    private static ToolResult patch(
            CompanionEntity companion, Caller caller, JsonObject args, Map<String, TaskToolDefinition> all) {
        long planId = required(args, "plan");
        String expected = args.has("expected") && !args.get("expected").isJsonNull()
                ? args.get("expected").getAsString()
                : "";
        java.util.List<Integer> route = new java.util.ArrayList<>();
        int index = args.has("index") ? args.get("index").getAsInt() : 0;
        if (args.has("path") && !args.get("path").isJsonNull()) {
            var target = PlanPath.parse(args.get("path").getAsString()).orElse(null);
            if (target == null) return error("path is not a plan action path");
            route = new java.util.ArrayList<>(target.route());
            index = target.index();
        } else if (args.has("route") && !args.get("route").isJsonNull()) {
            String text = args.get("route").getAsString().strip();
            if (!text.isEmpty()) {
                for (String part : text.split(",")) {
                    try {
                        route.add(Integer.parseInt(part.strip()));
                    } catch (NumberFormatException invalid) {
                        return error("route must be comma-separated integers");
                    }
                }
            }
        }
        int remove = args.has("remove") ? args.get("remove").getAsInt() : 0;
        Map<String, TaskToolDefinition> allowed = allowed(caller, all);
        Map<String, JsonObject> schemas = new LinkedHashMap<>();
        allowed.forEach((n, d) -> schemas.put(n, d.schema()));
        var parsed = QueueParser.parseFlatActions(
                args.getAsJsonArray("steps"),
                schemas,
                normalizers(allowed),
                all.keySet(),
                companion.serverSettings().tasks().queueMaxStepsPerAdd(),
                LIMITS.maxArgsChars(),
                LIMITS.maxAddChars());
        if (!parsed.ok()) return error("Invalid patch: " + String.join("; ", parsed.errors()));
        String invalidGuard = validateGuards(parsed.steps());
        if (invalidGuard != null) return error("Invalid patch: " + invalidGuard);
        List<PlanNode> nodes = parsed.steps().stream()
                .map(step -> (PlanNode) new PlanNode.Action(bindCaller(step, allowed.get(step.tool()), caller)))
                .toList();
        var result = PlanPatch.apply(
                companion.executionCoordinator().queue(), planId, expected, route, index, remove, nodes);
        return result.ok() ? ToolResult.accepted(result.text()) : error(result.text());
    }

    private static ToolResult validateTool(
            CompanionEntity companion,
            JsonArray steps,
            Caller caller,
            Map<String, TaskToolDefinition> all,
            boolean autoRepair) {
        return validatePlan(
                companion,
                steps,
                caller,
                all,
                companion.serverSettings().tasks().queueMaxStepsPerAdd(),
                autoRepair);
    }

    /** Structure-only validation for tests and callers without a world companion. */
    static ToolResult validatePlan(JsonArray steps, Caller caller, Map<String, TaskToolDefinition> all, int maxSteps) {
        return validatePlan(null, steps, caller, all, maxSteps, false);
    }

    static ToolResult validatePlan(
            CompanionEntity companion,
            JsonArray steps,
            Caller caller,
            Map<String, TaskToolDefinition> all,
            int maxSteps,
            boolean autoRepair) {
        Map<String, TaskToolDefinition> allowed = allowed(caller, all);
        var parsed = parsePlan(steps, allowed, all.keySet(), maxSteps);
        if (!parsed.ok())
            return ToolResult.error("Invalid plan:\n- " + String.join("\n- ", parsed.errors()) + "\nSubmitted plan:\n"
                    + normalizeForDisplay(steps));
        return ToolResult.ok("Valid plan (worst-case actions: " + parsed.plan().worstCaseActions() + "):\n"
                + PlanCodec.toJson(parsed.plan())
                + repairAdvice(companion, parsed.plan(), allowed.keySet(), autoRepair));
    }

    /** A side-effect-free prerequisite report for the actions a plan would run; never mutates the queue. */
    private static String repairAdvice(
            CompanionEntity companion, PlanDefinition plan, Set<String> availableTools, boolean autoRepair) {
        if (companion == null) return "";
        java.util.List<dev.friendai.execution.queue.PlanRepair.Prerequisite> prerequisites = new ArrayList<>();
        collectPrerequisites(plan.nodes(), prerequisites);
        if (prerequisites.isEmpty()) return "";
        try {
            CompanionGuardFacts facts = new CompanionGuardFacts(companion);
            facts.refresh();
            var advice = dev.friendai.execution.queue.PlanRepair.advise(
                    prerequisites, facts, availableTools, autoRepair, (int) Math.min(plan.worstCaseActions(), 64));
            if (advice.findings().isEmpty()) return "";
            StringBuilder text = new StringBuilder("\nPrerequisites:");
            for (var finding : advice.findings()) {
                text.append("\n- ")
                        .append(finding.prerequisite().describe())
                        .append(": ")
                        .append(finding.outcome().name().toLowerCase(java.util.Locale.ROOT));
                if (!finding.reason().isBlank())
                    text.append(" (").append(finding.reason()).append(")");
            }
            for (var step : advice.steps()) {
                text.append("\n  proposed ").append(step.tool()).append(" ").append(step.args());
            }
            for (String blocker : advice.blockers())
                text.append("\n  blocked: ").append(blocker);
            if (advice.truncated()) text.append("\n  repair is bounded and was truncated");
            return text.toString();
        } catch (RuntimeException unavailable) {
            return "\nPrerequisite check unavailable: " + unavailable.getMessage();
        }
    }

    private static void collectPrerequisites(
            List<PlanNode> nodes, java.util.List<dev.friendai.execution.queue.PlanRepair.Prerequisite> out) {
        for (PlanNode node : nodes) {
            switch (node) {
                case PlanNode.Action action ->
                    out.addAll(dev.friendai.execution.queue.PrerequisiteCatalog.forAction(
                            action.step().tool(), action.step().args()));
                case PlanNode.Conditional conditional ->
                    // The taken branch is the else only when the condition is currently false; a dry run is not
                    // evidence for an untaken branch's resources.
                    collectPrerequisites(conditional.thenNodes(), out);
                case PlanNode.Repeat repeat -> collectPrerequisites(repeat.body(), out);
            }
        }
    }

    private static JsonArray normalizeForDisplay(JsonArray input) {
        JsonArray result = new JsonArray();
        for (JsonElement element : input) {
            if (!element.isJsonObject()) {
                result.add(element.deepCopy());
                continue;
            }
            JsonObject node = element.getAsJsonObject().deepCopy();
            if (node.has("tool") && node.has("args") && node.get("args").isJsonObject())
                node.addProperty("args", node.get("args").toString());
            if (node.has("then") && node.get("then").isJsonArray())
                node.add("then", normalizeForDisplay(node.getAsJsonArray("then")));
            if (node.has("else") && node.get("else").isJsonArray())
                node.add("else", normalizeForDisplay(node.getAsJsonArray("else")));
            if (node.has("repeat") && node.get("repeat").isJsonObject()) {
                JsonObject repeat = node.getAsJsonObject("repeat").deepCopy();
                if (repeat.has("steps") && repeat.get("steps").isJsonArray())
                    repeat.add("steps", normalizeForDisplay(repeat.getAsJsonArray("steps")));
                node.add("repeat", repeat);
            }
            result.add(node);
        }
        return result;
    }

    private static String planHelp() {
        return "Plan nodes are actions, conditionals, or repeats. A conditional is {\"when\": condition, \"then\": [nodes], \"else\": [nodes]}; else may be omitted. "
                + "A repeat is {\"repeat\": {\"steps\": [nodes], \"until\": condition, \"max_iterations\": 1..64}}. "
                + "Conditions support all_of/any_of (1..8 conditions), not, and the existing guards plus block_in_front, biome, fluid_ahead, distance_travelled, time_elapsed, owner_online, owner_offline, daytime, nighttime, weather (clear|rain|thunder), food_at_least, xp_at_least, station_within, tool_at_least, plan_done and goal_met. Unknown world evidence never satisfies a guard; only explicit false satisfies owner_offline or nighttime. "
                + "A local pause or defer (queue_edit actions pause, resume, defer) applies to one job or one plan; a defer needs a delay in queue ticks or an until guard, and both must hold before normal guards are checked. Condition and plan nesting is limited to 8; worst-case actions must fit the queue limit (currently 32), each args object is at most 8192 characters, and normalized plan JSON is at most 49152 characters. "
                + "An action when array waits until every listed guard is satisfied. A missing has_item guard is eligible for one bounded obtain_item repair when the plan was added with auto_repair on; the blocked action keeps its place and resumes after the remedy. Use plan_validate to check a tree and its declared prerequisites without queue changes.";
    }

    private static PlanDefinition bindPlan(
            PlanDefinition plan, Map<String, TaskToolDefinition> allowed, Caller caller) {
        return new PlanDefinition(bindNodes(plan.nodes(), allowed, caller));
    }

    private static List<PlanNode> bindNodes(
            List<PlanNode> nodes, Map<String, TaskToolDefinition> allowed, Caller caller) {
        return nodes.stream()
                .map(node -> {
                    if (node instanceof PlanNode.Action action)
                        return (PlanNode) new PlanNode.Action(bindCaller(
                                action.step(), allowed.get(action.step().tool()), caller));
                    if (node instanceof PlanNode.Conditional conditional)
                        return new PlanNode.Conditional(
                                conditional.condition(),
                                bindNodes(conditional.thenNodes(), allowed, caller),
                                bindNodes(conditional.elseNodes(), allowed, caller));
                    PlanNode.Repeat repeat = (PlanNode.Repeat) node;
                    return new PlanNode.Repeat(
                            bindNodes(repeat.body(), allowed, caller), repeat.until(), repeat.maxIterations());
                })
                .toList();
    }

    /**
     * The executable half of a structured plan, keyed by tool. It is built from the registered task tools rather than
     * from the requester's current subset: a step is admitted when it is emitted, against its own principal and access,
     * so an edit that adds an action the editor may run never leaves the plan without a factory for it.
     *
     * <p>{@code plannable} is not the criterion here. It says whether the model may write the tool into a plan it
     * drafts, while a template, a reflex or a routine may queue a non-plannable one — {@code stay} is the usual case —
     * and every structured plan needs a factory for a step the tree already carries. The plan's own parser already
     * refused a tool it does not know, so a factory for each registered task tool is exactly the set its steps can name.
     */
    static Map<String, PlanStepFactory> planFactories(
            QueueToolAccess access, Map<String, TaskToolDefinition> registered) {
        Map<String, PlanStepFactory> result = new LinkedHashMap<>();
        registered.forEach((name, def) -> {
            result.put(name, new PlanStepFactory() {
                @Override
                public dev.friendai.task.Task create(dev.friendai.task.TaskContext context, QueuedStep step) {
                    Caller caller = access.currentCaller(context.companion(), step.principal())
                            .withTradingScope(QueueTradeScope.read(step.args()));
                    return createTask(def, context.companion(), caller, step.args());
                }

                @Override
                public boolean authorized(dev.friendai.task.TaskContext context, QueuedStep step) {
                    return access.currentCaller(context.companion(), step.principal())
                            .access()
                            .allows(def.minAccess());
                }
            });
        });
        return result;
    }

    private static boolean allActions(List<PlanNode> nodes) {
        return nodes.stream().allMatch(PlanNode.Action.class::isInstance);
    }

    private static List<QueuedStep> flatActions(List<PlanNode> nodes) {
        return nodes.stream().map(n -> ((PlanNode.Action) n).step()).toList();
    }

    private static boolean containsCreativeSensitive(List<PlanNode> nodes) {
        for (PlanNode node : nodes) {
            if (node instanceof PlanNode.Action action && action.step().creativeSensitive()) return true;
            if (node instanceof PlanNode.Conditional conditional
                    && (containsCreativeSensitive(conditional.thenNodes())
                            || containsCreativeSensitive(conditional.elseNodes()))) return true;
            if (node instanceof PlanNode.Repeat repeat && containsCreativeSensitive(repeat.body())) return true;
        }
        return false;
    }

    private static String findDeniedTool(JsonArray nodes, Set<String> denied) {
        for (JsonElement element : nodes)
            if (element.isJsonObject()) {
                JsonObject node = element.getAsJsonObject();
                if (node.has("tool") && denied.contains(node.get("tool").getAsString()))
                    return node.get("tool").getAsString();
                if (node.has("then") && node.get("then").isJsonArray()) {
                    String found = findDeniedTool(node.getAsJsonArray("then"), denied);
                    if (found != null) return found;
                }
                if (node.has("else") && node.get("else").isJsonArray()) {
                    String found = findDeniedTool(node.getAsJsonArray("else"), denied);
                    if (found != null) return found;
                }
                if (node.has("repeat")
                        && node.get("repeat").isJsonObject()
                        && node.getAsJsonObject("repeat").has("steps")) {
                    String found = findDeniedTool(node.getAsJsonObject("repeat").getAsJsonArray("steps"), denied);
                    if (found != null) return found;
                }
            }
        return null;
    }

    private static String validatePlanGuards(List<PlanNode> nodes, String parent) {
        for (int i = 0; i < nodes.size(); i++) {
            String path = parent.isEmpty() ? "step " + (i + 1) : parent + " #" + (i + 1);
            PlanNode node = nodes.get(i);
            if (node instanceof PlanNode.Action action)
                for (Guard guard : action.step().guards()) {
                    String problem = validateGuard(guard);
                    if (problem != null) return path + ": " + problem;
                }
            else if (node instanceof PlanNode.Conditional conditional) {
                String problem = validateGuard(conditional.condition());
                if (problem != null) return path + " → if: " + problem;
                problem = validatePlanGuards(conditional.thenNodes(), path + " → then");
                if (problem != null) return problem;
                problem = validatePlanGuards(conditional.elseNodes(), path + " → else");
                if (problem != null) return problem;
            } else {
                PlanNode.Repeat repeat = (PlanNode.Repeat) node;
                String problem = validateGuard(repeat.until());
                if (problem != null) return path + " → repeat: " + problem;
                problem = validatePlanGuards(repeat.body(), path + " → repeat");
                if (problem != null) return problem;
            }
        }
        return null;
    }

    private static String validateGuard(Guard guard) {
        if (guard instanceof Guard.HasItem item
                && ItemMatcher.parse(item.item()).isEmpty()) return "unknown item '" + item.item() + "'";
        if (guard instanceof Guard.BlockWithin block
                && BlockMatcher.parse(block.block()).isEmpty()) return "unknown block '" + block.block() + "'";
        if (guard instanceof Guard.BlockInFront block
                && BlockMatcher.parse(block.block()).isEmpty()) return "unknown block '" + block.block() + "'";
        if (guard instanceof Guard.AllOf group)
            for (Guard child : group.conditions()) {
                String bad = validateGuard(child);
                if (bad != null) return bad;
            }
        if (guard instanceof Guard.AnyOf group)
            for (Guard child : group.conditions()) {
                String bad = validateGuard(child);
                if (bad != null) return bad;
            }
        if (guard instanceof Guard.Not not) return validateGuard(not.condition());
        return null;
    }

    private ToolResult edit(CompanionEntity c, Caller caller, JsonObject args, Map<String, TaskToolDefinition> all) {
        if (!args.has("action")) return error("queue_edit requires action");
        String action = args.get("action").getAsString();
        String missingJob = missingJobRefusal(action, args);
        if (missingJob != null) {
            return error(missingJob);
        }
        var runner = c.executionCoordinator();
        var q = runner.queue();
        if (args.has("expected") && !args.get("expected").isJsonNull()) {
            String expected = args.get("expected").getAsString().strip();
            Long planId = args.has("plan")
                    ? args.get("plan").getAsLong()
                    : args.has("job")
                            ? q.job(args.get("job").getAsLong())
                                    .map(job -> job.planId() > 0 ? job.planId() : null)
                                    .orElse(null)
                            : null;
            if (planId == null) return error("expected requires a plan id, or a job that belongs to a plan");
            String actual = PlanFingerprint.of(q, planId);
            if (!actual.equals(expected)) {
                return error("the plan changed since that fingerprint; run queue_show plan " + planId + " again");
            }
        }
        try {
            switch (action) {
                case "clear" -> {
                    return ToolResult.ok(runner.clearQueue("cleared by the LLM"));
                }
                case "cancel" -> {
                    if (args.has("plan")) runner.cancelPlan(args.get("plan").getAsLong(), "cancelled by the LLM");
                    else runner.cancelJob(required(args, "job"), "cancelled by the LLM");
                }
                case "retry" -> {
                    long id = required(args, "job");
                    var job = q.job(id).orElse(null);
                    JobData.validateTool(job, all, caller);
                    var blocked = runner.retryBlockedReason(job);
                    if (blocked.isPresent()) return error(blocked.get());
                    if (job.creativeSensitive() && !CreativeModeService.mayStartWorldChangingTask(c, caller.uuid())) {
                        return error(
                                "Creative mode is active; only its online operator owner can retry world-changing tasks.");
                    }
                    TaskToolDefinition def = all.get(job.tool());
                    boolean spending = job.args().has(TRADING_SCOPE_ARG)
                            || (def != null && def.queueTraits().requiresTradingScope());
                    QueueTradeScope.retry(job.args(), spending, caller.access() == AccessLevel.OWNER);
                    var r = q.retry(id);
                    if (!r.ok()) return error(r.text());
                }
                case "skip" -> {
                    var r = runner.skipJob(required(args, "job"));
                    if (!r.ok()) return error(r.text());
                }
                case "priority" -> {
                    if (!args.has("priority")) return error("queue_edit requires priority");
                    int p = args.get("priority").getAsInt();
                    var r = args.has("plan")
                            ? q.setPlanPriority(args.get("plan").getAsLong(), p)
                            : q.setPriority(required(args, "job"), p);
                    if (!r.ok()) return error(r.text());
                }
                case "move" -> {
                    var r = q.move(required(args, "job"), required(args, "before"));
                    if (!r.ok()) return error(r.text());
                }
                case "update" -> {
                    if (!args.has("args")) return error("queue_edit requires args");
                    long id = required(args, "job");
                    JobData.validateTool(q.job(id).orElse(null), all, caller);
                    TaskToolDefinition d = all.get(q.job(id).orElseThrow().tool());
                    JsonObject obj = updateArgs(d, args.get("args").getAsString());
                    if (d.creativeSensitive() && !CreativeModeService.mayStartWorldChangingTask(c, caller.uuid()))
                        return error(
                                "Creative mode is active; only its online operator owner can request world-changing tasks.");
                    var issues = ArgValidator.validate(d.schema(), obj);
                    if (!issues.isEmpty()) return error(String.join("; ", issues));
                    var r = q.updateArgs(id, obj, caller.uuid(), d.creativeSensitive());
                    if (!r.ok()) {
                        if ("job cannot be updated".equals(r.text())) {
                            var current = q.job(id).orElse(null);
                            if (current == null) {
                                return error("job #" + id + " no longer exists; run queue_show to pick a live job.");
                            }
                            return error(updateRefusal(current));
                        }
                        return error(r.text());
                    }
                    registerFactories(access, c, List.of(id), all);
                }
                case "replace" -> {
                    if (!args.has("steps")) return error("queue_edit requires steps");
                    long id = required(args, "job");
                    var patchReject = dev.friendai.execution.queue.PlanPatchPolicy.reject(q, id);
                    if (patchReject.isPresent()) return error(patchReject.get());
                    var old = q.job(id).orElse(null);
                    JobData.validateTool(old, all, caller);
                    Map<String, TaskToolDefinition> allowed = allowed(caller, all);
                    Map<String, JsonObject> schemas = new LinkedHashMap<>();
                    allowed.forEach((n, d) -> schemas.put(n, d.schema()));
                    var parsed = QueueParser.parseFlatActions(
                            args.getAsJsonArray("steps"),
                            schemas,
                            normalizers(allowed),
                            all.keySet(),
                            c.serverSettings().tasks().queueMaxStepsPerAdd(),
                            LIMITS.maxArgsChars(),
                            LIMITS.maxAddChars());
                    if (!parsed.ok()) return error("Invalid replacement: " + String.join("; ", parsed.errors()));
                    String invalidGuard = validateGuards(parsed.steps());
                    if (invalidGuard != null) return error("Invalid replacement: " + invalidGuard);
                    List<QueuedStep> steps = parsed.steps().stream()
                            .map(step -> bindCaller(step, allowed.get(step.tool()), caller))
                            .toList();
                    if (steps.stream().anyMatch(QueuedStep::creativeSensitive)
                            && !CreativeModeService.mayStartWorldChangingTask(c, caller.uuid()))
                        return error(
                                "Creative mode is active; only its online operator owner can request world-changing tasks.");
                    long firstNewId = q.nextJobId();
                    var r = q.replace(id, steps);
                    if (!r.ok()) return error(r.text());
                    List<Long> replaced = new ArrayList<>();
                    for (int i = 0; i < steps.size(); i++) replaced.add(firstNewId + i);
                    registerFactories(access, c, replaced, all);
                }
                case "pause", "resume", "defer" -> {
                    Long plan = args.has("plan") ? args.get("plan").getAsLong() : null;
                    Long job = args.has("job") ? args.get("job").getAsLong() : null;
                    if ((plan == null) == (job == null)) {
                        return error("name exactly one of job or plan");
                    }
                    long id = plan != null ? plan : job;
                    HoldKey key = plan != null ? HoldKey.plan(id) : HoldKey.job(id);
                    if (plan != null) {
                        if (q.plan(id).isEmpty()) return error("unknown plan #" + id);
                    } else {
                        var target = q.job(id).orElse(null);
                        if (target == null) return error("unknown job #" + id);
                        if (JobQueue.terminal(target)) return error("#" + id + " is already terminal");
                    }
                    String reason = args.has("reason") ? args.get("reason").getAsString() : "";
                    String actor = caller.access().name().toLowerCase(java.util.Locale.ROOT);
                    String heldBy = reason.isBlank() ? actor : actor + ": " + reason;
                    if (action.equals("resume")) {
                        q.release(key);
                        runner.wakeQueue();
                        return ToolResult.accepted("resumed " + key.describe());
                    }
                    if (action.equals("pause")) {
                        q.setHold(key, QueueHold.pause(heldBy));
                        runner.wakeQueue();
                        // The acknowledgement names the boundary: an action already running stops at its next
                        // tick, before it changes the world again.
                        boolean midAction = plan == null ? runner.runningJobIs(id) : runner.runningJobIsInPlan(id);
                        return ToolResult.ok("paused " + key.describe()
                                + (midAction ? "; the action in progress stops at its next tick" : ""));
                    }
                    long delay = args.has("delay") ? args.get("delay").getAsLong() : 0;
                    if (delay < 0 || delay > QueueHold.MAX_DELAY_TICKS) {
                        return error("delay must be 1.." + QueueHold.MAX_DELAY_TICKS + " ticks");
                    }
                    Guard until = null;
                    if (args.has("until") && !args.get("until").isJsonNull()) {
                        if (!args.get("until").isJsonObject()) return error("until must be a guard object");
                        until = Guard.parse(args.getAsJsonObject("until")).orElse(null);
                        if (until == null) return error("until is not a valid guard");
                    }
                    if (delay == 0 && until == null) {
                        return error("defer needs a delay or an until condition");
                    }
                    q.setHold(key, QueueHold.defer(heldBy, q.clock() + delay, until));
                    runner.wakeQueue();
                    return ToolResult.ok("deferred " + key.describe());
                }
                case "optimize" -> {
                    Long plan = args.has("plan") ? args.get("plan").getAsLong() : null;
                    var r = QueueOptimizer.apply(q, plan, mergePolicy(all));
                    List<Long> affected = new ArrayList<>();
                    if (plan == null) {
                        for (var record : q.plans()) for (var job : q.jobsOfPlan(record.id())) affected.add(job.id());
                    } else {
                        for (var job : q.jobsOfPlan(plan)) affected.add(job.id());
                    }
                    registerFactories(access, c, affected, all);
                    runner.wakeQueue();
                    return ToolResult.ok(r.text());
                }
                default -> {
                    return error("unknown queue_edit action: " + action);
                }
            }
        } catch (IllegalArgumentException e) {
            return error(e.getMessage());
        } catch (RuntimeException e) {
            return error("invalid queue edit arguments");
        }
        runner.wakeQueue();
        return switch (action) {
            case "retry", "replace" -> ToolResult.accepted("queue updated");
            default -> ToolResult.ok("queue updated");
        };
    }

    /**
     * The refusal for a one-job action with no job named. A plan is not moved, updated, retried or replaced as a
     * whole, so the answer names the two paths that do work on a whole plan and says when a replacement still
     * applies instead of only repeating that a job is missing.
     */
    static String missingJobRefusal(String action, JsonObject args) {
        if (args.has("job") || !JOB_ONLY_ACTIONS.contains(action)) return null;
        return "queue_edit action=" + action + " needs job=<id>; name the queued job to change. "
                + "A whole unstarted structured plan can be replaced with plan_patch; once a plan has started its "
                + "steps cannot be replaced as a whole, so cancel the rest with queue_edit action=cancel plan=<id> "
                + "and queue the work again.";
    }

    /**
     * Why an in-place update was refused, and the repair that keeps the plan. A running job cannot take new arguments
     * without restarting its step, so the caller either lets it finish or repairs the job that stopped; cancelling the
     * whole plan discards every completed step with it.
     */
    static String updateRefusal(Job job) {
        String state = job.state().name().toLowerCase(java.util.Locale.ROOT);
        long planId = job.planId();
        if (job.state() == JobState.RUNNING) {
            return "job #" + job.id() + " is running, so its arguments cannot change mid-step. Let it finish, or when"
                    + " it stops use queue_edit action=retry to run it again"
                    + (planId > 0
                            ? " or action=replace with corrected steps to fix this job and keep plan #" + planId + "."
                            : ".")
                    + " Cancel the plan only if the goal itself changed.";
        }
        if (job.state() == JobState.FAILED || job.state() == JobState.CANCELLED) {
            return "job #" + job.id() + " is " + state + "; retry it first, then update its arguments"
                    + (planId > 0
                            ? ", or use queue_edit action=replace in place to fix this job and keep plan #" + planId
                                    + "."
                            : ", or use queue_edit action=replace in place.");
        }
        return "job #" + job.id() + " is " + state + "; only a pending job can be updated in place.";
    }

    private static Map<String, TaskToolDefinition> allowed(Caller caller, Map<String, TaskToolDefinition> all) {
        Map<String, TaskToolDefinition> map = new LinkedHashMap<>();
        all.forEach((n, d) -> {
            if (caller.access().allows(d.minAccess())) map.put(n, d);
        });
        return map;
    }

    /** The documented argument aliases of the tools a plan may use, keyed by tool name. */
    private static Map<String, UnaryOperator<JsonObject>> normalizers(Map<String, TaskToolDefinition> definitions) {
        Map<String, UnaryOperator<JsonObject>> map = new LinkedHashMap<>();
        definitions.forEach((name, definition) -> map.put(name, definition.normalizer()));
        return map;
    }

    /**
     * Parses plan steps with the full schema, documented-alias and limit wiring every queue entry point uses. The
     * aliases come from the definitions, never from the caller, so a path cannot silently forget them.
     */
    static QueueParser.PlanResult parsePlan(
            JsonArray input, Map<String, TaskToolDefinition> definitions, Set<String> allTools, int maxSteps) {
        Map<String, JsonObject> schemas = new LinkedHashMap<>();
        definitions.forEach((name, definition) -> schemas.put(name, definition.schema()));
        return QueueParser.parsePlan(
                input,
                schemas,
                normalizers(definitions),
                allTools,
                maxSteps,
                LIMITS.maxArgsChars(),
                LIMITS.maxAddChars());
    }

    /**
     * The edited arguments of one {@code queue_edit update}: the raw replacement parsed and the tool's documented alias
     * applied before validation, so a repair accepts the form a top-level call accepts.
     */
    static JsonObject updateArgs(TaskToolDefinition definition, String raw) {
        return normalizeEditArgs(definition, JsonParser.parseString(raw).getAsJsonObject());
    }

    /**
     * Applies a tool's documented alias to edited arguments, so a repair is not refused for a form a top-level call
     * accepts. A rejected normalization cannot be committed as a queue edit.
     */
    static JsonObject normalizeEditArgs(TaskToolDefinition definition, JsonObject args) {
        if (definition == null || args == null) return args;
        JsonObject shaped = definition.normalizer().apply(args);
        if (shaped == null) throw new IllegalArgumentException("arguments cannot be normalized");
        // A quoted number or flag is repaired here as it is for a direct call and a plan step.
        return ArgCoercion.coerce(definition.schema(), shaped);
    }

    private static void registerFactories(
            QueueToolAccess access, CompanionEntity c, List<Long> ids, Map<String, TaskToolDefinition> definitions) {
        for (long id : ids) {
            c.executionCoordinator().registerFactory(id, TaskToolRuntime.queuedStepFactory(access, id, definitions));
        }
    }

    /** The merge contract each contributed tool declares: which argument may combine, and up to what value. */
    private static MergePolicy mergePolicy(Map<String, TaskToolDefinition> definitions) {
        return new MergePolicy() {
            @Override
            public String countArgument(String tool) {
                TaskToolDefinition definition = definitions.get(tool);
                return definition == null ? null : definition.queueTraits().mergeableCountArg();
            }

            @Override
            public int mergeLimit(String tool) {
                TaskToolDefinition definition = definitions.get(tool);
                return definition == null ? 64 : definition.queueTraits().mergeLimit();
            }
        };
    }

    private static QueuedStep bindCaller(QueuedStep step, TaskToolDefinition def, Caller caller) {
        boolean spending = def != null && def.queueTraits().requiresTradingScope();
        JsonObject scoped =
                QueueTradeScope.capture(step.args(), caller == null ? null : caller.tradingScope(), spending);
        return new QueuedStep(
                step.tool(),
                scoped,
                step.priority(),
                step.guards(),
                step.onUnmet(),
                step.onFailure(),
                spending ? 1 : step.maxAttempts(),
                step.afterSteps(),
                caller == null ? null : caller.uuid(),
                def != null && def.creativeSensitive());
    }

    private static dev.friendai.task.Task createTask(
            TaskToolDefinition def, CompanionEntity c, Caller caller, JsonObject args) {
        return TaskToolRuntime.create(def, c, caller, args);
    }

    private static String validateGuards(List<QueuedStep> steps) {
        for (int i = 0; i < steps.size(); i++)
            for (var guard : steps.get(i).guards()) {
                if (guard instanceof Guard.HasItem g
                        && ItemMatcher.parse(g.item()).isEmpty())
                    return "step " + (i + 1) + ": unknown item '" + g.item() + "'";
                if (guard instanceof Guard.BlockWithin g
                        && BlockMatcher.parse(g.block()).isEmpty())
                    return "step " + (i + 1) + ": unknown block '" + g.block() + "'";
            }
        return null;
    }

    private static long required(JsonObject a, String key) {
        if (!a.has(key)) throw new IllegalArgumentException("queue_edit requires " + key);
        return a.get(key).getAsLong();
    }

    private static ToolResult error(String text) {
        return ToolResult.error(text == null ? "invalid queue edit" : text);
    }

    private static ToolMeta metadata(String name) {
        return switch (name) {
            case "plan_validate" ->
                new ToolMeta(
                        name,
                        ToolGroup.PLANNING,
                        false,
                        "- Use plan_validate for validation-only requests or inspection of complex conditional/repeated plans; queue_add validates plans that are about to be queued.",
                        List.of(),
                        Cost.LOW);
            case "queue_add", "queue_edit", "plan_patch" ->
                new ToolMeta(name, ToolGroup.QUEUE, false, "", List.of(), Cost.LOW);
            case "plan_help", "queue_show" -> new ToolMeta(name, ToolGroup.CORE, true, "", List.of(), Cost.LOW);
            default -> throw new IllegalArgumentException("No metadata declared for queue tool: " + name);
        };
    }

    private static Tool<CompanionEntity> callerTool(
            String name, String description, JsonObject schema, AccessLevel minAccess, CallerAction action) {
        return new Tool<>() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return description;
            }

            @Override
            public JsonObject schema() {
                return schema;
            }

            @Override
            public AccessLevel minAccess() {
                return minAccess;
            }

            @Override
            public ToolResult execute(CompanionEntity companion, JsonObject args) {
                return action.run(companion, new Caller(null, "", minAccess), args);
            }

            @Override
            public ToolResult execute(CompanionEntity companion, Caller caller, JsonObject args) {
                return action.run(companion, caller, args);
            }
        };
    }

    private static Tool<CompanionEntity> instantTool(
            String name, String description, JsonObject schema, AccessLevel minAccess, Action action) {
        return new Tool<>() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return description;
            }

            @Override
            public JsonObject schema() {
                return schema;
            }

            @Override
            public AccessLevel minAccess() {
                return minAccess;
            }

            @Override
            public ToolResult execute(CompanionEntity companion, JsonObject args) {
                return action.run(companion, args);
            }
        };
    }

    @FunctionalInterface
    private interface Action {
        ToolResult run(CompanionEntity companion, JsonObject args);
    }

    @FunctionalInterface
    private interface CallerAction {
        ToolResult run(CompanionEntity companion, Caller caller, JsonObject args);
    }

    private static final class JobData {
        static void validateTool(
                dev.friendai.execution.queue.Job job, Map<String, TaskToolDefinition> all, Caller caller) {
            if (job == null) throw new IllegalArgumentException("unknown job");
            TaskToolDefinition def = all.get(job.tool());
            if (def == null) throw new IllegalArgumentException("job #" + job.id() + "'s tool is no longer available");
            if (!caller.access().allows(def.minAccess()))
                throw new IllegalArgumentException("job #" + job.id() + "'s tool is not available to this caller");
        }
    }
}
