package dev.friendai.agent.route;

import dev.friendai.agent.tools.ToolCatalog;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.turn.TurnKind;
import dev.friendai.features.social.TopicBank;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Decides, without a model call, what a turn is for. The rules are deliberately blunt: anything unclear is an
 * ordinary action with the fallback groups, and every other group stays one {@code request_tools} call away. Planning
 * is a second, equally blunt decision from {@link PlanningPolicy}, made from the mode and score this class resolved.
 */
public final class TurnRouter {
    /** Longest player text looked at; the rest is ignored. */
    static final int MAX_TEXT = 2_000;
    /** Distinct kinds of work that make a request an objective rather than a single action. */
    static final int GOAL_SCORE = 2;

    private static final Pattern ENGLISH_ADDRESS = Pattern.compile("^(?:hey|hi)[, ]+");
    private static final Pattern ENGLISH_REQUEST =
            Pattern.compile("^(?:(?:can|could|would|will) you(?: please)?|please)\\s+");
    private static final Pattern HAN = Pattern.compile("\\p{IsHan}");
    /** An action word, unless it only asks what to do ("做什么"). */
    private static final String HAN_ACTION =
            "(?:砍|挖|找|拿|带|送|捡|采|收集|建|造|做|种|浇|喂|打|杀|钓|放|搬|清理|修|保护|等|停|帮我|帮忙|给我)" + "(?!\\s*(?:什么|啥))";
    /**
     * "能/可以/请" before an action asks for it. "会" before a bare action asks what the companion is able to do
     * ("你会钓鱼吗？"), so it counts only together with coming or going ("你会不会过来帮忙？").
     */
    private static final String HAN_ASK = "(?:请|能不能|能|可不可以|可以)";

    private static final String HAN_CLAUSE_START = "(?:^|[，,。！？!?；;：:\\n])\\s*(?:[a-z][a-z0-9_]*[，,：:]?\\s*)?";

    private static final Pattern HAN_REQUEST = Pattern.compile(
            HAN_CLAUSE_START + "(?:(?:你|我们|咱们)\\s*(?:一起\\s*)?)?"
                    + "(?:" + HAN_ASK + "\\s*(?:来|去|过来|过去)?\\s*" + HAN_ACTION
                    // A trip somewhere ("你能去下界吗？"), but not a question about where or what.
                    + "|" + HAN_ASK + "\\s*(?:去|到)(?!哪|什么|啥|吗|呢)\\p{IsHan}"
                    + "|(?:(?:请|能不能|能|可不可以|可以|会不会|会)\\s*)?"
                    + "(?:帮我|给我|(?:过来|回来)(?=[吗吧？?!！。]|$)|来(?:一下|这里|这边)"
                    // Following, but "跟我说说话" is only talking.
                    + "|跟(?:着|随|上)我|跟我(?=来|走|[吗吧呀？?!！。，,]|$)"
                    + "|(?:来|到|回)(?:到)?\\s*我\\s*(?:这|那)\\s*(?:里|儿|边)|快(?:点)?\\s*(?:过来|回来|来)"
                    + "|(?:来|去|过来|过去)\\s*" + HAN_ACTION + "))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern HAN_ACTION_WORD = Pattern.compile(HAN_ACTION);
    /** Help with English itself ("帮我翻译成英语", "苹果英语怎么说") is a conversation, even when it starts with 帮我. */
    private static final Pattern HAN_LANGUAGE_HELP = Pattern.compile("翻译|怎么说|怎么读|怎么念|怎么拼|什么意思|(?:学|练习)(?:英语|英文)");
    /**
     * A trip the child asks to be taken on, with or without a question tone or punctuation from speech recognition:
     * "带我回家好吗？", "我们回家吧", "带我去矿洞". "你想回家吗？" asks about the companion and is not one.
     */
    private static final Pattern HAN_TRIP = Pattern.compile(
            HAN_CLAUSE_START + "(?:(?:你\\s*)?(?:" + HAN_ASK + "\\s*)?(?:带|领|送|陪)\\s*我\\s*(?:去|回|到)"
                    + "|(?:(?:我们|咱们)\\s*)?(?:(?:一起|快)\\s*)?回\\s*(?:家|去))",
            Pattern.CASE_INSENSITIVE);
    /** Question words that make a line a question without a question mark, as speech recognition writes it. */
    private static final Pattern HAN_QUESTION = Pattern.compile("什么|啥|怎么|为什么|为啥|哪|谁|几[个点岁]|多少|吗|呢|是不是|有没有|好不好|行不行");
    /** A remark about how the game is going or how the child feels ("今天真好玩"), which orders nothing. */
    private static final Pattern HAN_REMARK = Pattern.compile("真|太|好(?:玩|开心|棒|厉害|漂亮|美|酷)|开心|有意思|有趣|喜欢|哈哈|谢谢");

    /** "how do I make a torch?", "how make bed": a recipe question, answered by looking the recipe up, not crafting. */
    private static final Pattern ENGLISH_RECIPE_QUESTION =
            Pattern.compile("^how (?:(?:do|can|should|to) )?(?:(?:i|we|you) )?(?:make|craft)\\b");

    private static final Pattern HAN_RECIPE_QUESTION = Pattern.compile("(?:怎么|如何)\\s*(?:制作|合成|做)");

    private static final Pattern ACTION_REQUEST = Pattern.compile("^(?:let['’]s|help me(?: to)?)\\s+");
    private static final Pattern ITEM_REQUEST =
            Pattern.compile("^i (?:want|need) (?:(?:you )?to |(?:a|an|some|the|\\d+) )");
    private static final Set<String> GAME_OBJECTS =
            Set.of("sword", "axe", "pickaxe", "shovel", "hoe", "shield", "bow", "armor", "bucket");
    private static final Pattern TASK_CONTROL =
            Pattern.compile("^(?:stop|wait)(?:[,!.]|$)|^(?:stop|cancel|resume|pause) "
                    + "(?:working|following|mining|building|gathering|crafting|moving|fighting|that|"
                    + "what you['’]re doing|(?:the |your |this )?(?:task|plan|work))\\b"
                    + "|^(?:don['’]t|do not) (?:follow me|move)\\b");
    private static final Pattern DECLARATIVE = Pattern.compile(
            "^[a-z]+(?: [a-z]+){0,2} (?:is|are|was|were|has|have|looks?|seems?|can|could|will|would)\\b");
    private static final Set<String> PRIMARY_COMMANDS = Set.of("take", "grab", "go", "find");
    /** "remember this is home", "remember here": an order to write the spot down, not a remark about it. */
    private static final Pattern REMEMBER_SPOT = Pattern.compile("^remember (?:this|here)\\b");

    private final IntentVocabulary vocabulary;
    private final PlanningPolicy planningPolicy;

    public TurnRouter(IntentVocabulary vocabulary) {
        this(vocabulary, new PlanningPolicy());
    }

    public TurnRouter(IntentVocabulary vocabulary, PlanningPolicy planningPolicy) {
        this.vocabulary = vocabulary;
        this.planningPolicy = planningPolicy;
    }

    /** True when the line opens by restating the order it answers, so a pending answer no longer applies. */
    public boolean marksCorrection(String playerText) {
        return vocabulary.marksCorrection(playerText);
    }

    /** True when the line is an unambiguous approval of the plan the owner was just shown. */
    public boolean isPlanApproval(String playerText) {
        return vocabulary.isPlanApproval(playerText);
    }

    /**
     * True only when the owner gives a trade as an instruction: a trading verb in the imperative, outside quotes,
     * not negated, and not part of a question, advice request or conditional. Routing never decides this on its own —
     * a blocked plan, a fallback route or a request to see a plan must not read as consent to spend.
     */
    public boolean explicitlyRequestsTrading(String playerText) {
        return vocabulary.isAffirmativeTradeInstruction(playerText);
    }

    /** Keep unrecognized Han orders and direct requests for world actions on the tool-capable gateway. */
    public boolean explicitlyRequestsGameAction(String playerText) {
        if (playerText == null || playerText.isBlank()) return false;
        String text = playerText.length() > MAX_TEXT ? playerText.substring(0, MAX_TEXT) : playerText;
        if (HAN.matcher(text).find()) return hanAsksForAction(text);
        text = ENGLISH_ADDRESS.matcher(text.strip().toLowerCase(Locale.ROOT)).replaceFirst("");
        if (vocabulary.isAdviceQuestion(text)) return false;
        var request = ENGLISH_REQUEST.matcher(text);
        boolean direct = request.find();
        if (direct) text = text.substring(request.end());
        var action = ACTION_REQUEST.matcher(text);
        if (action.find()) {
            text = text.substring(action.end());
            direct = true;
        }
        if (REMEMBER_SPOT.matcher(text).find()) return true;
        var item = ITEM_REQUEST.matcher(text);
        if (item.find()) {
            return tokens(text.substring(item.end())).stream()
                    .anyMatch(word -> GAME_OBJECTS.contains(word)
                            || vocabulary.hasActionWord(word)
                            || !vocabulary.topicGroupsIn(List.of(word)).isEmpty());
        }
        if (!direct && (TopicBank.asks(text) || DECLARATIVE.matcher(text).find())) return false;
        if (TASK_CONTROL.matcher(text).find()) return true;
        var firstWord = FIRST_WORD.matcher(text);
        if (!firstWord.find()) return false;
        String verb = firstWord.group();
        return vocabulary.hasActionWord(verb) || PRIMARY_COMMANDS.contains(verb);
    }

    public RouteDecision route(RouteSignals s) {
        return route(s, PlannerMode.AUTO);
    }

    /** Routes the turn and applies the configured planner eagerness to its planning decision. */
    public RouteDecision route(RouteSignals s, PlannerMode plannerMode) {
        PlannerMode mode = plannerMode == null ? PlannerMode.AUTO : plannerMode;
        // Read the player's words before the plan branch: a failed plan can arrive beside a new order, and the
        // order is what the planner should plan. Empty text keeps the recovery turn's subject the troubled plan.
        String text = s.playerText().length() > MAX_TEXT ? s.playerText().substring(0, MAX_TEXT) : s.playerText();
        String lower = text.toLowerCase(Locale.ROOT).strip();
        List<String> tokens = tokens(lower);
        Map<String, Set<ToolGroup>> verbs = vocabulary.verbsIn(tokens);
        int kinds = kinds(vocabulary.verbGroupsPerWord(tokens));
        boolean complex = vocabulary.hasComplexMarker(lower);
        boolean planRequest = vocabulary.hasPlanRequest(lower);
        // The owner asked to see the plan before any work: the plan is drafted for them, never queued behind
        // their back. The question branches below must not turn that request into chatter.
        boolean proposeOnly = vocabulary.hasPlanProposalRequest(lower);
        if (s.planBlockedOrFailed()) {
            return new RouteDecision(
                    TurnMode.RECOVERY,
                    ToolCatalog.recoveryTurnGroups(),
                    plan(mode, TurnMode.RECOVERY, s, text, kinds, complex, planRequest, proposeOnly),
                    "a plan failed or needs a decision");
        }
        if (s.turn() == TurnKind.EVENT || lower.isEmpty()) {
            TurnMode turnMode = s.turn() == TurnKind.EVENT ? TurnMode.EVENT : TurnMode.ACTION;
            return new RouteDecision(
                    turnMode,
                    s.turn() == TurnKind.EVENT ? ToolCatalog.eventGroups() : ToolCatalog.fallbackGroups(),
                    plan(mode, turnMode, s, text, 0, false, false, proposeOnly),
                    s.turn() == TurnKind.EVENT ? "no player message" : "empty player message");
        }
        if (vocabulary.isConversation(tokens)) {
            return new RouteDecision(
                    TurnMode.CHAT,
                    ToolCatalog.conversationGroups(),
                    PlanningDecision.none("conversation"),
                    "a greeting or acknowledgement");
        }
        Set<ToolGroup> groups = EnumSet.noneOf(ToolGroup.class);
        verbs.values().forEach(groups::addAll);
        groups.addAll(vocabulary.topicGroupsIn(tokens));

        if (proposeOnly) {
            groups.add(ToolGroup.MOVEMENT);
            groups.add(ToolGroup.INFO);
            return new RouteDecision(
                    TurnMode.ACTION,
                    groups.isEmpty() ? ToolCatalog.fallbackGroups() : groups,
                    plan(mode, TurnMode.ACTION, s, text, kinds, complex, planRequest, proposeOnly),
                    "a request for a plan without starting work");
        }
        boolean question = TopicBank.asks(lower) || vocabulary.startsWithQuestionMarker(lower, tokens);
        if (question && vocabulary.isAdviceQuestion(lower)) {
            return new RouteDecision(
                    TurnMode.CHAT,
                    ToolCatalog.questionGroups(),
                    plan(mode, TurnMode.CHAT, s, text, 0, false, false, false),
                    "a shopping advice question, not an order");
        }
        if (question && groups.contains(ToolGroup.TRADING) && vocabulary.startsWithQuestionMarker(lower, tokens)) {
            Set<ToolGroup> chatGroups = ToolCatalog.questionGroups();
            chatGroups.add(ToolGroup.TRADING);
            return new RouteDecision(
                    TurnMode.CHAT,
                    chatGroups,
                    plan(mode, TurnMode.CHAT, s, text, 0, false, false, false),
                    "a question about remembered market facts, not an order");
        }
        // Chinese is decided by the same rule that picks the gateway, so the route and the gateway never disagree.
        boolean han = HAN.matcher(lower).find();
        boolean hanAction = han && hanAsksForAction(lower);
        boolean recipeQuestion = han
                ? !hanAction && HAN_RECIPE_QUESTION.matcher(lower).find()
                : ENGLISH_RECIPE_QUESTION
                        .matcher(ENGLISH_ADDRESS.matcher(lower).replaceFirst(""))
                        .find();
        if (recipeQuestion) {
            return new RouteDecision(
                    TurnMode.CHAT,
                    EnumSet.of(ToolGroup.CRAFTING),
                    PlanningDecision.none("recipe question"),
                    "a recipe lookup",
                    true);
        }
        if (han ? !hanAction : question && verbs.isEmpty()) {
            Set<ToolGroup> chatGroups = ToolCatalog.questionGroups();
            if (groups.contains(ToolGroup.TRADING)) chatGroups.add(ToolGroup.TRADING);
            return new RouteDecision(
                    TurnMode.CHAT,
                    chatGroups,
                    plan(mode, TurnMode.CHAT, s, text, 0, false, false, false),
                    han ? "Chinese words with no request for action" : "a question with no action in it");
        }
        int score = kinds + (complex ? 1 : 0) + (planRequest ? 1 : 0);
        if (!s.hasActiveGoal() && score >= GOAL_SCORE) {
            groups.add(ToolGroup.MOVEMENT);
            groups.add(ToolGroup.INFO);
            groups.add(ToolGroup.MEMORY);
            groups.add(ToolGroup.QUEUE);
            return new RouteDecision(
                    TurnMode.GOAL,
                    groups.isEmpty() ? ToolCatalog.fallbackGroups() : groups,
                    plan(mode, TurnMode.GOAL, s, text, kinds, complex, planRequest, proposeOnly),
                    "several kinds of work (score " + score + ")");
        }
        if (groups.isEmpty()) {
            return new RouteDecision(
                    TurnMode.ACTION,
                    ToolCatalog.fallbackGroups(),
                    plan(mode, TurnMode.ACTION, s, text, kinds, complex, planRequest, proposeOnly),
                    "no recognized words");
        }
        // Movement and the read-only info tools (find_trees, find_blocks, player_view) help every action; the record
        // tools stay in reach because an order may carry a fact worth remembering, and an order may be queued.
        groups.add(ToolGroup.MOVEMENT);
        groups.add(ToolGroup.INFO);
        groups.add(ToolGroup.MEMORY);
        groups.add(ToolGroup.QUEUE);
        return new RouteDecision(
                TurnMode.ACTION,
                groups,
                plan(mode, TurnMode.ACTION, s, text, kinds, complex, planRequest, proposeOnly),
                "matched " + groups);
    }

    /**
     * The one decision whether Chinese words ask the companion to act. Help with English is talk; a trip, a polite
     * request or a come-here is an order even as a question; any other question, with or without its question mark,
     * is talk; so is a remark with no action word in it. Everything else stays an order, so an unrecognized Chinese
     * order keeps its tools.
     */
    private static boolean hanAsksForAction(String text) {
        if (HAN_LANGUAGE_HELP.matcher(text).find()) return false;
        if (HAN_TRIP.matcher(text).find() || HAN_REQUEST.matcher(text).find()) return true;
        if (TopicBank.asks(text) || HAN_QUESTION.matcher(text).find()) return false;
        return !HAN_REMARK.matcher(text).find() || HAN_ACTION_WORD.matcher(text).find();
    }

    private PlanningDecision plan(
            PlannerMode plannerMode,
            TurnMode mode,
            RouteSignals s,
            String text,
            int kinds,
            boolean complex,
            boolean planRequest,
            boolean proposeOnly) {
        return planningPolicy.beforeTurn(
                planSignals(mode, s, text, kinds, complex, planRequest, proposeOnly), plannerMode);
    }

    private static PlanSignals planSignals(
            TurnMode mode,
            RouteSignals s,
            String text,
            int kinds,
            boolean complex,
            boolean planRequest,
            boolean proposeOnly) {
        return new PlanSignals(
                mode,
                text,
                kinds,
                complex,
                planRequest,
                s.goalHasNoQueuedWork(),
                s.goalUnmet(),
                s.troubledPlanQueued(),
                s.freeTimeShift(),
                s.ownerCaller(),
                s.budgetSpent(),
                s.troubledPlanId(),
                s.failure(),
                s.goalId(),
                s.unmet(),
                s.shiftId(),
                proposeOnly);
    }

    private static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern FIRST_WORD = Pattern.compile("^[a-z]+\\b");

    private static List<String> tokens(String lower) {
        List<String> tokens = new ArrayList<>();
        for (String token : NON_WORD.split(lower)) {
            if (!token.isEmpty()) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    /** Verbs whose groups overlap are one kind of work ("build" and "place" are both building). */
    private static int kinds(Iterable<Set<ToolGroup>> verbGroups) {
        List<Set<ToolGroup>> clusters = new ArrayList<>();
        for (Set<ToolGroup> groups : verbGroups) {
            Set<ToolGroup> merged = EnumSet.noneOf(ToolGroup.class);
            merged.addAll(groups);
            List<Set<ToolGroup>> overlapping = new ArrayList<>();
            for (Set<ToolGroup> cluster : clusters) {
                if (!java.util.Collections.disjoint(cluster, merged)) {
                    overlapping.add(cluster);
                    merged.addAll(cluster);
                }
            }
            clusters.removeAll(overlapping);
            clusters.add(merged);
        }
        return clusters.size();
    }
}
