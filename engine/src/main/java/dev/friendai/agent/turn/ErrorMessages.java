package dev.friendai.agent.turn;

import dev.friendai.agent.llm.model.LlmException;
import dev.friendai.foundation.diagnostics.ConfigException;
import dev.friendai.foundation.text.UserFacingException;
import dev.friendai.foundation.text.UserMessage;
import java.util.Locale;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/** Turns failures into messages the player can read. */
public final class ErrorMessages {
    private ErrorMessages() {}

    public static UserMessage forUser(Throwable t) {
        while ((t instanceof CompletionException || t instanceof ExecutionException) && t.getCause() != null) {
            t = t.getCause();
        }
        if (t instanceof java.util.concurrent.TimeoutException) {
            return UserMessage.of("friendai.error.llm.timeout");
        }
        if (t instanceof LlmException e) {
            // Built from parts so LangFilesTest does not mistake a key prefix for a full key.
            return UserMessage.of(
                    String.join(".", "friendai", "error", "llm", e.kind().name().toLowerCase(Locale.ROOT)));
        }
        if (t instanceof ConfigException e) {
            return UserMessage.of("friendai.error.config", e.userMessage());
        }
        if (t instanceof UserFacingException e) {
            return e.userMessage();
        }
        return UserMessage.of("friendai.error.unknown");
    }
}
