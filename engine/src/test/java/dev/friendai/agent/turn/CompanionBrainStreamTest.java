package dev.friendai.agent.turn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.llm.model.LlmErrorKind;
import dev.friendai.agent.llm.model.LlmException;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.llm.stream.SpeechStreamBuffer;
import dev.friendai.agent.llm.stream.StreamDelta;
import dev.friendai.agent.llm.stream.StreamingLlmGateway;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.foundation.conversation.Audience;
import dev.friendai.foundation.speech.SpeechEmotion;
import dev.friendai.foundation.speech.SpeechEmotion.Cue;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.testutil.FakeGateway;
import dev.friendai.testutil.FakeToolExecutor;
import dev.friendai.testutil.ManualScheduler;
import dev.friendai.testutil.RecordingSpeaker;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CompanionBrainStreamTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private record Step(List<StreamDelta> deltas, LlmResponse response) {}

    private static final class StreamingGateway implements StreamingLlmGateway {
        final Queue<Step> steps = new ArrayDeque<>();
        final List<String> order = new ArrayList<>();

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            throw new UnsupportedOperationException("streaming only");
        }

        @Override
        public CompletableFuture<LlmResponse> completeStreaming(
                String system, List<Message> messages, List<ToolSpec> tools, Consumer<StreamDelta> onDelta) {
            Step step = steps.poll();
            if (step == null) return CompletableFuture.failedFuture(new IllegalStateException("no step"));
            step.deltas().forEach(onDelta);
            order.add("complete");
            return CompletableFuture.completedFuture(step.response());
        }
    }

    private static CompanionBrain brain(LlmGateway gateway, FakeToolExecutor tools, Speaker speaker) {
        return brain(gateway, tools, speaker, new ManualScheduler());
    }

    private static CompanionBrain brain(
            LlmGateway gateway, FakeToolExecutor tools, Speaker speaker, BrainScheduler scheduler) {
        return new CompanionBrain(
                () -> new Persona("Friendai", "friendly", "auto"),
                () -> new BrainSettings(8, 30, 0, 0),
                () -> gateway,
                tools,
                () -> "state",
                speaker,
                scheduler,
                AccessResolver.of(OWNER, new HashSet<>()::contains));
    }

    private static BrainEvent said(String text) {
        return new BrainEvent.PlayerSaid(OWNER, "Steve", text, BrainEvent.Source.CHAT);
    }

    /**
     * Records what reached the transport and throws where the test asks it to: a wasted close attempt, a broken chat
     * line, a failing thinking indicator or a failing error line.
     */
    private static final class FlakySpeaker implements Speaker {
        final RecordingSpeaker sent = new RecordingSpeaker();
        final Set<Long> failOnceAt = new HashSet<>();
        final List<String> rejected = new ArrayList<>();
        boolean failAllStreams;
        boolean failSay;
        boolean failThinking;
        boolean failError;
        int streamAttempts;

        @Override
        public void say(String text) {
            if (failSay) throw new IllegalStateException("say failed");
            sent.say(text);
        }

        @Override
        public void say(String text, UUID addressee) {
            if (failSay) throw new IllegalStateException("say failed");
            sent.say(text, addressee);
        }

        @Override
        public void streamSentence(
                long streamId, long sessionId, long sequence, String text, boolean last, UUID addressee) {
            streamAttempts++;
            if (failAllStreams || failOnceAt.remove(sequence)) {
                rejected.add(sequence + ":" + text);
                throw new IllegalStateException("stream failed at sequence " + sequence);
            }
            sent.streamSentence(streamId, sessionId, sequence, text, last, addressee);
        }

        @Override
        public void say(UserMessage message) {
            sent.say(message);
        }

        @Override
        public void thinking(boolean on) {
            if (failThinking) throw new IllegalStateException("thinking failed");
            sent.thinking(on);
        }

        @Override
        public void error(UserMessage message) {
            if (failError) throw new IllegalStateException("error failed");
            sent.errors.add(message);
        }
    }

    /** Holds scheduled work until the test drains it, so a delta can be queued behind a finished response. */
    private static final class QueueingScheduler implements BrainScheduler {
        private final ArrayDeque<Runnable> queued = new ArrayDeque<>();

        @Override
        public void execute(Runnable r) {
            queued.addLast(r);
        }

        @Override
        public void schedule(Runnable r, long delayMs) {
            queued.addLast(r);
        }

        @Override
        public long nowMillis() {
            return 0;
        }

        void drain() {
            while (!queued.isEmpty()) {
                queued.removeFirst().run();
            }
        }
    }

    /** Records each request's delta sink and answers from futures the test completes. */
    private static final class ScriptedStreamingGateway implements StreamingLlmGateway {
        final List<Consumer<StreamDelta>> deltas = new ArrayList<>();
        final Queue<CompletableFuture<LlmResponse>> answers = new ArrayDeque<>();

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            throw new UnsupportedOperationException("streaming only");
        }

        @Override
        public CompletableFuture<LlmResponse> completeStreaming(
                String system, List<Message> messages, List<ToolSpec> tools, Consumer<StreamDelta> onDelta) {
            deltas.add(onDelta);
            CompletableFuture<LlmResponse> answer = answers.poll();
            return answer == null
                    ? CompletableFuture.failedFuture(new IllegalStateException("no answer scripted"))
                    : answer;
        }
    }

    private static LlmResponse reply(String text) {
        return new LlmResponse(text, List.of(), StopReason.END, null);
    }

    @ParameterizedTest
    @CsvSource({"'<emo', 'tion:excited', '>'", "'［　Emo', 'TION　=　EXCITED', '　］'"})
    void splitEmotionTagsReachSpeechWithoutLeakingToChatOrChineseHints(String start, String value, String close) {
        ScriptedStreamingGateway gateway = new ScriptedStreamingGateway();
        var answer = new CompletableFuture<LlmResponse>();
        gateway.answers.add(answer);
        var speaker = new RecordingSpeaker();
        var scheduler = new QueueingScheduler();
        brain(gateway, new FakeToolExecutor(), speaker, scheduler).post(said("Did you see that?"));
        scheduler.drain();

        var delta = gateway.deltas.getFirst();
        delta.accept(new StreamDelta.Text(start));
        scheduler.drain();
        assertTrue(speaker.streamed.isEmpty());
        delta.accept(new StreamDelta.Text(value));
        scheduler.drain();
        assertTrue(speaker.streamed.isEmpty());
        delta.accept(new StreamDelta.Text(close + " We made it!"));
        scheduler.drain();
        assertEquals("We made it!", speaker.streamed.getFirst().text());
        assertEquals(List.of(new Cue(0, SpeechEmotion.EXCITED)), speaker.streamEmotions.getFirst());
        delta.accept(new StreamDelta.Text(" <emotion:unknown> Let's rest. [休息]"));
        answer.complete(reply(start + value + close + " We made it! <emotion:unknown> Let's rest. [休息]"));
        scheduler.drain();

        assertEquals(List.of("We made it! Let's rest. [休息]"), speaker.said);
        assertEquals(" Let's rest. [休息]", speaker.streamed.get(1).text());
        assertEquals(
                "FRIENDLY", speaker.streamEmotions.get(1).getFirst().emotion().name());
        assertEquals(0, speaker.streamEmotions.get(1).getFirst().offset());
    }

    @Test
    void streamingRecoversSpeechAfterAnUnclosedTagBeforeTheReplyEnds() {
        var gateway = new ScriptedStreamingGateway();
        var answer = new CompletableFuture<LlmResponse>();
        gateway.answers.add(answer);
        var speaker = new RecordingSpeaker();
        var scheduler = new QueueingScheduler();
        brain(gateway, new FakeToolExecutor(), speaker, scheduler).post(said("How are you?"));
        scheduler.drain();

        var delta = gateway.deltas.getFirst();
        delta.accept(new StreamDelta.Text("< emotion:cheerful"));
        scheduler.drain();
        assertTrue(speaker.streamed.isEmpty());
        delta.accept(new StreamDelta.Text(" Hi there!"));
        scheduler.drain();
        assertEquals(1, speaker.streamed.size());
        assertEquals("Hi there!", speaker.streamed.getFirst().text());
        assertEquals(List.of(new Cue(0, SpeechEmotion.CHEERFUL)), speaker.streamEmotions.getFirst());

        answer.complete(reply("< emotion:cheerful Hi there!"));
        scheduler.drain();
        assertEquals(List.of("Hi there!"), speaker.said);
        assertTrue(speaker.streamed.getLast().last());
        assertEquals("", speaker.streamed.getLast().text());
    }

    @Test
    void streamingGivesUpWaitingAfterThirtyTwoCharacters() {
        var gateway = new ScriptedStreamingGateway();
        var answer = new CompletableFuture<LlmResponse>();
        gateway.answers.add(answer);
        var speaker = new RecordingSpeaker();
        var scheduler = new QueueingScheduler();
        brain(gateway, new FakeToolExecutor(), speaker, scheduler).post(said("Did you find it?"));
        scheduler.drain();

        String prefix = "We found it! [emotion:" + "x".repeat(22);
        var delta = gateway.deltas.getFirst();
        delta.accept(new StreamDelta.Text(prefix));
        scheduler.drain();
        assertTrue(speaker.streamed.isEmpty());
        delta.accept(new StreamDelta.Text("x"));
        scheduler.drain();
        assertEquals(1, speaker.streamed.size());
        assertEquals("We found it!", speaker.streamed.getFirst().text());

        delta.accept(new StreamDelta.Text(" All is well!"));
        scheduler.drain();
        assertEquals(2, speaker.streamed.size());
        assertEquals(" All is well!", speaker.streamed.get(1).text());
        assertEquals(List.of(new Cue(0, SpeechEmotion.FRIENDLY)), speaker.streamEmotions.get(1));
        answer.complete(reply(prefix + "x All is well!"));
        scheduler.drain();
        assertEquals(List.of("We found it! All is well!"), speaker.said);
        assertTrue(speaker.streamed.getLast().last());
        assertEquals("", speaker.streamed.getLast().text());
    }

    @Test
    void finalChatAndSpeechRemoveATagExposedByTheReplyGuard() {
        var gateway = new StreamingGateway();
        String raw = "Look at [minecraft:emotion=sad] the furnace. [熔炉] </emotion>";
        gateway.steps.add(new Step(List.of(new StreamDelta.Text(raw)), reply(raw)));
        var speaker = new RecordingSpeaker();
        brain(gateway, new FakeToolExecutor(), speaker).post(said("Where is the furnace?"));

        String text = "Look at the furnace. [熔炉]";
        assertEquals(List.of(text), speaker.said);
        assertEquals(text, speaker.streamed.getFirst().text());
        assertTrue(speaker.streamed.getFirst().last());
    }

    @Test
    void anInlineTagSplitAcrossDeltasChangesTheRestOfTheSentenceAndTheNextSentence() {
        var gateway = new ScriptedStreamingGateway();
        var answer = new CompletableFuture<LlmResponse>();
        gateway.answers.add(answer);
        var speaker = new RecordingSpeaker();
        var scheduler = new QueueingScheduler();
        brain(gateway, new FakeToolExecutor(), speaker, scheduler).post(said("Did you see that?"));
        scheduler.drain();

        var delta = gateway.deltas.getFirst();
        delta.accept(new StreamDelta.Text("Just dirt, <emo"));
        scheduler.drain();
        delta.accept(new StreamDelta.Text("tion:exc"));
        scheduler.drain();
        assertTrue(speaker.streamed.isEmpty());
        delta.accept(new StreamDelta.Text("ited> wait, those are diamonds!"));
        scheduler.drain();
        assertEquals(
                "Just dirt, wait, those are diamonds!",
                speaker.streamed.getFirst().text());
        assertEquals(
                List.of(new Cue(0, SpeechEmotion.FRIENDLY), new Cue(11, SpeechEmotion.EXCITED)),
                speaker.streamEmotions.getFirst());

        delta.accept(new StreamDelta.Text(" We found them, <emotion:proud> good work!"));
        scheduler.drain();
        assertEquals(" We found them, good work!", speaker.streamed.get(1).text());
        assertEquals(
                List.of(new Cue(0, SpeechEmotion.EXCITED), new Cue(16, SpeechEmotion.PROUD)),
                speaker.streamEmotions.get(1));
        answer.complete(reply(
                "Just dirt, <emotion:excited> wait, those are diamonds! We found them, <emotion:proud> good work!"));
        scheduler.drain();
        assertEquals(List.of("Just dirt, wait, those are diamonds! We found them, good work!"), speaker.said);
    }

    @Test
    void theFinalReplyKeepsAnInlineChangeAfterTheGuardRedactsText() {
        var gateway = new FakeGateway();
        gateway.enqueue(reply("<emotion:calm>I see minecraft:stone, <emotion:excited> but look at those diamonds!"));
        var speaker = new RecordingSpeaker();
        brain(gateway, new FakeToolExecutor(), speaker).post(said("What do you see?"));

        String text = "I see stone, but look at those diamonds!";
        assertEquals(List.of(text), speaker.said);
        assertEquals(
                List.of(List.of(new Cue(0, SpeechEmotion.CALM), new Cue(text.indexOf("but"), SpeechEmotion.EXCITED))),
                speaker.replyEmotions);
    }

    @Test
    void anUntaggedOrdinaryReplyUsesFriendlyDelivery() {
        var gateway = new FakeGateway();
        gateway.enqueue(reply("Hi there."));
        var speaker = new RecordingSpeaker();
        brain(gateway, new FakeToolExecutor(), speaker).post(said("Hello!"));

        assertEquals(List.of("Hi there."), speaker.said);
        assertEquals(
                "FRIENDLY",
                speaker.replyEmotions.getFirst().getFirst().emotion().name());
    }

    @Test
    void aNonStreamingGuardedReplyKeepsItsDeliveryAndTheToolCall() {
        var gateway = new FakeGateway();
        gateway.enqueue(FakeGateway.calls(
                "<emotion:cheerful> I can check minecraft:stone.", FakeGateway.call("q1", "queue_add")));
        gateway.enqueue(reply("[silent]"));
        var tools = new FakeToolExecutor().offers("queue_add");
        var speaker = new RecordingSpeaker();
        brain(gateway, tools, speaker).post(said("mine 3 stone"));

        assertEquals(List.of("queue_add"), tools.executed);
        assertEquals(List.of("I can check stone."), speaker.said);
        assertEquals(List.of(List.of(new Cue(0, SpeechEmotion.CHEERFUL))), speaker.replyEmotions);
    }

    @Test
    void aTaggedSilentTurnStillSaysNothing() {
        var gateway = new StreamingGateway();
        String text = "<emotion:cheerful> [silent]";
        gateway.steps.add(new Step(List.of(new StreamDelta.Text(text)), reply(text)));
        var speaker = new RecordingSpeaker();
        brain(gateway, new FakeToolExecutor(), speaker).post(said("No news?"));
        assertTrue(speaker.said.isEmpty());
        assertTrue(speaker.streamed.isEmpty());
    }

    @Test
    void anEmptyEnvelopeIsReconstructedFromTextIncrements() {
        StreamingGateway gateway = new StreamingGateway();
        gateway.steps.add(new Step(
                List.of(new StreamDelta.Text("Hel"), new StreamDelta.Text("lo"), new StreamDelta.Done()),
                new LlmResponse("", List.of(), StopReason.END, new Usage(1, 2))));
        FakeToolExecutor tools = new FakeToolExecutor();
        RecordingSpeaker speaker = new RecordingSpeaker();

        brain(gateway, tools, speaker).post(new BrainEvent.PlayerSaid(OWNER, "Steve", "hi", BrainEvent.Source.CHAT));

        assertTrue(speaker.said.stream().anyMatch(line -> line.contains("Hello")), speaker.said.toString());
        assertTrue(gateway.order.contains("complete"));
        assertTrue(tools.executed.isEmpty(), "text increments never execute a tool");
    }

    @Test
    void aCancelledStreamCannotSpeakOrExecute() {
        CompletableFuture<LlmResponse> pending = new CompletableFuture<>();
        StreamingLlmGateway gateway = new StreamingLlmGateway() {
            @Override
            public CompletableFuture<LlmResponse> complete(
                    String system, List<Message> messages, List<ToolSpec> tools) {
                throw new UnsupportedOperationException("streaming only");
            }

            @Override
            public CompletableFuture<LlmResponse> completeStreaming(
                    String system, List<Message> messages, List<ToolSpec> tools, Consumer<StreamDelta> onDelta) {
                onDelta.accept(new StreamDelta.Text("Late."));
                onDelta.accept(new StreamDelta.ToolCall(0, "c", "mine", "{}"));
                return pending;
            }
        };
        FakeToolExecutor tools = new FakeToolExecutor();
        RecordingSpeaker speaker = new RecordingSpeaker();
        CompanionBrain brain = brain(gateway, tools, speaker);

        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "mine", BrainEvent.Source.CHAT));
        brain.cancel();
        pending.complete(new LlmResponse("", List.of(), StopReason.END, null));

        assertTrue(speaker.said.isEmpty(), speaker.said.toString());
        assertTrue(tools.executed.isEmpty(), "a cancelled stream has no effect");
    }

    @Test
    void aCancelledTurnCancelsTheStreamingRequest() {
        CompletableFuture<LlmResponse> pending = new CompletableFuture<>();
        StreamingLlmGateway gateway = new StreamingLlmGateway() {
            @Override
            public CompletableFuture<LlmResponse> complete(
                    String system, List<Message> messages, List<ToolSpec> tools) {
                throw new UnsupportedOperationException("streaming only");
            }

            @Override
            public CompletableFuture<LlmResponse> completeStreaming(
                    String system, List<Message> messages, List<ToolSpec> tools, Consumer<StreamDelta> onDelta) {
                return pending;
            }
        };
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), new RecordingSpeaker());

        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "hi", BrainEvent.Source.CHAT));
        brain.cancel();

        assertTrue(pending.isCancelled(), "a stop must release the request it started, not only ignore its answer");
    }

    @Test
    void theFirstSafeSentenceSpeaksBeforeTheStreamCompletes() {
        CompletableFuture<LlmResponse> pending = new CompletableFuture<>();
        StreamingLlmGateway gateway = new StreamingLlmGateway() {
            @Override
            public CompletableFuture<LlmResponse> complete(
                    String system, List<Message> messages, List<ToolSpec> tools) {
                throw new UnsupportedOperationException("streaming only");
            }

            @Override
            public CompletableFuture<LlmResponse> completeStreaming(
                    String system, List<Message> messages, List<ToolSpec> tools, Consumer<StreamDelta> onDelta) {
                onDelta.accept(new StreamDelta.Text("Hello. There."));
                return pending;
            }
        };
        RecordingSpeaker speaker = new RecordingSpeaker();
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);

        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "hi", BrainEvent.Source.CHAT));

        assertEquals(
                "Hello. There.",
                speaker.streamed.stream().map(RecordingSpeaker.Streamed::text).reduce("", String::concat));
        pending.complete(new LlmResponse("Hello. There.", List.of(), StopReason.END, null));
        assertEquals(
                "Hello. There.",
                speaker.streamed.stream().map(RecordingSpeaker.Streamed::text).reduce("", String::concat));
        assertTrue(speaker.streamed.getLast().last());
        assertTrue(
                speaker.streamed.stream().allMatch(frame -> frame.audience() == Audience.PUBLIC),
                "the brain streams the turn's public intent and the speaker decides how it sounds: "
                        + speaker.streamed);
    }

    @Test
    void anActionTurnReleasesNoEarlyFrameBeforeAdmission() {
        StreamingGateway gateway = new StreamingGateway();
        gateway.steps.add(new Step(
                List.of(new StreamDelta.Text("Queued."), new StreamDelta.Done()),
                FakeGateway.calls("Queued.", FakeGateway.call("q1", "queue_add"))));
        gateway.steps.add(new Step(
                List.of(new StreamDelta.Text("I could not queue it."), new StreamDelta.Done()),
                reply("I could not queue it.")));
        FakeToolExecutor tools = new FakeToolExecutor().offers("queue_add");
        tools.results.put("queue_add", new ArrayDeque<>(List.of(ToolResult.error("unknown tool 'teleport'"))));
        RecordingSpeaker speaker = new RecordingSpeaker();

        brain(gateway, tools, speaker).post(said("mine 3 stone"));

        assertEquals(List.of("queue_add"), tools.executed);
        assertTrue(
                speaker.streamed.stream().noneMatch(frame -> frame.text().contains("Queued.")),
                "an unadmitted start claim is never streamed: " + speaker.streamed);
        assertEquals(List.of("I could not queue it."), speaker.said, "the grounded answer speaks once");
    }

    @Test
    void streamedSpeechIsOrderedAndTheFullReplyIsRecordedOnce() {
        StreamingGateway gateway = new StreamingGateway();
        gateway.steps.add(new Step(
                List.of(new StreamDelta.Text("Hello there. Second."), new StreamDelta.Done()),
                new LlmResponse("", List.of(), StopReason.END, new Usage(1, 2))));
        FakeToolExecutor tools = new FakeToolExecutor();
        RecordingSpeaker speaker = new RecordingSpeaker();

        brain(gateway, tools, speaker).post(new BrainEvent.PlayerSaid(OWNER, "Steve", "hi", BrainEvent.Source.CHAT));

        assertFalse(speaker.streamed.isEmpty(), "a streaming turn sends streamed speech");
        assertEquals(1, speaker.streamed.stream().filter(s -> s.last()).count(), "exactly one last sentence");
        assertEquals(
                "Hello there. Second.",
                speaker.streamed.stream().map(RecordingSpeaker.Streamed::text).reduce("", String::concat));
        assertEquals(1, speaker.said.size(), "the full reply reaches chat once");
        assertTrue(speaker.said.getFirst().contains("Hello there. Second."));
    }

    @Test
    void aGuardedFinalAnswerSpeaksWhenTheRawReplyNoLongerMatchesIt() {
        StreamingGateway gateway = new StreamingGateway();
        gateway.steps.add(new Step(
                List.of(
                        new StreamDelta.Text("The "),
                        new StreamDelta.Text("minecraft:vault"),
                        new StreamDelta.Text(" holds your gold."),
                        new StreamDelta.Done()),
                reply("The minecraft:vault holds your gold.")));
        FakeToolExecutor tools = new FakeToolExecutor();
        RecordingSpeaker speaker = new RecordingSpeaker();

        brain(gateway, tools, speaker).post(said("where is my gold?"));

        String spoken =
                speaker.streamed.stream().map(RecordingSpeaker.Streamed::text).reduce("", String::concat);
        assertTrue(spoken.contains("vault holds your gold"), "the owner hears the answer: " + speaker.streamed);
        assertFalse(spoken.contains("minecraft:"), "the guard's redaction is never spoken");
        assertEquals(
                1,
                speaker.streamed.stream()
                        .filter(RecordingSpeaker.Streamed::last)
                        .count());
        assertTrue(
                speaker.said.stream().anyMatch(line -> line.contains("vault holds your gold")),
                speaker.said.toString());
    }

    @Test
    void aGuardedFinalAnswerSpeaksOnceWhenNothingWasStreamedEarly() {
        StreamingGateway gateway = new StreamingGateway();
        gateway.steps.add(new Step(
                List.of(new StreamDelta.Text("The minecraft:vault holds it."), new StreamDelta.Done()),
                reply("The minecraft:vault holds it.")));
        FakeToolExecutor tools = new FakeToolExecutor();
        RecordingSpeaker speaker = new RecordingSpeaker();

        brain(gateway, tools, speaker).post(said("where is my gold?"));

        assertEquals(1, speaker.streamed.size(), speaker.streamed.toString());
        assertEquals("The vault holds it.", speaker.streamed.getFirst().text());
        assertTrue(speaker.streamed.getFirst().last());
    }

    @Test
    void everyStreamedRequestCarriesAFreshValidIdentity() {
        StreamingGateway gateway = new StreamingGateway();
        gateway.steps.add(new Step(
                List.of(new StreamDelta.Text("One."), new StreamDelta.Done()),
                new LlmResponse("One.", List.of(), StopReason.END, null)));
        gateway.steps.add(new Step(
                List.of(new StreamDelta.Text("Two."), new StreamDelta.Done()),
                new LlmResponse("Two.", List.of(), StopReason.END, null)));
        FakeToolExecutor tools = new FakeToolExecutor();
        RecordingSpeaker speaker = new RecordingSpeaker();
        CompanionBrain brain = brain(gateway, tools, speaker);

        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "how are you?", BrainEvent.Source.CHAT));
        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "what is new?", BrainEvent.Source.CHAT));

        assertEquals(4, speaker.streamed.size(), speaker.streamed.toString());
        for (int i = 0; i < speaker.streamed.size(); i++) {
            RecordingSpeaker.Streamed streamed = speaker.streamed.get(i);
            assertTrue(streamed.streamId() >= 1 && streamed.sessionId() >= 1, "a positive identity: " + streamed);
            assertEquals(streamed.streamId(), streamed.sessionId(), "one identity per request: " + streamed);
            assertEquals(i % 2, streamed.sequence(), "each request restarts its sequence: " + streamed);
        }
        assertNotEquals(
                speaker.streamed.get(0).streamId(),
                speaker.streamed.get(2).streamId(),
                "a second reply must not reuse the first reply's stream: " + speaker.streamed);
    }

    @Test
    void anIncompleteEarlyStreamReportsOneNotice() {
        CompletableFuture<LlmResponse> pending = new CompletableFuture<>();
        List<Consumer<StreamDelta>> late = new ArrayList<>();
        StreamingLlmGateway gateway = new StreamingLlmGateway() {
            @Override
            public CompletableFuture<LlmResponse> complete(
                    String system, List<Message> messages, List<ToolSpec> tools) {
                throw new UnsupportedOperationException("streaming only");
            }

            @Override
            public CompletableFuture<LlmResponse> completeStreaming(
                    String system, List<Message> messages, List<ToolSpec> tools, Consumer<StreamDelta> onDelta) {
                late.add(onDelta);
                onDelta.accept(new StreamDelta.Text("Hello."));
                return pending;
            }
        };
        RecordingSpeaker speaker = new RecordingSpeaker();
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);
        List<String> direct = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onDirectLine(String key) {
                direct.add(key);
            }
        });
        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "hi", BrainEvent.Source.CHAT));
        late.getFirst().accept(new StreamDelta.Text("```unfinished"));
        pending.complete(new LlmResponse("Hello. ```unfinished", List.of(), StopReason.END, null));

        assertEquals(List.of(), speaker.errors, "no technical error line reaches the player");
        assertEquals(
                List.of(UserMessage.of("friendai.voice.stream_incomplete")),
                speaker.messages,
                "the companion says in chat that its voice cut out; streamed=" + speaker.streamed);
        assertTrue(direct.contains("friendai.voice.stream_incomplete"), "direct=" + direct);
    }

    @Test
    void unsafeEarlyTextIsNotStreamed() {
        StreamingGateway gateway = new StreamingGateway();
        gateway.steps.add(new Step(
                List.of(new StreamDelta.Text("The hive is at 10 20 30."), new StreamDelta.Done()),
                new LlmResponse("The hive is at 10 20 30.", List.of(), StopReason.END, null)));
        RecordingSpeaker speaker = new RecordingSpeaker();

        brain(gateway, new FakeToolExecutor(), speaker)
                .post(new BrainEvent.PlayerSaid(OWNER, "Steve", "hi", BrainEvent.Source.CHAT));

        assertTrue(
                speaker.streamed.stream().noneMatch(frame -> frame.text().contains("10 20 30")),
                "the raw coordinate never reaches speech: " + speaker.streamed);
        assertTrue(speaker.said.stream().noneMatch(line -> line.contains("10 20 30")), speaker.said.toString());
        assertEquals(
                "The hive is.",
                speaker.streamed.stream().map(RecordingSpeaker.Streamed::text).reduce("", String::concat),
                "the guarded answer is still spoken once");
        assertTrue(speaker.streamed.getLast().last());
    }

    @Test
    void nullStreamCompletionKeepsEarlySpeechIncompleteAndAllowsAnotherTurn() {
        StreamingGateway gateway = new StreamingGateway();
        gateway.steps.add(new Step(List.of(new StreamDelta.Text("First. Second.")), null));
        gateway.steps.add(new Step(List.of(), new LlmResponse("New reply.", List.of(), StopReason.END, null)));
        RecordingSpeaker speaker = new RecordingSpeaker();
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);
        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "hi", BrainEvent.Source.CHAT));

        assertEquals(List.of(UserMessage.of("friendai.agent.reply_unavailable")), speaker.messages);
        assertEquals(1, speaker.streamed.size());
        assertFalse(speaker.streamed.getFirst().last());
        assertFalse(brain.isThinking());

        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "again", BrainEvent.Source.CHAT));
        assertEquals(List.of("New reply."), speaker.said);
        assertFalse(brain.isThinking());
    }

    @Test
    void cancelDropsLaterEarlySentences() {
        CompletableFuture<LlmResponse> pending = new CompletableFuture<>();
        List<Consumer<StreamDelta>> late = new ArrayList<>();
        StreamingLlmGateway gateway = new StreamingLlmGateway() {
            @Override
            public CompletableFuture<LlmResponse> complete(
                    String system, List<Message> messages, List<ToolSpec> tools) {
                throw new UnsupportedOperationException("streaming only");
            }

            @Override
            public CompletableFuture<LlmResponse> completeStreaming(
                    String system, List<Message> messages, List<ToolSpec> tools, Consumer<StreamDelta> onDelta) {
                late.add(onDelta);
                onDelta.accept(new StreamDelta.Text("First. Second."));
                return pending;
            }
        };
        RecordingSpeaker speaker = new RecordingSpeaker();
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);
        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "hi", BrainEvent.Source.CHAT));
        assertEquals(1, speaker.streamed.size());
        brain.cancel();
        late.getFirst().accept(new StreamDelta.Text("Third."));
        pending.complete(new LlmResponse("First. Second. Third.", List.of(), StopReason.END, null));

        assertEquals(
                "First. Second.",
                speaker.streamed.stream().map(RecordingSpeaker.Streamed::text).reduce("", String::concat));
    }

    @Test
    void toolFragmentsExecuteOnceOnlyAfterTheCompleteResponse() {
        StreamingGateway gateway = new StreamingGateway();
        gateway.steps.add(new Step(
                List.of(
                        new StreamDelta.ToolCall(0, "c1", "mine", "{\"block\""),
                        new StreamDelta.ToolCall(0, "", "", ":\"stone\"}"),
                        new StreamDelta.Done()),
                new LlmResponse("", List.of(), StopReason.END, new Usage(1, 2))));
        gateway.steps.add(new Step(
                List.of(new StreamDelta.Text("Done.")),
                new LlmResponse("Done.", List.of(), StopReason.END, new Usage(1, 1))));
        FakeToolExecutor tools = new FakeToolExecutor().offers("mine");
        RecordingSpeaker speaker = new RecordingSpeaker();

        brain(gateway, tools, speaker)
                .post(new BrainEvent.PlayerSaid(OWNER, "Steve", "mine stone", BrainEvent.Source.CHAT));

        assertEquals(List.of("mine"), tools.executed);
        assertTrue(gateway.order.contains("complete"));
    }

    @Test
    void aThrowingSpeakerCannotLeaveTheBrainThinking() {
        ScriptedStreamingGateway gateway = new ScriptedStreamingGateway();
        CompletableFuture<LlmResponse> first = new CompletableFuture<>();
        gateway.answers.add(first);
        gateway.answers.add(CompletableFuture.completedFuture(reply("Fine.")));
        FlakySpeaker speaker = new FlakySpeaker();
        speaker.failOnceAt.add(1L);
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);

        brain.post(said("hi"));
        gateway.deltas.getFirst().accept(new StreamDelta.Text("Hello."));
        gateway.deltas.getFirst().accept(new StreamDelta.Text(" There."));
        first.complete(reply("Hello. There."));

        assertFalse(brain.isThinking(), "a failed frame must not leave the brain thinking");
        assertFalse(brain.hasPendingWork());
        assertEquals(List.of("Hello. There."), speaker.sent.said, "the full reply still reaches chat");
        assertTrue(speaker.sent.streamed.getLast().last(), "the stream is closed: " + speaker.sent.streamed);

        brain.post(said("again"));
        assertEquals(2, gateway.deltas.size(), "the next message is answered");
        assertFalse(brain.isThinking());
    }

    @Test
    void aTransientFrameFailureClosesWithoutASequenceGap() {
        ScriptedStreamingGateway gateway = new ScriptedStreamingGateway();
        CompletableFuture<LlmResponse> first = new CompletableFuture<>();
        gateway.answers.add(first);
        FlakySpeaker speaker = new FlakySpeaker();
        speaker.failOnceAt.add(1L);
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);

        brain.post(said("hi"));
        gateway.deltas.getFirst().accept(new StreamDelta.Text("Hello."));
        gateway.deltas.getFirst().accept(new StreamDelta.Text(" There."));
        first.complete(reply("Hello. There."));

        List<RecordingSpeaker.Streamed> frames = speaker.sent.streamed;
        for (int i = 0; i < frames.size(); i++) {
            assertEquals(i, frames.get(i).sequence(), "contiguous sequences: " + frames);
        }
        assertEquals(1, frames.stream().filter(RecordingSpeaker.Streamed::last).count(), frames.toString());
        assertTrue(
                frames.stream().noneMatch(frame -> frame.text().contains("There")),
                "the failed sentence is not retried: " + frames);
        assertTrue(speaker.rejected.contains("1: There."), speaker.rejected.toString());

        SpeechStreamBuffer buffer = new SpeechStreamBuffer();
        buffer.beginSession(1);
        for (RecordingSpeaker.Streamed frame : frames) {
            buffer.offer(new SpeechStreamBuffer.Sentence(
                    frame.streamId(), frame.sessionId(), frame.sequence(), frame.text(), frame.last()));
        }
        assertFalse(buffer.incomplete(frames.getFirst().streamId()), "the client stream is completed");
    }

    @Test
    void aPersistentSpeechFailureDoesNotPreventTheNextTurn() {
        ScriptedStreamingGateway gateway = new ScriptedStreamingGateway();
        gateway.answers.add(CompletableFuture.completedFuture(reply("Hello.")));
        gateway.answers.add(CompletableFuture.completedFuture(reply("Again.")));
        FlakySpeaker speaker = new FlakySpeaker();
        speaker.failAllStreams = true;
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);

        brain.post(said("hi"));

        assertEquals(2, speaker.streamAttempts, "one text attempt and one close attempt: " + speaker.rejected);
        assertFalse(brain.isThinking());
        assertFalse(brain.hasPendingWork());

        brain.post(said("again"));
        assertEquals(2, gateway.deltas.size(), "the next message is still processed");
        assertFalse(brain.isThinking());
    }

    @Test
    void staleDeltasCannotSpeakInTheNextRequest() {
        ScriptedStreamingGateway gateway = new ScriptedStreamingGateway();
        CompletableFuture<LlmResponse> first = new CompletableFuture<>();
        CompletableFuture<LlmResponse> second = new CompletableFuture<>();
        gateway.answers.add(first);
        gateway.answers.add(second);
        RecordingSpeaker speaker = new RecordingSpeaker();
        QueueingScheduler scheduler = new QueueingScheduler();
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker, scheduler);

        brain.post(said("one"));
        gateway.deltas.getFirst().accept(new StreamDelta.Text("One."));
        scheduler.drain();
        first.complete(reply("One."));
        scheduler.drain();
        assertFalse(brain.isThinking());
        int completedFrames = speaker.streamed.size();

        gateway.deltas.getFirst().accept(new StreamDelta.Text(" Later."));
        scheduler.drain();
        assertEquals(completedFrames, speaker.streamed.size(), "a completed request accepts no queued delta");

        brain.post(said("two"));
        gateway.deltas.getFirst().accept(new StreamDelta.Text(" Stale."));
        scheduler.drain();
        assertEquals(completedFrames, speaker.streamed.size(), "an old delta cannot speak in the next request");

        gateway.deltas.get(1).accept(new StreamDelta.Text("Two."));
        scheduler.drain();
        second.complete(reply("Two."));
        scheduler.drain();

        assertEquals(
                "One.Two.",
                speaker.streamed.stream().map(RecordingSpeaker.Streamed::text).reduce("", String::concat));
    }

    @Test
    void aThrowingSayStillEndsTheTurnAndProcessesQueuedWork() {
        FakeGateway gateway = new FakeGateway();
        gateway.enqueue(FakeGateway.text("one"));
        gateway.enqueue(FakeGateway.text("two"));
        FlakySpeaker speaker = new FlakySpeaker();
        speaker.failSay = true;
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);

        brain.post(said("first"));

        assertFalse(brain.isThinking(), "a broken chat line must not skip the turn cleanup");
        assertFalse(brain.hasPendingWork());
        brain.post(said("second"));
        assertEquals(2, gateway.requests.size(), "the next turn still runs");
        assertFalse(brain.isThinking());
    }

    @Test
    void aThrowingThinkingCannotStallTheTurnLoop() {
        FakeGateway gateway = new FakeGateway();
        gateway.enqueue(FakeGateway.text("one"));
        gateway.enqueue(FakeGateway.text("two"));
        FlakySpeaker speaker = new FlakySpeaker();
        speaker.failThinking = true;
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);

        brain.post(said("first"));

        assertEquals(1, gateway.requests.size(), "the turn runs even when the thinking indicator fails");
        assertFalse(brain.isThinking());
        brain.post(said("second"));
        assertEquals(2, gateway.requests.size(), "the next turn still runs");
    }

    @Test
    void aThrowingErrorStillFinishesTheTurnCleanup() {
        FakeGateway gateway = new FakeGateway();
        gateway.enqueueFailure(new LlmException(LlmErrorKind.AUTH, "bad key"));
        gateway.enqueue(FakeGateway.text("back"));
        FlakySpeaker speaker = new FlakySpeaker();
        speaker.failError = true;
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);

        brain.post(said("hi"));

        assertFalse(brain.isThinking(), "a failed error line must not skip the turn cleanup");
        brain.post(said("again"));
        assertEquals(List.of("back"), speaker.sent.said);
    }
}
