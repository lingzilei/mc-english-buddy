package dev.friendai.server.agent.social;

import dev.friendai.agent.perception.OwnerProgress;
import dev.friendai.agent.turn.BrainEvent.SocialOpening;
import dev.friendai.agent.turn.Persona;
import dev.friendai.agent.verify.LoopMetrics;
import dev.friendai.entity.CompanionCarryData;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.combat.minecraft.CombatController;
import dev.friendai.features.memory.Subject;
import dev.friendai.features.social.CoachRecheck;
import dev.friendai.features.social.ConversationCadence;
import dev.friendai.features.social.ProactiveChatFrequency;
import dev.friendai.features.social.SocialActivity;
import dev.friendai.features.social.SocialMemoryRepository;
import dev.friendai.features.social.SocialMemorySave;
import dev.friendai.features.social.SocialTopics;
import dev.friendai.features.social.TopicBank;
import dev.friendai.features.social.TopicCandidate;
import dev.friendai.features.social.TopicCandidates;
import dev.friendai.features.social.TopicRing;
import dev.friendai.features.social.TopicTaste;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.foundation.social.Happening;
import dev.friendai.foundation.social.Happening.Kind;
import dev.friendai.server.agent.perception.OwnerFocusBuilder;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.world.targeting.Threats;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/**
 * Picks an observed reason to speak, or offers an idle opening through the same owner-only brain turn. News and
 * warnings come first; the guide's periodic look at the owner's progress comes next; small talk fills the rest. All
 * three share one cadence, so they never stack.
 */
public final class SocialDirector {
    private static final int LOOK_EVERY_TICKS = 20;
    private static final int REPORT_EVERY_TICKS = 24_000;
    private static final int ANSWER_WINDOW_TICKS = 1_800;
    private static final int SITUATION_WAIT_TICKS = 1_200;
    private static final int NEWS_WAIT_TICKS = 6_000;
    private static final int THREAT_RADIUS = 8;

    private final SocialMemoryRepository memory;
    private final Map<UUID, State> owners = new HashMap<>();

    private record PendingTopic(String topic, long raisedAt) {}

    /** A place the companion wrote down on its own, waiting to be told. */
    private record PlaceNote(String fact, long noticedAt) {}

    private static final class State {
        private final ConversationCadence pace = new ConversationCadence();
        private final HappeningFeed.Observation observation = new HappeningFeed.Observation();
        private final SocialActivity activity = new SocialActivity();
        private final Set<String> attempted = new LinkedHashSet<>();
        private CoachRecheck<OwnerProgress> coachRecheck;
        private PlaceNote placeNote;
        private final TopicRing topics;
        private final TopicTaste taste;
        private final Set<String> visits;
        private PendingTopic pending;
        private String held = "";

        private State(SocialMemorySave saved) {
            topics = TopicRing.of(saved.raised());
            taste = TopicTaste.of(saved.taste());
            visits = new HashSet<>(saved.visits());
        }

        private void consume(String key) {
            attempted.add(key);
            if (attempted.size() > 24) attempted.remove(attempted.iterator().next());
            if (held.equals(key)) held = "";
        }
    }

    public SocialDirector(SocialMemoryRepository memory) {
        this.memory = memory;
    }

    public void ownerSpoke(UUID owner, long gameTime) {
        State state = state(owner);
        state.activity.ownerSpoke();
        state.pace.ownerSpoke(gameTime);
        if (state.pending != null && gameTime - state.pending.raisedAt() <= ANSWER_WINDOW_TICKS) {
            state.taste.answered(state.pending.topic());
            persist(owner, state);
        }
        state.pending = null;
    }

    public void guestSpoke(UUID owner) {
        activityOf(owner).guestSpoke();
    }

    public void companionSpoke(UUID owner, long gameTime) {
        state(owner).pace.companionSpoke(gameTime);
    }

    public void workReported(UUID owner, long gameTime) {
        state(owner).pace.workReported(gameTime);
    }

    /**
     * A place the companion wrote down on its own (the owner's home, a village) is told as one words-only line. Only
     * the newest waits, so a child trying several beds in a row does not hear a backlog of notices.
     */
    public void placeRemembered(UUID owner, String fact, long gameTime) {
        state(owner).placeNote = new PlaceNote(fact, gameTime);
    }

    public void tick(ServerRuntime runtime) {
        long tick = runtime.server().getTickCount();
        if (tick % LOOK_EVERY_TICKS != 0) return;
        boolean ambient = runtime.config().chat.ambientSpeech;
        long now = runtime.server().overworld().getGameTime();
        var frequency = ProactiveChatFrequency.parse(runtime.config().chat.proactiveChatFrequency);
        for (CompanionEntity companion : runtime.companions().all()) {
            UUID owner = companion.ownerUuid();
            if (owner == null) continue;
            if (tick > 0 && tick % REPORT_EVERY_TICKS == 0) report(runtime, companion, owner, ambient);
            if (ambient && !tellPlace(runtime, companion, owner, frequency, now)) {
                consider(runtime, companion, owner, frequency, now);
            }
        }
    }

    private void consider(
            ServerRuntime runtime, CompanionEntity companion, UUID owner, ProactiveChatFrequency frequency, long now) {
        ServerPlayer player = companion.owner().orElse(null);
        if (!canHear(runtime, companion, player)) return;
        State state = state(owner);
        state.observation.sample(runtime, player, (int) now, frequency, key -> firstVisit(owner, state, key));
        String language = language(runtime, owner);
        if (language.isEmpty()) return;
        if (state.pending != null && now - state.pending.raisedAt() > ANSWER_WINDOW_TICKS) {
            state.taste.ignored(state.pending.topic());
            state.pending = null;
            persist(owner, state);
        }
        boolean activeJob = ownerJobActive(companion);
        if (activeJob) state.pace.workReported(now);
        if (!available(player)
                || runtime.sessions()
                        .brainOf(owner)
                        .map(dev.friendai.agent.turn.CompanionBrain::hasPendingWork)
                        .orElse(false)) return;

        boolean dangerAround = dangerAround(companion, player);
        Happening fact = nextFact(runtime, owner, state, player, frequency, now, activeJob, dangerAround);
        if (fact != null) {
            var urgency =
                    ConversationCadence.danger(fact.kind()) ? SocialOpening.Urgency.DANGER : SocialOpening.Urgency.HIGH;
            var opening = new SocialOpening(
                    urgency,
                    List.of(runtime.sessions().redactor().apply(fact.toPromptText())),
                    "",
                    false,
                    language,
                    "",
                    fact.kind() == Kind.ADVANCEMENT);
            if (start(runtime, companion, player, state, now, opening, fact, null)) state.consume(fact.key());
        } else if (activeJob || runtime.freeTime().state(owner).on()) {
            return;
        } else if (coachDue(runtime, state, frequency, now, dangerAround)) {
            OwnerProgress progress = OwnerFocusBuilder.progress(player.level(), player);
            if (state.coachRecheck != null
                    && state.coachRecheck.skip(progress, now, runtime.config().coach.unchangedRecheckSec * 20L)) {
                // Nothing changed since a look the guide chose to stay silent on: skip the paid request, keep the pace.
                state.pace.coachPassed(now);
            } else {
                coach(runtime, companion, player, state, language, now, progress);
            }
        } else if (state.pace.maySpeak(frequency, now, null, dangerAround)) {
            openTopic(runtime, companion, player, owner, state, language, now);
        }
    }

    private static boolean coachDue(
            ServerRuntime runtime, State state, ProactiveChatFrequency frequency, long now, boolean dangerAround) {
        var coach = runtime.config().coach;
        return coach.enabled
                && state.pace.mayCoach(frequency, now, coach.intervalSec * 20, coach.maxPerHour, dangerAround);
    }

    /**
     * One look at the owner's progress through the coaching profile: a short line or silence, never a task. A look
     * that cannot start (no model answers the guide) is put off one interval, so it never stands in small talk's way.
     * The line is held back when free time began while the model was answering.
     */
    private void coach(
            ServerRuntime runtime,
            CompanionEntity companion,
            ServerPlayer player,
            State state,
            String language,
            long now,
            OwnerProgress progress) {
        int speechRevision = state.pace.speechRevision();
        var level = player.level();
        // A gateway may already have answered by the time opening the turn returns.
        var look = new CoachRecheck<>(progress, now);
        boolean started = runtime.sessions()
                .trySocialOpening(
                        player.getUUID(),
                        SocialOpening.coaching(language, state.pace.mayAskQuestion()),
                        () -> runtime.config().coach.enabled
                                && !ownerJobActive(companion)
                                && !runtime.freeTime().state(player.getUUID()).on()
                                && stillOpen(runtime, companion, player, level, state, speechRevision)
                                && !dangerAround(companion, player),
                        spoken -> {
                            state.activity.line(false);
                            if (TopicBank.asks(spoken)) state.pace.questionDelivered();
                        },
                        look::stayedSilent);
        if (started) {
            state.pace.recordCoach(now);
            state.coachRecheck = look;
        } else {
            state.pace.coachSkipped(now);
        }
    }

    /**
     * Tells the owner about a place written down on their behalf, in words only and wherever they are: the line goes
     * to the owner alone, so distance and dimension do not matter. It shares the proactive cadence and hourly cap, and
     * a note nobody could tell within the news window is dropped. True when a line started this tick.
     */
    private boolean tellPlace(
            ServerRuntime runtime, CompanionEntity companion, UUID owner, ProactiveChatFrequency frequency, long now) {
        State state = owners.get(owner);
        if (state == null || state.placeNote == null) return false;
        PlaceNote note = state.placeNote;
        if (now - note.noticedAt() > NEWS_WAIT_TICKS) {
            state.placeNote = null;
            return false;
        }
        ServerPlayer player = companion.owner().orElse(null);
        if (player == null || player.getHealth() <= 0 || !companion.isAlive() || !available(player)) return false;
        String language = language(runtime, owner);
        if (language.isEmpty()
                || runtime.sessions()
                        .brainOf(owner)
                        .map(dev.friendai.agent.turn.CompanionBrain::hasPendingWork)
                        .orElse(false)
                || !state.pace.maySpeak(frequency, now, Kind.PLACE, dangerAround(companion, player))) return false;
        var opening = new SocialOpening(
                SocialOpening.Urgency.HIGH,
                List.of(runtime.sessions().redactor().apply(note.fact())),
                "",
                false,
                language,
                "",
                false);
        boolean started = runtime.sessions()
                .tryPlaceNotice(
                        owner,
                        opening,
                        () -> runtime.config().chat.ambientSpeech
                                && companion.isAlive()
                                && companion.owner().orElse(null) == player
                                && available(player),
                        spoken -> state.activity.line(true));
        if (!started) return false;
        state.pace.recordAttempt(now, Kind.PLACE);
        state.placeNote = null;
        return true;
    }

    /** The language proactive lines use: the configured one, or the owner's own once it is known; empty until then. */
    private static String language(ServerRuntime runtime, UUID owner) {
        String configured = runtime.config().companion.language;
        return Persona.usesOwnerLanguage(configured)
                ? runtime.memory().book(owner).ownerLanguage(owner).orElse("")
                : configured;
    }

    /** The delivery checks every proactive line repeats on the server thread just before it is spoken. */
    private static boolean stillOpen(
            ServerRuntime runtime,
            CompanionEntity companion,
            ServerPlayer player,
            ServerLevel level,
            State state,
            int speechRevision) {
        return runtime.config().chat.ambientSpeech
                && state.pace.speechRevision() == speechRevision
                && companion.owner().orElse(null) == player
                && player.level() == level
                && canHear(runtime, companion, player)
                && available(player);
    }

    private Happening nextFact(
            ServerRuntime runtime,
            UUID owner,
            State state,
            ServerPlayer player,
            ProactiveChatFrequency frequency,
            long now,
            boolean activeJob,
            boolean dangerAround) {
        var journal = runtime.memory().book(owner).journal(owner);
        Happening deferred = null;
        Happening news = null;
        for (Happening fact : journal.recent(dev.friendai.foundation.social.HappeningJournal.MAX_ENTRIES)) {
            Kind kind = fact.kind();
            if (state.attempted.contains(fact.key()) || !ConversationCadence.enabled(frequency, kind)) continue;
            if (expired(fact, now) || !state.observation.relevant(fact, player)) {
                state.consume(fact.key());
                state.activity.dropped();
                continue;
            }
            boolean waitForWork = fact.importance() == Happening.Importance.LOW || kind == Kind.ADVANCEMENT;
            if ((activeJob && waitForWork) || !state.pace.maySpeak(frequency, now, kind, dangerAround)) {
                if (!fact.key().equals(state.held) && state.held.isEmpty()) {
                    state.held = fact.key();
                    state.activity.held();
                }
                continue;
            }
            if (ConversationCadence.danger(kind)) return fact;
            if (waitForWork
                    && (deferred == null
                            || fact.importance().ordinal()
                                    > deferred.importance().ordinal())) {
                deferred = fact;
            }
            if (!waitForWork && news == null) news = fact;
        }
        if (news != null) return news;
        if (state.pace.maySpeak(frequency, now, Kind.DEATH, dangerAround)) {
            var death =
                    CompanionCarryData.get(runtime.server()).lastDeath(owner).orElse(null);
            if (death != null && !journal.contains("mydeath:" + death.tick())) {
                String key = "record:" + death.tick();
                var recorded = new Happening(
                        Kind.DEATH,
                        Happening.Importance.NORMAL,
                        (int) death.tick(),
                        key,
                        "You (the companion) died not long ago at " + death.describe() + ".");
                if (!state.attempted.contains(key) && !expired(recorded, now)) return recorded;
            }
        }
        return deferred;
    }

    private void openTopic(
            ServerRuntime runtime,
            CompanionEntity companion,
            ServerPlayer player,
            UUID owner,
            State state,
            String language,
            long now) {
        boolean mayAsk = state.pace.mayAskQuestion();
        var book = runtime.memory().book(owner);
        List<TopicCandidate> grounded = SocialTopics.fromFacts(book.facts(new Subject.Player(owner)), owner);
        String ownerLanguage = book.ownerLanguage(owner).orElse(language);
        List<TopicCandidate> allowed = TopicCandidates.allowed(grounded, state.topics, ownerLanguage, mayAsk);
        String preferred =
                state.taste.best(allowed.stream().map(TopicCandidate::text).toList());
        TopicCandidate topic = allowed.stream()
                .filter(candidate -> candidate.text().equals(preferred))
                .findFirst()
                .orElse(allowed.isEmpty() ? null : allowed.getFirst());
        List<TopicCandidate> bank = TopicBank.forKnownLanguage(language).stream()
                .map(TopicCandidate::ofText)
                .toList();
        List<TopicCandidate> fallbacks = TopicCandidates.allowed(bank, state.topics, language, mayAsk);
        TopicCandidate fallback = fallbacks.isEmpty() ? null : fallbacks.getFirst();
        var opening = new SocialOpening(
                SocialOpening.Urgency.ORDINARY,
                List.of(),
                topic == null ? "" : runtime.sessions().redactor().apply(topic.text()),
                mayAsk,
                language,
                fallback == null ? "" : fallback.text(),
                false);
        if (start(runtime, companion, player, state, now, opening, null, topic) && topic != null) {
            state.topics.remember(topic.id());
            persist(owner, state);
        }
    }

    private boolean start(
            ServerRuntime runtime,
            CompanionEntity companion,
            ServerPlayer player,
            State state,
            long now,
            SocialOpening opening,
            Happening fact,
            TopicCandidate topic) {
        int speechRevision = state.pace.speechRevision();
        var level = player.level();
        Kind kind = fact == null ? null : fact.kind();
        UUID owner = player.getUUID();
        boolean started = runtime.sessions()
                .trySocialOpening(
                        owner,
                        opening,
                        () -> ConversationCadence.enabled(
                                        ProactiveChatFrequency.parse(runtime.config().chat.proactiveChatFrequency),
                                        kind)
                                && stillOpen(runtime, companion, player, level, state, speechRevision)
                                && (ConversationCadence.danger(kind) || !dangerAround(companion, player))
                                && (fact == null
                                        || (!expired(
                                                        fact,
                                                        runtime.server()
                                                                .overworld()
                                                                .getGameTime())
                                                && state.observation.relevant(fact, player))),
                        spoken -> {
                            state.activity.line(fact != null);
                            if (kind == null) {
                                long deliveredAt = runtime.server().overworld().getGameTime();
                                boolean fallback = spoken.equals(opening.fallback());
                                state.topics.remember(spoken);
                                if (TopicBank.asks(spoken)) state.pace.questionDelivered();
                                if (topic != null && !fallback)
                                    state.pending = new PendingTopic(topic.text(), deliveredAt);
                                persist(owner, state);
                            }
                        });
        if (started) state.pace.recordAttempt(now, kind);
        return started;
    }

    private static boolean expired(Happening fact, long now) {
        return (int) now - fact.tick() > (fact.kind().situation() ? SITUATION_WAIT_TICKS : NEWS_WAIT_TICKS);
    }

    private boolean firstVisit(UUID owner, State state, String key) {
        if (key.length() > SocialMemorySave.MAX_VISIT_CHARS
                || state.visits.size() >= SocialMemorySave.MAX_VISITS
                || !state.visits.add(key)) return false;
        persist(owner, state);
        return true;
    }

    private State state(UUID owner) {
        return owners.computeIfAbsent(owner, id -> new State(memory.state(id)));
    }

    private void persist(UUID owner, State state) {
        memory.save(owner, new SocialMemorySave(state.topics.entries(), state.taste.weights(), state.visits));
    }

    public SocialActivity activityOf(UUID owner) {
        return state(owner).activity;
    }

    private void report(ServerRuntime runtime, CompanionEntity companion, UUID owner, boolean ambient) {
        LoopMetrics loops = companion.executionCoordinator().loopMetrics();
        var log = runtime.sessions().debug().logOf(owner);
        log.add(LogKind.MANUAL, loops.summary());
        loops.reset();
        State state = owners.get(owner);
        if (ambient && state != null) {
            log.add(LogKind.MANUAL, state.activity.summary());
            state.activity.reset();
        }
    }

    private static boolean canHear(ServerRuntime runtime, CompanionEntity companion, ServerPlayer player) {
        return player != null
                && player.getHealth() > 0
                && companion.isAlive()
                && player.level() == companion.level()
                && player.distanceTo(companion) <= runtime.config().chat.nearbyRadius();
    }

    private static boolean available(ServerPlayer player) {
        return !player.isSpectator() && !player.isSleeping() && player.containerMenu == player.inventoryMenu;
    }

    private static boolean ownerJobActive(CompanionEntity companion) {
        String tool = companion.executionCoordinator().currentToolName();
        return !tool.isEmpty()
                && !tool.equals("follow")
                && !companion.executionCoordinator().autonomousActive();
    }

    private static boolean dangerAround(CompanionEntity companion, ServerPlayer player) {
        var combat = companion.combatController().state();
        var level = (ServerLevel) player.level();
        return player.hurtTime > 0
                || player.isOnFire()
                || player.isInLava()
                || companion.hurtTime > 0
                || companion.isOnFire()
                || companion.isInLava()
                || companion.getTarget() != null
                || combat == CombatController.State.FIGHTING
                || combat == CombatController.State.RETREATING
                || !Threats.dangersNear(level, player.position(), THREAT_RADIUS, companion)
                        .isEmpty()
                || !Threats.dangersNear(level, companion.position(), THREAT_RADIUS, companion)
                        .isEmpty();
    }
}
