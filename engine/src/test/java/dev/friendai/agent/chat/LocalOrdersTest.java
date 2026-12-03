package dev.friendai.agent.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.llm.model.ToolCall;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class LocalOrdersTest {
    private static String name(String text) {
        return LocalOrders.parse(text).map(ToolCall::name).orElse("UNKNOWN");
    }

    @Test
    void theSafeOrdersRunInBothLanguages() {
        assertEquals("follow_player", name("follow me"));
        assertEquals("follow_player", name("Follow me!"));
        assertEquals("follow_player", name("please follow me"));
        assertEquals("follow_player", name("иди за мной"));
        assertEquals("stay", name("stay here"));
        assertEquals("stay", name("жди здесь"));
        assertEquals("go_to", name("come here"));
        assertEquals("go_to", name("подойди ко мне"));
        assertEquals("stop", name("stop"));
        assertEquals("stop", name("остановись"));
        assertEquals("queue_show", name("status"));
        assertEquals("get_inventory", name("inventory"));
    }

    @Test
    void aPoliteQuestionIsStillAnOrder() {
        assertEquals("follow_player", name("can you follow me?"));
        assertEquals("stay", name("could you stay?"));
    }

    @Test
    void theSixMovementOrdersWorkInChinese() {
        assertEquals("follow_player", name("跟着我。"));
        assertEquals("stop", name("停下！"));
        ToolCall come = LocalOrders.parse("请，过来。").orElseThrow();
        assertEquals("go_to", come.name());
        assertEquals("owner", come.arguments().get("target").getAsString());
        assertEquals("stay", name("等一下。"));
        assertPace("快点！", "run");
        assertPace("慢点。", "walk");
    }

    @Test
    void englishWaitAndPaceUseTheExistingTools() {
        assertEquals("stay", name("wait a moment"));
        assertEquals("stay", name("wait a second"));
        assertPace("Hurry up, please.", "run");
        assertPace("Could you slow down?", "walk");
        assertPace("go faster", "run");
        assertPace("go slower", "walk");
    }

    @Test
    void onlyCompleteAffirmativeOrdersRunLocally() {
        for (String text : new String[] {
            "don't follow me",
            "He said \"stop\".",
            "\"follow me\"",
            "if you see a creeper, stop",
            "maybe slow down",
            "follow me and get some wood",
            "come? here",
            "如果看到苦力怕就停下",
            "别跟着我",
            "别快点",
            "他说「等一下」",
            "“过来”",
            "可能要慢点",
            "跟我走，然后拿木头"
        }) {
            assertTrue(LocalOrders.parse(text).isEmpty(), text);
        }
    }

    private static void assertPace(String text, String mode) {
        ToolCall call = LocalOrders.parse(text).orElseThrow();
        assertEquals("set_pace", call.name());
        assertEquals(mode, call.arguments().get("mode").getAsString());
    }

    @Test
    void questionsAndRetellingsStayWithTheModel() {
        assertTrue(LocalOrders.parse("why did you follow me?").isEmpty());
        assertTrue(LocalOrders.parse("what are you doing?").isEmpty());
        assertTrue(LocalOrders.parse("you followed me!").isEmpty());
        assertTrue(LocalOrders.parse("how far can you go?").isEmpty());
        assertTrue(LocalOrders.parse("почему ты за мной идешь?").isEmpty());
        assertTrue(LocalOrders.parse("что ты делаешь?").isEmpty());
        assertTrue(LocalOrders.parse("").isEmpty());
        assertTrue(LocalOrders.parse("bring me diamonds").isEmpty());
    }

    @Test
    void theCallCarriesTheSameArgumentsTheModelWouldUse() {
        Optional<ToolCall> come = LocalOrders.parse("come here");
        assertTrue(come.isPresent());
        assertEquals("go_to", come.get().name());
        assertEquals("owner", come.get().arguments().get("target").getAsString());
        assertFalse(come.get().rawArguments().isBlank());
    }
}
