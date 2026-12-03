package dev.friendai.agent.route;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.plan.PlanSubject;
import dev.friendai.agent.tools.ToolCatalog;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.turn.TurnKind;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TurnRouterTest {
    private final TurnRouter router = new TurnRouter(IntentVocabulary.load());

    private RouteDecision player(String text, boolean goal) {
        return route(TurnKind.PLAYER, text, goal, false, true, false);
    }

    private RouteDecision route(
            TurnKind kind, String text, boolean goal, boolean blocked, boolean owner, boolean troubled) {
        return router.route(new RouteSignals(
                kind, text, goal, blocked, owner, troubled, false, false, false, false, 3L, "", 0L, List.of(), 0L));
    }

    @Test
    void chineseQuestionMarksOpenConversationEvenBeforeTheEndOfTheMessage() {
        for (String text :
                List.of("你不进来吗？外面很危险。", "Max，Max，我们晚上应该干什么？", "外面危险吗﹖", "你在哪？", "我们晚上应该干什么？", "你会不会游泳？", "你能看到我吗？")) {
            assertEquals(TurnMode.CHAT, player(text, false).mode(), text);
            assertFalse(router.explicitlyRequestsGameAction(text), text);
        }
        assertEquals(TurnMode.ACTION, player("帮我砍点树", false).mode());
        assertTrue(router.explicitlyRequestsGameAction("帮我砍点树"));
        assertEquals(TurnMode.ACTION, player("你能给我一把剑吗？", false).mode());
    }

    @Test
    void chineseAbilityQuestionsAndTalkStayConversation() {
        for (String text : List.of("你会做什么？", "你会钓鱼吗？", "你会做饭吗？", "你会打架吗？", "你能跟我说说话吗？")) {
            assertEquals(TurnMode.CHAT, player(text, false).mode(), text);
            assertFalse(router.explicitlyRequestsGameAction(text), text);
        }
    }

    @Test
    void chineseComeHereAndLetUsRequestsKeepTools() {
        for (String text : List.of("你能来我这里吗？", "你在哪？快来！", "我们去砍树吧？", "我们一起去挖矿好吗？", "你能回来吗？", "你能到我这儿来吗？", "你能去下界吗？")) {
            assertEquals(TurnMode.ACTION, player(text, false).mode(), text);
            assertTrue(router.explicitlyRequestsGameAction(text), text);
        }
    }

    @Test
    void chinesePoliteGameRequestsKeepToolsEvenWithQuestionMarks() {
        for (String text : List.of(
                "你能不能去砍点树？",
                "可以跟我来吗？",
                "Max你在哪？过来帮我砍树",
                "Max可以跟我来吗？",
                "你会不会过来帮忙？",
                "可不可以给我一把剑？",
                "你能砍点树吗？",
                "来帮我一下，好吗？",
                "你能来一下吗？")) {
            assertEquals(TurnMode.ACTION, player(text, false).mode(), text);
            assertTrue(router.explicitlyRequestsGameAction(text), text);
        }
    }

    @Test
    void separateDialogueRequiresADirectGameOrder() {
        var router = new TurnRouter(IntentVocabulary.load());
        for (String order : new String[] {
            "Can you bring four torches?",
            "Hey, please follow me.",
            "Build a shelter and then craft torches",
            "Don't follow me",
            "Stop!",
            "Stop mining.",
            "Go back home"
        }) {
            assertTrue(router.explicitlyRequestsGameAction(order), order);
        }
        for (String conversation : new String[] {
            "Maybe we can build a shelter.",
            "What if we build it here?",
            "Would you recommend building here?",
            "Do you have torches?",
            "Mine is bigger.",
            "Light levels are low.",
            "\"Follow me\"",
            "Yes, I think so"
        }) {
            assertFalse(router.explicitlyRequestsGameAction(conversation), conversation);
        }
    }

    @Test
    void blockedEventRoutesToRecovery() {
        RouteDecision d = route(TurnKind.EVENT, "", true, true, true, true);
        assertEquals(TurnMode.RECOVERY, d.mode());
        assertTrue(d.wantPlanner(), "a queued troubled plan may be replanned");
        assertEquals(new PlanSubject.TroubledPlan(3, ""), d.planning().subject());
        assertEquals(ToolCatalog.recoveryTurnGroups(), d.groups());
    }

    @Test
    void anOwnerOrderInTheSameBatchAsAFailedPlanWinsThePlanner() {
        RouteDecision d = route(TurnKind.PLAYER, "build a house and bring iron", true, true, true, true);
        assertEquals(TurnMode.RECOVERY, d.mode());
        assertTrue(d.planning().subject() instanceof PlanSubject.OwnerOrder, "the owner's line is the plan's subject");
        assertEquals("owner-line-first", d.planning().reason());
        assertEquals(ToolCatalog.recoveryTurnGroups(), d.groups());
    }

    @Test
    void aRequestToSeeThePlanFirstIsAProposalNotARecoveryOrAChat() {
        RouteDecision en = player("Make a plan to build a house. Do nothing yet.", false);
        assertEquals(TurnMode.ACTION, en.mode());
        assertTrue(en.planning().required());
        assertTrue(en.planning().proposeOnly(), "the owner asked to see the plan before any work");
        assertEquals("plan-proposal", en.planning().reason());
        assertTrue(en.planning().subject() instanceof PlanSubject.OwnerOrder);

        // "Make a plan to build a house. Do nothing yet." in Russian.
        RouteDecision ru = player("Составь план, как построить дом. Пока ничего не делай.", false);
        assertEquals(TurnMode.ACTION, ru.mode());
        assertTrue(ru.planning().proposeOnly());
        assertTrue(ru.planning().subject() instanceof PlanSubject.OwnerOrder);
    }

    @Test
    void anOrderThatIncludesPlanningAndWorkStartsTheWork() {
        RouteDecision d = player("Plan it and build it: a house, then bring iron", false);

        assertTrue(d.planning().required());
        assertFalse(d.planning().proposeOnly(), "planning and work in one order executes it");
        assertEquals("explicit-plan-request", d.planning().reason());
    }

    @Test
    void onlyAnUnambiguousApprovalCountsAsOne() {
        assertTrue(router.isPlanApproval("go ahead"));
        assertTrue(router.isPlanApproval("Yes, please."));
        // "Go ahead" in Russian.
        assertTrue(router.isPlanApproval("Давай."));
        assertFalse(router.isPlanApproval("go ahead, but use stone instead"), "a condition changes the request");
        assertFalse(router.isPlanApproval("actually, wait"));
    }

    @Test
    void twoObjectivesWithoutGoalRouteToGoalWithPlanner() {
        RouteDecision en = player("build a house and bring iron", false);
        assertEquals(TurnMode.GOAL, en.mode());
        assertTrue(en.wantPlanner());
        // "Build a house and bring iron" in Russian.
        RouteDecision ru = player("Построй дом и принеси железо", false);
        assertEquals(TurnMode.GOAL, ru.mode());
        assertTrue(ru.wantPlanner());
    }

    @Test
    void freeTimePhrasesExposeAutonomy() {
        assertTrue(player("do your own thing", false).groups().contains(ToolGroup.AUTONOMY));
        assertTrue(player("do whatever you want", false).groups().contains(ToolGroup.AUTONOMY));
        // "Mind your own business" / "do what you want" / "free time" in Russian.
        assertTrue(player("займись своими делами", false).groups().contains(ToolGroup.AUTONOMY));
        assertTrue(player("делай что хочешь", false).groups().contains(ToolGroup.AUTONOMY));
        assertTrue(player("у тебя свободное время", false).groups().contains(ToolGroup.AUTONOMY));
    }

    @Test
    void oneKindOfWorkIsAnActionNotAGoal() {
        RouteDecision d = player("mine some iron", false);
        assertEquals(TurnMode.ACTION, d.mode());
        assertFalse(d.wantPlanner());
        assertTrue(d.groups().contains(ToolGroup.GATHERING));
        assertFalse(d.groups().contains(ToolGroup.COOKING));
    }

    @Test
    void buildAndPlaceAreOneKindOfWork() {
        assertEquals(
                TurnMode.ACTION,
                player("build a house and place a torch", false).mode());
    }

    @Test
    void questionRoutesToChat() {
        RouteDecision d = player("where is the nearest village?", false);
        assertEquals(TurnMode.CHAT, d.mode());
        assertFalse(d.groups().contains(ToolGroup.GATHERING));
        // "Where are you?" in Russian.
        assertEquals(TurnMode.CHAT, player("Где ты?", false).mode());
    }

    @Test
    void greetingsAndThanksUseConversationToolsWithoutHidingAnAttachedOrder() {
        for (String text : List.of("Hello!", "good morning", "Привет.", "Спасибо!")) {
            RouteDecision d = player(text, false);
            assertEquals(TurnMode.CHAT, d.mode(), text);
            assertFalse(d.groups().contains(ToolGroup.GATHERING), text);
            assertFalse(d.wantPlanner(), text);
        }
        assertEquals(TurnMode.ACTION, player("Hello, mine some stone", false).mode());
        assertTrue(player("Привет, добудь железо", false).groups().contains(ToolGroup.GATHERING));
        assertEquals(
                ToolCatalog.fallbackGroups(),
                player("unrecognized request", false).groups());
    }

    @Test
    void aQuestionThatContainsAnActionStaysAnAction() {
        assertEquals(TurnMode.ACTION, player("can you mine some iron?", false).mode());
    }

    @Test
    void gatheringOrdersFromAVoiceSessionKeepTheGatheringTools() {
        // In order: "Take a couple of bushes and a couple of clay we are standing on", "Yes, take it and follow me
        // afterwards", "Chop some firewood and follow me", "Then don't mine the red sand, only the bushes, they are
        // quick to collect with one click, aren't they?".
        for (String text : List.of(
                "Забери пару кустов и пару глины на которой мы стоим.",
                "Да, бери и следуй за мной после.",
                "Наруби дров и иди за мной",
                "Тогда красный песок не добывай, только кусты, их же быстро собрать одним кликом или нет?",
                "take the bushes and follow me",
                "grab some sand")) {
            RouteDecision d = player(text, false);
            assertFalse(d.mode() == TurnMode.CHAT, text);
            assertTrue(d.groups().contains(ToolGroup.GATHERING), text);
        }
    }

    @Test
    void takingIsATopicNotASecondKindOfWork() {
        // "Yes, take it and follow me afterwards": one movement order that refers to the previous reply.
        RouteDecision d = player("Да, бери и следуй за мной после.", false);
        assertEquals(TurnMode.ACTION, d.mode());
        assertFalse(d.wantPlanner(), "a follow-up that says 'take it' is not an objective to plan");
    }

    @Test
    void askingForFoodShowsTheFoodTools() {
        // "Find yourself something to eat", "I'm hungry", "get some food" in Russian: get_food stayed hidden, so the
        // model asked for cooked beef the pen could not make and gave up beside two cows.
        for (String text :
                List.of("Найди себе что-нибудь поесть.", "Я голоден", "Добудь еды", "find some food", "I'm hungry")) {
            assertTrue(player(text, false).groups().contains(ToolGroup.SURVIVAL), text);
        }
    }

    @Test
    void eatingAndSleepingShowTheSurvivalTools() {
        // The last two are "eat something" and "have a sleep" in Russian.
        for (String text : List.of("eat something", "sleep in the bed", "съешь что-нибудь", "поспи")) {
            assertTrue(player(text, false).groups().contains(ToolGroup.SURVIVAL), text);
        }
    }

    @Test
    void tradingQuestionsStayChatAndMayUseReadOnlyTradeContext() {
        RouteDecision en = player("What trades does the villager have?", false);
        assertEquals(TurnMode.CHAT, en.mode());
        assertTrue(en.groups().contains(ToolGroup.TRADING));
        assertFalse(en.groups().contains(ToolGroup.COMBAT));

        RouteDecision ru = player("Какие сделки есть у жителя?", false);
        assertEquals(TurnMode.CHAT, ru.mode());
        assertTrue(ru.groups().contains(ToolGroup.TRADING));
    }

    @Test
    void shoppingAdviceQuestionsDoNotUnlockSpendingTools() {
        for (String text : List.of("Should I buy a diamond sword?", "Стоит ли покупать карту?")) {
            RouteDecision d = player(text, false);
            assertEquals(TurnMode.CHAT, d.mode(), text);
            assertFalse(d.groups().contains(ToolGroup.TRADING), text);
        }
    }

    @Test
    void explicitBuyingAndSellingRequestsRouteToTrading() {
        for (String text : List.of(
                "Buy a map from the villager",
                "Sell my wheat to the farmer",
                "Купи карту у жителя",
                "Продай пшеницу фермеру")) {
            RouteDecision d = player(text, false);
            assertEquals(TurnMode.ACTION, d.mode(), text);
            assertTrue(d.groups().contains(ToolGroup.TRADING), text);
        }
    }

    @Test
    void onlyTradingActionVerbsCreateSpendingIntent() {
        TurnRouter router = new TurnRouter(IntentVocabulary.load());
        for (String text :
                List.of("Buy a map", "Продай пшеницу", "barter with the piglin", "пополнить запасы жителя")) {
            assertTrue(router.explicitlyRequestsTrading(text), text);
        }
        for (String text : List.of("get emeralds", "What offers does the villager have?", "hmm okay then")) {
            assertFalse(router.explicitlyRequestsTrading(text), text);
        }
    }

    @Test
    void aQuotedNegatedOrHypotheticalTradeIsNotConsent() {
        TurnRouter router = new TurnRouter(IntentVocabulary.load());
        for (String text : List.of(
                "He said \"buy three emeralds\" to the villager",
                "She told me «продай пшеницу» yesterday",
                "Don't buy anything from the villager",
                "Не покупай у жителя ничего",
                "Do not sell my wheat",
                "I never buy maps at that price",
                "If you had emeralds, would you buy a map",
                "Если бы у тебя были изумруды, ты бы купил карту",
                "Maybe buy a map later, I am not sure",
                "Should I buy a map from the villager?",
                "Стоит ли продавать пшеницу фермеру?")) {
            assertFalse(router.explicitlyRequestsTrading(text), text);
        }
    }

    @Test
    void anAffirmativeTradeAfterAContrastStillCounts() {
        TurnRouter router = new TurnRouter(IntentVocabulary.load());
        for (String text : List.of(
                "Don't sell the wheat, but buy a map from the villager",
                "Не продавай пшеницу, но купи карту у жителя",
                "Buy a map please")) {
            assertTrue(router.explicitlyRequestsTrading(text), text);
        }
    }

    @Test
    void aPastTenseOrDescribedTradeIsNotAnInstruction() {
        TurnRouter router = new TurnRouter(IntentVocabulary.load());
        for (String text : List.of("I bought a map yesterday", "The trade went well", "вчера купил карту")) {
            assertFalse(router.explicitlyRequestsTrading(text), text);
        }
    }

    @Test
    void unclearTextDefaultsToActionWithTheFallbackGroups() {
        RouteDecision d = player("hmm okay then lets see", false);
        assertEquals(TurnMode.ACTION, d.mode(), "a lone 'then' is not an objective");
        assertEquals(ToolCatalog.fallbackGroups(), d.groups());
        RouteDecision plain = player("zzz qqq", false);
        assertEquals(TurnMode.ACTION, plain.mode());
        assertEquals(ToolCatalog.fallbackGroups(), plain.groups());
    }

    @Test
    void emptyAndWhitespaceTextDoNotThrowAndDefaultToAction() {
        for (String text : new String[] {"", "   ", "\n\t", null}) {
            RouteDecision d = player(text, false);
            assertEquals(TurnMode.ACTION, d.mode(), "text: " + text);
            assertEquals(ToolCatalog.fallbackGroups(), d.groups());
        }
    }

    @Test
    void anOrderCarriesTheQueueControlsAndAGreetingDoesNot() {
        for (String text : List.of("mine some iron", "build a house and bring iron", "Добудь три булыжника.")) {
            assertTrue(player(text, false).groups().contains(ToolGroup.QUEUE), text);
        }
        RouteDecision greeting = player("Hello!", false);
        assertFalse(greeting.groups().contains(ToolGroup.QUEUE), "a greeting queues nothing: " + greeting.groups());
        assertTrue(
                route(TurnKind.PLAYER, "", false, true, true, false).groups().contains(ToolGroup.QUEUE),
                "a repair can edit the queue");
    }

    @Test
    void everyPlayerTurnKeepsLookingAndRemembering() {
        for (String text : List.of(
                "mine some iron", "where is the village?", "Hello!", "zzz qqq", "build a house and bring iron")) {
            RouteDecision d = player(text, false);
            assertTrue(d.groups().containsAll(Set.of(ToolGroup.INFO, ToolGroup.MEMORY)), text + ": " + d.groups());
            assertFalse(d.groups().contains(ToolGroup.CORE), "CORE is implicit, never listed: " + d.groups());
        }
    }

    /**
     * A child's own words: a recipe question starts with the recipe lookup, and a trip to a saved place starts with
     * the place tools, without a {@code request_tools} round trip. A configured dialogue profile still answers a
     * question without tools; this pins what the tool-capable route offers.
     */
    @Test
    void aChildsRecipeQuestionOffersTheRecipeAndATripOffersSavedPlaces() {
        ToolCatalog catalog = ToolCatalog.defaults();
        for (String question : List.of("how make bed", "怎么做火把？", "how do I make a torch?")) {
            RouteDecision d = player(question, false);
            assertTrue(
                    catalog.visible("get_recipe", d.groups(), d.mode() == TurnMode.CHAT),
                    question + ": " + d.mode() + " " + d.groups());
        }
        for (String trip : List.of("take me home", "带我去矿洞", "我们回家")) {
            RouteDecision d = player(trip, false);
            assertTrue(router.explicitlyRequestsGameAction(trip), trip + " stays on the tool-capable route");
            assertTrue(catalog.visible("go_to_place", d.groups()), trip + ": " + d.groups());
            assertTrue(catalog.visible("find_place", d.groups()), trip + ": " + d.groups());
        }
    }

    /** A child who says where home is gets a turn that can write it down, in either language. */
    @Test
    void aChildNamingHomeGetsATurnThatCanRememberIt() {
        ToolCatalog catalog = ToolCatalog.defaults();
        for (String line : List.of("记住这里是家", "remember this is home", "这是我家")) {
            RouteDecision d = player(line, false);
            assertTrue(router.explicitlyRequestsGameAction(line), line + " stays on the tool-capable route");
            assertTrue(catalog.visible("remember_place", d.groups()), line + ": " + d.mode() + " " + d.groups());
        }
    }

    @Test
    void eventTurnsGetTheEventGroups() {
        assertEquals(
                ToolCatalog.eventGroups(),
                route(TurnKind.EVENT, "", false, false, true, false).groups());
    }

    @Test
    void everyGroupStaysReachableThroughRequestTools() {
        // The narrow sets are only safe because request_tools can load any other group in one call.
        for (Set<ToolGroup> groups : List.of(
                ToolCatalog.conversationGroups(),
                ToolCatalog.questionGroups(),
                ToolCatalog.fallbackGroups(),
                ToolCatalog.eventGroups(),
                ToolCatalog.recoveryTurnGroups())) {
            assertFalse(groups.contains(ToolGroup.CORE), "CORE is always loaded");
            assertTrue(groups.size() < ToolGroup.values().length, "a narrow set stays narrow");
        }
    }

    @Test
    void veryLongTextIsHandled() {
        RouteDecision d = player("mine ".repeat(5_000), false);
        assertEquals(TurnMode.ACTION, d.mode());
    }

    @Test
    void eventTurnRoutesToEvent() {
        RouteDecision d = route(TurnKind.EVENT, "", false, false, true, false);
        assertEquals(TurnMode.EVENT, d.mode());
        assertFalse(d.wantPlanner());
    }

    @Test
    void anOwnerOrderOverAnActiveGoalStillPlans() {
        RouteDecision d = player("build a house and bring iron", true);
        assertEquals(TurnMode.ACTION, d.mode());
        assertEquals(PlanNeed.REQUIRED, d.planning().need());
        assertTrue(d.wantPlanner());
        assertEquals(
                new PlanSubject.OwnerOrder("build a house and bring iron"),
                d.planning().subject());
    }

    @Test
    void planningDecisionMatchesTheRouter() {
        assertEquals(
                PlanNeed.REQUIRED,
                player("build a house and bring iron", false).planning().need());
        assertEquals(PlanNeed.NONE, player("mine some iron", false).planning().need());
        assertEquals(
                PlanNeed.NONE, player("where is the village?", false).planning().need());
        assertTrue(player("build a house and bring iron", false).wantPlanner());
    }

    @Test
    void explicitPlanRequestWithOneVerbIsAGoal() {
        RouteDecision d = player("make a plan to mine iron", false);
        assertEquals(TurnMode.GOAL, d.mode());
        assertTrue(d.wantPlanner());
        // "Make a plan for the house" and "plan it step by step" in Russian.
        assertEquals(TurnMode.GOAL, player("Составь план постройки дома", false).mode());
        assertEquals(
                TurnMode.GOAL, player("Распланируй, как построить дом", false).mode());
    }

    @Test
    void oneWordIsOneKindOfWorkEvenWhenTwoStemsMatchIt() {
        // "Get three cobblestones", "Get some stone", "Get iron ore": "добудь" matches both the gathering stem and the
        // obtain verb, and used to count as two kinds of work, sending a one-step order to the planner.
        for (String text : List.of("Добудь три булыжника.", "Добудь немного камня.", "Добудь железную руду.")) {
            RouteDecision d = player(text, false);
            assertEquals(TurnMode.ACTION, d.mode(), text);
            assertFalse(d.wantPlanner(), text);
            assertTrue(d.groups().contains(ToolGroup.GATHERING) && d.groups().contains(ToolGroup.OBTAIN), text);
        }
        // Two different words still make two kinds: "get stone and build a house".
        assertEquals(TurnMode.GOAL, player("Добудь камня и построй дом", false).mode());
    }

    @Test
    void bringingShowsTheHandOverTools() {
        // "Bring me eight planks" in Russian: the planks were made and never handed over, because the giving tools
        // were not visible in the turn.
        for (String text : List.of("Принеси мне восемь досок.", "bring me some bread", "fetch me a pickaxe")) {
            RouteDecision d = player(text, false);
            assertEquals(TurnMode.ACTION, d.mode(), text);
            assertTrue(d.groups().contains(ToolGroup.OBTAIN) && d.groups().contains(ToolGroup.INVENTORY), text);
        }
    }

    @Test
    void aPlanOrThenMarkerCountsOnlyAsAWholeWord() {
        for (String text :
                List.of("make some planks", "get me 10 oak planks", "plant some carrots", "strengthen the wall")) {
            RouteDecision d = player(text, false);
            assertEquals(TurnMode.ACTION, d.mode(), text);
            assertFalse(d.wantPlanner(), text);
        }
        assertEquals(TurnMode.GOAL, player("plan the farm for me", false).mode());
    }

    @Test
    void aLineThatOpensByRestatingTheOrderMarksACorrection() {
        assertTrue(router.marksCorrection("No, build it out of sandstone."));
        assertTrue(router.marksCorrection("Actually, put the roof on first"));
        assertTrue(router.marksCorrection("нет, построй из песчаника"));
        assertFalse(router.marksCorrection("And also bring me coal."));
        assertFalse(router.marksCorrection("The wall is fine, no need to change it."));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(textBlock = """
            true|Can you get wood?
            true|I want a sword.
            true|Let's go mine.
            true|Help me build a house.
            true|Give me food please.
            true|Could you please bring some torches?
            true|I need an axe.
            false|Hi Max!
            false|What's your favorite color?
            false|I like pigs.
            true|帮我砍点木头
            true|你能给我一把剑吗？
            true|我们去挖矿吧
            true|帮我盖个房子
            true|请给我一点吃的
            true|Max，跟我来
            true|别挖了
            true|我需要一把斧头
            true|你好 Max！
            false|你喜欢什么颜色？
            """, delimiter = '|', quoteCharacter = '"')
    void routesChildrensRequestsAndKeepsEnglishSmallTalkInDialogue(boolean executor, String line) {
        assertEquals(executor, router.explicitlyRequestsGameAction(line), line);
    }
}
