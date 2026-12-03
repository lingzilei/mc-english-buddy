package dev.friendai.agent.turn;

import dev.friendai.foundation.conversation.Audience;
import dev.friendai.foundation.speech.SpeechEmotion.Cue;
import dev.friendai.foundation.text.UserMessage;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Speaks only while the owner is in the game. A companion whose owner is away (free time keeps it working) has
 * nobody to talk to, so its replies are not broadcast to other players; free time keeps its own summary instead.
 */
public final class OwnerPresentSpeaker implements Speaker {
    private final Speaker inner;
    private final BooleanSupplier ownerOnline;

    public OwnerPresentSpeaker(Speaker inner, BooleanSupplier ownerOnline) {
        this.inner = inner;
        this.ownerOnline = ownerOnline;
    }

    @Override
    public void say(String text) {
        if (ownerOnline.getAsBoolean()) {
            inner.say(text);
        }
    }

    @Override
    public void say(String text, UUID addressee) {
        if (ownerOnline.getAsBoolean()) {
            inner.say(text, addressee);
        }
    }

    @Override
    public void say(String text, Audience audience, UUID addressee) {
        if (ownerOnline.getAsBoolean()) {
            inner.say(text, audience, addressee);
        }
    }

    @Override
    public void sayChat(String text, Audience audience, UUID addressee) {
        if (ownerOnline.getAsBoolean()) {
            inner.sayChat(text, audience, addressee);
        }
    }

    @Override
    public void streamSentence(
            long streamId, long sessionId, long sequence, String text, boolean last, UUID addressee) {
        if (ownerOnline.getAsBoolean()) {
            inner.streamSentence(streamId, sessionId, sequence, text, last, addressee);
        }
    }

    @Override
    public void streamSentence(
            long streamId,
            long sessionId,
            long sequence,
            String text,
            boolean last,
            Audience audience,
            UUID addressee) {
        if (ownerOnline.getAsBoolean()) {
            inner.streamSentence(streamId, sessionId, sequence, text, last, audience, addressee);
        }
    }

    @Override
    public void say(String text, Audience audience, UUID addressee, List<Cue> emotions) {
        if (ownerOnline.getAsBoolean()) inner.say(text, audience, addressee, emotions);
    }

    @Override
    public void streamSentence(
            long streamId,
            long sessionId,
            long sequence,
            String text,
            boolean last,
            Audience audience,
            UUID addressee,
            List<Cue> emotions) {
        if (ownerOnline.getAsBoolean()) {
            inner.streamSentence(streamId, sessionId, sequence, text, last, audience, addressee, emotions);
        }
    }

    @Override
    public void say(UserMessage message) {
        if (ownerOnline.getAsBoolean()) {
            inner.say(message);
        }
    }

    @Override
    public void say(UserMessage message, Audience audience, UUID addressee) {
        if (ownerOnline.getAsBoolean()) {
            inner.say(message, audience, addressee);
        }
    }

    @Override
    public void say(
            UserMessage message, Audience audience, UUID addressee, boolean chatOnly, Consumer<String> rendered) {
        if (ownerOnline.getAsBoolean()) {
            inner.say(message, audience, addressee, chatOnly, rendered);
        }
    }

    @Override
    public void thinking(boolean on) {
        inner.thinking(on);
    }

    @Override
    public void error(UserMessage message) {
        inner.error(message);
    }
}
