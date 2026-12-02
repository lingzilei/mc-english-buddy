package dev.friendai.agent.llm.model;

/** A failed LLM call. The message never contains the API key. */
public final class LlmException extends RuntimeException {
    private final LlmErrorKind kind;
    private final int httpStatus;

    private final Usage usage;

    public LlmException(LlmErrorKind kind, String message, int httpStatus) {
        this(kind, message, httpStatus, null);
    }

    public LlmException(LlmErrorKind kind, String message, int httpStatus, Usage usage) {
        super(message);
        this.kind = kind;
        this.httpStatus = httpStatus;
        this.usage = usage;
    }

    /** Usage reported by the provider when it could not produce a usable reply. */
    public Usage usage() {
        return usage;
    }

    public LlmException(LlmErrorKind kind, String message) {
        this(kind, message, -1);
    }

    public LlmErrorKind kind() {
        return kind;
    }

    /** The HTTP status, or -1 if the failure was not an HTTP response. */
    public int httpStatus() {
        return httpStatus;
    }
}
