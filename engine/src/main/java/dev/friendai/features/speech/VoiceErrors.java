package dev.friendai.features.speech;

import dev.friendai.foundation.text.UserFacingException;
import dev.friendai.foundation.text.UserMessage;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

/** Maps transport failures to the messages a player sees. Bodies and headers never reach the message. */
public final class VoiceErrors {
    public static final String NETWORK = "friendai.voice.error.network";
    public static final String TRY_AGAIN = "friendai.voice.error.try_again";

    private VoiceErrors() {}

    /**
     * The message for a failed speech future: a {@link UserFacingException} anywhere in the causal
     * chain keeps its own message (auth, quota, network), anything else is the generic failure.
     */
    public static UserMessage userMessage(Throwable error) {
        while ((error instanceof CompletionException || error instanceof ExecutionException)
                && error.getCause() != null) {
            error = error.getCause();
        }
        if (error instanceof TimeoutException) return network().userMessage();
        if (error instanceof UserFacingException userFacing) {
            return userFacing.userMessage();
        }
        return UserMessage.of("friendai.voice.error.failed");
    }

    public static UserFacingException forStatus(int status) {
        String key = switch (status) {
            case 401, 403 -> "friendai.voice.error.auth";
            case 429 -> "friendai.voice.error.quota";
            default -> status >= 500 && status < 600 ? TRY_AGAIN : "friendai.voice.error.failed";
        };
        return new UserFacingException(UserMessage.of(key));
    }

    public static UserFacingException tryAgain() {
        return new UserFacingException(UserMessage.of(TRY_AGAIN));
    }

    public static UserFacingException network() {
        return new UserFacingException(UserMessage.of(NETWORK));
    }
}
