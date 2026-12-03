package dev.friendai.server.agent;

import dev.friendai.agent.turn.PerceptionSource;
import dev.friendai.agent.turn.UtteranceReferent;
import dev.friendai.entity.CompanionCarryData;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.Caller;
import dev.friendai.foundation.social.Happening;
import dev.friendai.foundation.social.HappeningJournal;
import dev.friendai.foundation.speech.SpeechEmotion;
import dev.friendai.server.agent.perception.PerceptionBuilder;
import dev.friendai.server.agent.perception.PerceptionContext;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import java.util.Optional;
import java.util.function.Supplier;

/** The brain's view of one companion's world, including where the speaker stands and looks. */
public final class CompanionPerception implements PerceptionSource {
    private static final int RECENT_HAPPENING_TICKS = 20 * 30;

    private final CompanionEntity companion;
    private final Supplier<PerceptionContext> context;

    public CompanionPerception(CompanionEntity companion, Supplier<PerceptionContext> context) {
        this.companion = companion;
        this.context = context;
    }

    @Override
    public String describe() {
        return withLastDeath(
                PerceptionBuilder.brief(companion, null, context.get()).toPromptText());
    }

    @Override
    public String describe(Caller caller) {
        return withLastDeath(PerceptionBuilder.brief(companion, caller == null ? null : caller.uuid(), context.get())
                .toPromptText());
    }

    @Override
    public String describe(Caller caller, Optional<UtteranceReferent> referent) {
        return withLastDeath(
                PerceptionBuilder.brief(companion, caller == null ? null : caller.uuid(), context.get(), referent)
                        .toPromptText());
    }

    @Override
    public SpeechEmotion speechFallback(Caller caller) {
        if (companion.inMoodDanger()) return SpeechEmotion.URGENT;
        var owner = companion.ownerUuid();
        var server = companion.level().getServer();
        if (owner == null || server == null || !owner.equals(caller.uuid())) return SpeechEmotion.FRIENDLY;
        return ServerRuntimeRegistry.find(server)
                .map(runtime -> {
                    int now = (int) companion.level().getGameTime();
                    boolean advancement = false;
                    for (var happening :
                            runtime.memory().book(owner).journal(owner).recent(HappeningJournal.MAX_ENTRIES)) {
                        int age = now - happening.tick();
                        if (age < 0 || age > RECENT_HAPPENING_TICKS) continue;
                        if (happening.kind() == Happening.Kind.DEATH) return SpeechEmotion.SAD;
                        advancement |= happening.kind() == Happening.Kind.ADVANCEMENT;
                    }
                    return advancement ? SpeechEmotion.PROUD : SpeechEmotion.FRIENDLY;
                })
                .orElse(SpeechEmotion.FRIENDLY);
    }

    /** The one fact the model must be able to answer "what happened?" with, bounded to a single sentence. */
    private String withLastDeath(String perception) {
        var server = companion.level().getServer();
        var owner = companion.ownerUuid();
        if (server == null || owner == null) {
            return perception;
        }
        String death = CompanionCarryData.get(server).lastDeathLine(owner);
        return death.isEmpty() ? perception : perception + "\n" + death;
    }
}
