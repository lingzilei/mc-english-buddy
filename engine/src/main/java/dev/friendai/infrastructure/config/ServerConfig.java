package dev.friendai.infrastructure.config;

import dev.friendai.agent.autonomy.AutonomySettings;
import dev.friendai.agent.llm.provider.LlmProfile;
import dev.friendai.agent.llm.provider.ProviderRegistry;
import dev.friendai.agent.llm.provider.RoutingRule;
import dev.friendai.agent.route.PlannerMode;
import dev.friendai.execution.settings.TaskRuntimeSettings;
import dev.friendai.features.conversation.CompanionPicker;
import dev.friendai.features.memory.MemoryLimits;
import dev.friendai.features.mining.MiningRuntimeSettings;
import dev.friendai.features.places.OwnerLandmarks;
import dev.friendai.features.social.InteractionStyle;
import dev.friendai.features.social.ProactiveChatFrequency;
import dev.friendai.foundation.diagnostics.ConfigException;
import dev.friendai.foundation.diagnostics.LogCategory;
import dev.friendai.foundation.diagnostics.LogLevel;
import dev.friendai.foundation.diagnostics.LogSettings;
import dev.friendai.foundation.spatial.PathingConfig;
import dev.friendai.foundation.text.UserMessage;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

/** friendai-server.json. */
public class ServerConfig {
    public static final int VERSION = 27;

    public int version = VERSION;
    public String activeProfile = "main";
    public Map<String, ProfileConfig> profiles = new LinkedHashMap<>();
    public CompanionSection companion = new CompanionSection();
    public ChatSection chat = new ChatSection();
    public BrainSection brain = new BrainSection();
    public TasksSection tasks = new TasksSection();
    public MemorySection memory = new MemorySection();
    public PathingSection pathing = new PathingSection();
    public MiningSection mining = new MiningSection();
    public PlacesSection places = new PlacesSection();
    public StructuresSection structures = new StructuresSection();
    public AgentSection agent = new AgentSection();
    public AutonomySection autonomy = new AutonomySection();
    public SkillsSection skills = new SkillsSection();
    public LoggingSection logging = new LoggingSection();
    public CoachSection coach = new CoachSection();

    /**
     * The guide's periodic look at the owner's progress: one short line or silence, never a task. It rides on the
     * proactive conversation, so {@code chat.ambientSpeech} switches it off too.
     */
    public static class CoachSection {
        public boolean enabled = true;
        /**
         * Seconds between two looks while the owner is near and the companion idle. 150 s sits inside the chatty
         * pacing (90-180 s) and is about how long one beginner step (a tree, a table, a pickaxe) takes.
         */
        public int intervalSec = 150;
        /** Most looks in any hour; 24 is 3600 / 150, so by default the interval sets the pace and this is a backstop. */
        public int maxPerHour = 24;
        /**
         * Profile that answers the look; null uses the active (work) profile, because the look has to reason. A name
         * that is not a configured profile is kept, so a profile added later takes over, and the active profile answers
         * meanwhile.
         */
        public String profile = null;
        /**
         * Seconds before the guide asks again about progress that has not changed since a look it stayed silent on;
         * until then such a look is skipped without a request. 1,200 s is one in-game day (24,000 ticks): by then
         * night has come and gone, so the same backpack can call for a different next step.
         */
        public int unchangedRecheckSec = 1_200;
    }

    /** What the durable log records and how much of it the server keeps. */
    public static class LoggingSection {
        public String level = "normal";
        public boolean brain = true;
        public boolean tool = true;
        public boolean task = true;
        public boolean queue = true;
        public boolean net = true;
        public boolean speech = true;
        public boolean world = true;
        public boolean config = true;
        public boolean client = true;
        public boolean server = true;
        public long maxFileBytes = 8_388_608L;
        public long maxTotalBytes = 52_428_800L;
        public int retentionDays = 7;
        public int maxSessionsPerOwner = 20;
        public boolean digest = true;

        public LogSettings toSettings() {
            EnumSet<LogCategory> categories = EnumSet.noneOf(LogCategory.class);
            if (brain) categories.add(LogCategory.BRAIN);
            if (tool) categories.add(LogCategory.TOOL);
            if (task) categories.add(LogCategory.TASK);
            if (queue) categories.add(LogCategory.QUEUE);
            if (net) categories.add(LogCategory.NET);
            if (speech) categories.add(LogCategory.SPEECH);
            if (world) categories.add(LogCategory.WORLD);
            if (config) categories.add(LogCategory.CONFIG);
            if (client) categories.add(LogCategory.CLIENT);
            if (server) categories.add(LogCategory.SERVER);
            long file = Math.max(1_048_576L, Math.min(268_435_456L, maxFileBytes));
            long total = Math.max(file, Math.min(2_147_483_648L, maxTotalBytes));
            LogLevel severity = categories.isEmpty() ? null : LogSettings.severity(level);
            return new LogSettings(severity, categories, file, total, retentionDays, maxSessionsPerOwner, digest);
        }
    }

    public static class SkillsSection {
        /**
         * Three house rules and one skill card already come close to 6,000 characters, so a lower ceiling kept cutting
         * the rules short. The skill block sits in the cached part of the prompt, so the extra room is mostly cache
         * reads; {@code agent.promptBudget} still bounds the whole prompt.
         */
        public static final int MAX_PROMPT_BUDGET = 10_000;

        public boolean enabled = true;
        public int promptBudget = 4096;
        public boolean requireApproval = true;
        public int modelWritesPerHour = 6;
        public int writesPerOutcome = 2;
        public int ownerCount = 64;
        public int serverCount = 32;
        public int totalChars = 96_000;
    }

    public static class ProfileConfig {
        public String provider = "anthropic";
        public String model = "claude-sonnet-5-5";
        public String apiKey = "env:ANTHROPIC_API_KEY";
        public String baseUrl = null;
        public List<RoutingRule> routing = null;
        public Double temperature = 0.7;
        public String reasoningEffort = null;
        public int maxTokens = 8192;

        /** Normalizes a disposable settings draft using the same rules as a saved profile. */
        public LlmProfile validateDraft(ProviderRegistry providers, Function<String, String> env) {
            validateProfile("draft", this, providers, new ArrayList<>(), warning -> {});
            return toLlmProfile(env);
        }

        private LlmProfile toLlmProfile(Function<String, String> env) {
            return new LlmProfile(
                    provider,
                    model,
                    SecretResolver.resolve(apiKey, env),
                    baseUrl,
                    routing,
                    temperature,
                    maxTokens,
                    reasoningEffort);
        }
    }

    public static class CompanionSection {
        public static final int DEFAULT_RESPAWN_DELAY_SEC = 8;
        public static final int DEFAULT_RESPAWN_TIMEOUT_SEC = 30;
        public static final int DEFAULT_RESPAWN_THREAT_RADIUS = 12;
        public static final int MAX_RESPAWN_WAIT_SEC = 120;
        public static final int MAX_RESPAWN_THREAT_RADIUS = 32;
        /** Out of the melee right by the owner, still a few seconds' walk from them. */
        public static final int DEFAULT_RESPAWN_FALLBACK_MIN_RADIUS = 8;

        public static final int DEFAULT_RESPAWN_FALLBACK_MAX_RADIUS = 16;
        /** Twice a creeper's three-block ignition distance and well outside a zombie's reach. */
        public static final int DEFAULT_RESPAWN_FALLBACK_THREAT_RADIUS = 6;

        public static final int MAX_RESPAWN_FALLBACK_RADIUS = 32;

        public String name = "Friendai";
        public String description = "A friendly and resourceful Minecraft companion. Keeps answers short and helpful.";
        public String language = "auto";
        public String hintLanguage = "";
        /** concise, balanced or expressive: how the companion talks, never what it may say or do. */
        public String interactionStyle = InteractionStyle.BALANCED.configValue();

        public boolean hungerEnabled = true;

        public ChunkLoadingSection chunkLoading = new ChunkLoadingSection();
        public int respawnDelaySec = DEFAULT_RESPAWN_DELAY_SEC;
        public int respawnTimeoutSec = DEFAULT_RESPAWN_TIMEOUT_SEC;
        public int respawnThreatRadius = DEFAULT_RESPAWN_THREAT_RADIUS;
        /**
         * At the respawn deadline a living owner is usually still in the fight, and the bed or world spawn can be
         * hundreds of blocks away. The landing then looks this many blocks around the owner with the relaxed threat
         * radius, and takes the nearest standing cell by the owner when the ring has none.
         */
        public int respawnFallbackMinRadius = DEFAULT_RESPAWN_FALLBACK_MIN_RADIUS;

        public int respawnFallbackMaxRadius = DEFAULT_RESPAWN_FALLBACK_MAX_RADIUS;
        public int respawnFallbackThreatRadius = DEFAULT_RESPAWN_FALLBACK_THREAT_RADIUS;
    }

    /** Whether the companion keeps its chunk loaded, and how many chunks around it tick. */
    public static class ChunkLoadingSection {
        public boolean enabled = true;
        public int radius = 1;
    }

    /** Special structures (golems, portals). */
    public static class StructuresSection {
        /** How many mobs of a structure's kind may already stand near the site before another is built. */
        public int maxNearbySpawned = 4;
    }

    /** The agent layer above the brain: goals, tool routing, the planner and initiative. */
    public static class AgentSection {
        /** Send only the tool groups a turn needs; the model can unlock more with request_tools. */
        public boolean toolRouting = true;
        /** passive (never starts on its own), assistive (nudges toward an active goal) or autonomous. */
        public String autonomy = "assistive";
        /** How often a goal may be replanned before the companion asks the player for help. */
        public int maxReplans = 3;

        public int recoveryFailureLimit = dev.friendai.agent.turn.AgentSettings.DEFAULT_RECOVERY_FAILURE_LIMIT;
        public int recoveryCooldownSec = dev.friendai.agent.turn.AgentSettings.DEFAULT_RECOVERY_COOLDOWN_SEC;
        /** Seconds between nudges toward an unfinished goal while the queue is idle. */
        public int goalTickSec = 30;
        /** Character budget of the system prompt; 0 means unlimited. */
        public int promptBudget = 24_000;
        /** Name of the profile used for the planner call; null uses the active profile. */
        public String planner = null;
        /** Optional speaking profile for player dialogue; receives no executable tools. */
        public String dialogue = null;
        /** Optional speaking profile for informational events and proactive conversation. */
        public String events = null;
        /**
         * Total planner send attempts, including the first; a rejected reply is not re-sent, while a transport fault
         * inside one attempt is still retried by the HTTP layer.
         */
        public int plannerRetries = 2;

        public int plannerTimeoutSec = 40;
        /** auto plans complex or explicit orders and troubled plans; off never asks; always asks for every order. */
        public String plannerMode = "auto";
    }

    public static class ChatSection {
        public static final int MAX_OWNER_HEARING_RADIUS = 256;

        public String prefix = "@";
        public boolean respondToName = true;
        public boolean listenAll = false;
        public boolean ownerRemote = true;
        public int maxReplyChars = 256;
        public boolean guestsEnabled = true;
        public int hearingRadius = CompanionPicker.MAX_NEARBY_RADIUS;

        public int guestCooldownMs = 5000;
        /** Whether the companion may start a line on its own; the owner can also switch it off per owner. */
        public boolean ambientSpeech = true;

        public String proactiveChatFrequency = ProactiveChatFrequency.CHATTY.configValue();

        /** A longer owner input range must not extend local conversations or broadcast speech. */
        public int nearbyRadius() {
            return Math.min(hearingRadius, CompanionPicker.MAX_NEARBY_RADIUS);
        }
    }

    public static class BrainSection {
        public int maxToolStepsPerTurn = 8;
        public int historyMessages = 30;
        public int requestTimeoutSec = 60;
        public int cooldownMs = 500;
    }

    public static class TasksSection {
        public boolean defaultFollow = true;
        public int mineSearchRadius = 32;
        public int taskTimeoutSec = 300;
        /** Server ticks between two placed blocks in survival; creative always places one per tick. 1 is the old speed. */
        public int placeIntervalTicks = 4;

        public int treeSearchRadius = 32;
        public boolean fellCollectDrops = true;
        public boolean mineCollectDrops = true;
        public boolean treePerception = true;
        public int treePerceptionRadius = 12;
        public int queueMaxJobs = 64;
        public int queueMaxPlans = 8;
        public int queueBlockedNoticeSec = 30;
        public int queueDecisionReminderSec = TaskRuntimeSettings.DEFAULT_QUEUE_DECISION_REMINDER_SEC;
        public int queueMaxStepsPerAdd = 32;
        public int freeTimeWatchdogSec = 120;
        public ResourceSection resources = new ResourceSection();
        public TradingSection trading = new TradingSection();
    }

    /** Local merchant observation, restock waits and bounded piglin order defaults. */
    public static class TradingSection {
        public boolean enabled = true;
        public boolean idleRefresh = true;
        public int observationRadius = 64;
        public int quoteFreshTicks = 1_200;
        public int locationFreshTicks = 12_000;
        public int idleRefreshIntervalTicks = 200;
        public int waitTicks = 2_400;
        public int maxWaitTicks = 12_000;
        public int maxBarterIngots = 64;
        public int barterDefaultIngots = 8;
    }

    public static class ResourceSection {
        public boolean allowExpeditions = true;
        public int localRadius = 64;
        public int localTicks = 2_400;
        public int expeditionRadius = 512;
        public int expeditionTicks = 12_000;
        public int observationRadius = 64;
        public boolean waitForOwner = true;
        public int ownerSightRadius = 32;
        public int ownerHoldDistance = 48;
        public int ownerResumeDistance = 24;

        /** A validated escort policy; a hand-edited config that breaks the ordering is repaired here. */
        public dev.friendai.features.knowledge.search.EscortPolicy.Config escort() {
            int sight = Math.max(8, Math.min(128, ownerSightRadius));
            int hold = Math.max(sight + 1, Math.min(512, ownerHoldDistance));
            int resume = Math.max(1, Math.min(hold - 1, ownerResumeDistance));
            return new dev.friendai.features.knowledge.search.EscortPolicy.Config(sight, hold, resume, waitForOwner);
        }
    }

    public static class MemorySection {
        public boolean enabled = true;
        public int maxFactChars = 512;
        public int maxFactsPerPlayer = 128;
        public int maxWorldFacts = 128;
        /** The most conversation lines kept per owner, both sides together. */
        public int transcriptMaxEntries = 200;

        public int transcriptMaxTextChars = 400;
        public int transcriptRetentionDays = 7;
        /** Fill share of a facts book at which the model is told it is full. */
        public int compactAtPercent = 90;
        /** Whether the model may apply a memory compaction (a dry run is always allowed). */
        public boolean compactionEnabled = true;
        /**
         * How the prompt picks facts: {@code off} renders the whole book as before, {@code lexical} renders only the
         * bounded top matches of the local hashed bag-of-words backend. This is a word match, not a semantic one: no
         * model file is downloaded and no fact or query leaves the device. Off unless the operator opts in.
         */
        public String retrieval = "off";
        /** The most facts one retrieved memory block carries. */
        public int retrievalTopK = 5;
        /** The most characters of fact text one retrieved memory block carries. */
        public int retrievalMaxChars = 600;

        public MemoryLimits limits() {
            return new MemoryLimits(maxFactChars, maxFactsPerPlayer, maxWorldFacts);
        }

        /** The validated retrieval settings for this section; {@code off} means the ordinary renderer runs. */
        public dev.friendai.features.memory.retrieval.MemoryRetrieval.Settings retrievalSettings() {
            if (!enabled || !"lexical".equals(retrieval)) {
                return dev.friendai.features.memory.retrieval.MemoryRetrieval.Settings.off();
            }
            return new dev.friendai.features.memory.retrieval.MemoryRetrieval.Settings(
                    true, retrievalTopK, retrievalMaxChars, limits(), compactAtPercent);
        }

        public dev.friendai.features.memory.transcript.TranscriptLimits transcriptLimits() {
            return dev.friendai.features.memory.transcript.TranscriptLimits.fromConfig(
                    transcriptMaxEntries, transcriptMaxTextChars, transcriptRetentionDays);
        }
    }

    /** Whether a valuable drop is protected before its block is broken, and what that may cost. */
    public static class MiningSection {
        public boolean protectDrops = true;
        public List<String> valuableBlocks = new ArrayList<>(MiningRuntimeSettings.DEFAULT_VALUABLE);
        public int catchBlocks = MiningRuntimeSettings.DEFAULT_CATCH_BLOCKS;
    }

    /** How the companion finds its way: what it may dig, place and gather on the way. */
    public static class PathingSection {
        public boolean allowBreak = true;
        public boolean allowPlace = true;
        public List<String> breakBlacklist = new ArrayList<>(PathingConfig.DEFAULTS.breakBlacklist());
        public List<String> placeBlacklist = new ArrayList<>(PathingConfig.DEFAULTS.placeBlacklist());
        public int searchBudgetMs = 2;
        public int maxNodes = 20_000;
        public int maxGatherBlocks = 64;
        /** How much time one server tick may spend on route searches across every companion. */
        public int searchBudgetPerTickMs = 50;

        public PathingConfig toPathingConfig() {
            return new PathingConfig(
                    allowBreak,
                    allowPlace,
                    breakBlacklist == null ? List.of() : breakBlacklist,
                    placeBlacklist == null ? List.of() : placeBlacklist,
                    searchBudgetMs,
                    maxNodes,
                    maxGatherBlocks,
                    searchBudgetPerTickMs);
        }
    }

    /** What the companion remembers about noteworthy places, and how many of them reach the model. */
    public static class PlacesSection {
        public boolean enabled = true;
        public boolean autoRemember = true;
        public int autoMineMinBlocks = 16;
        public int maxPlaces = 128;
        public int mergeRadius = 16;
        public int promptLimit = 6;
        public int promptBudget = 1_200;
        public int plannerLimit = 40;
        /** Remember the owner's bed as "home" whenever it sets their respawn point. */
        public boolean rememberHome = true;
        /** Remember each village the owner walks into as "village", "village 2", … */
        public boolean rememberVillages = true;
        /**
         * A village whose centre is closer than this to a remembered one is the same village. 80 is how far the
         * vanilla village generator lets pieces reach from the centre ({@code max_distance_from_center}).
         */
        public int villageRadius = 80;

        /**
         * The automatic home and villages. {@code autoRemember} is the older switch that promises "only places added
         * by hand" when it is off, so it overrides both newer switches: an owner who turned it off before they existed
         * keeps that promise after the upgrade.
         */
        public OwnerLandmarks.Settings landmarks() {
            boolean automatic = enabled && autoRemember;
            return new OwnerLandmarks.Settings(automatic && rememberHome, automatic && rememberVillages, villageRadius);
        }
    }

    /** Free time: when the companion may work on its own, how often it asks the model, and what it protects. */
    public static class AutonomySection {
        public boolean enabled = true;
        public boolean idleStart = true;
        public int idleMinutes = 5;
        public int resumeAfterSec = 60;
        public boolean whileOffline = true;
        public int shiftMinutes = 20;
        public int maxShiftsPerHour = 6;
        public int offlineShiftsPerHour = 2;
        public int failCooldownMin = 10;
        public boolean protectPlaces = true;
        public boolean allowBuilding = true;
        public List<String> keepItems = new ArrayList<>(AutonomySettings.DEFAULT_KEEP);

        public AutonomySettings toSettings() {
            return new AutonomySettings(
                    enabled,
                    idleStart,
                    idleMinutes,
                    resumeAfterSec,
                    whileOffline,
                    shiftMinutes,
                    maxShiftsPerHour,
                    offlineShiftsPerHour,
                    failCooldownMin,
                    protectPlaces,
                    allowBuilding,
                    keepItems);
        }
    }

    public static ServerConfig defaults() {
        ServerConfig c = new ServerConfig();
        c.profiles.put("main", new ProfileConfig());
        return c;
    }

    /**
     * The profile that answers the guide's look: {@code coach.profile} when it names a configured profile, else the
     * active profile. A name with no profile behind it (one still to be added) is kept in the file, not erased.
     */
    public String coachProfileName() {
        String named = coach == null ? null : coach.profile;
        return named != null && profiles.containsKey(named) ? named : activeProfile;
    }

    /**
     * Renames profile {@code from} to {@code to}, keeping its place in the drop-down order, and points every reference
     * to it at the new name: the active profile and the planner, dialogue, event and guide profiles. The caller has
     * already checked that {@code from} exists and {@code to} is a free, valid name.
     */
    public void renameProfile(String from, String to) {
        Map<String, ProfileConfig> renamed = new LinkedHashMap<>();
        profiles.forEach((key, profile) -> renamed.put(key.equals(from) ? to : key, profile));
        profiles = renamed;
        if (from.equals(activeProfile)) activeProfile = to;
        if (agent != null) {
            if (from.equals(agent.planner)) agent.planner = to;
            if (from.equals(agent.dialogue)) agent.dialogue = to;
            if (from.equals(agent.events)) agent.events = to;
        }
        if (coach != null && from.equals(coach.profile)) coach.profile = to;
    }

    /**
     * Replaces this draft's sections with those of an imported settings file, section by section; a section the file
     * lacks keeps the draft's own. Profiles come with their active choice when the file names one of them.
     */
    public void adoptImported(ServerConfig imported) {
        if (imported.profiles != null && !imported.profiles.isEmpty()) {
            profiles = new LinkedHashMap<>(imported.profiles);
            activeProfile = profiles.containsKey(imported.activeProfile)
                    ? imported.activeProfile
                    : profiles.keySet().iterator().next();
        }
        if (imported.companion != null) companion = imported.companion;
        if (imported.chat != null) chat = imported.chat;
        if (imported.brain != null) brain = imported.brain;
        if (imported.tasks != null) tasks = imported.tasks;
        if (imported.memory != null) memory = imported.memory;
        if (imported.pathing != null) pathing = imported.pathing;
        if (imported.mining != null) mining = imported.mining;
        if (imported.places != null) places = imported.places;
        if (imported.structures != null) structures = imported.structures;
        if (imported.agent != null) agent = imported.agent;
        if (imported.autonomy != null) autonomy = imported.autonomy;
        if (imported.skills != null) skills = imported.skills;
        if (imported.coach != null) coach = imported.coach;
    }

    /** Fills missing sections and clamps ranges. Returns English descriptions of what was fixed, for the log. */
    public List<String> validate() {
        return validate(warning -> {});
    }

    List<String> validate(Consumer<String> budgetWarning) {
        List<String> problems = new ArrayList<>();
        if (logging == null) {
            logging = new LoggingSection();
            problems.add("logging was missing");
        }
        String level = logging.level == null ? "" : logging.level.strip().toLowerCase(java.util.Locale.ROOT);
        if (!List.of("off", "normal", "detailed", "trace").contains(level)) {
            problems.add("logging.level must be off|normal|detailed|trace, using normal");
            level = "normal";
        }
        logging.level = level;
        logging.maxFileBytes =
                clampLong(problems, "logging.maxFileBytes", logging.maxFileBytes, 1_048_576L, 268_435_456L);
        logging.maxTotalBytes =
                clampLong(problems, "logging.maxTotalBytes", logging.maxTotalBytes, 1_048_576L, 2_147_483_648L);
        if (logging.maxTotalBytes < logging.maxFileBytes) {
            problems.add("logging.maxTotalBytes is below logging.maxFileBytes, using " + logging.maxFileBytes);
            logging.maxTotalBytes = logging.maxFileBytes;
        }
        logging.retentionDays = clamp(problems, "logging.retentionDays", logging.retentionDays, 1, 90);
        logging.maxSessionsPerOwner =
                clamp(problems, "logging.maxSessionsPerOwner", logging.maxSessionsPerOwner, 1, 200);
        if (skills == null) skills = new SkillsSection();
        skills.promptBudget =
                clamp(problems, "skills.promptBudget", skills.promptBudget, 200, SkillsSection.MAX_PROMPT_BUDGET);
        skills.modelWritesPerHour = clamp(problems, "skills.modelWritesPerHour", skills.modelWritesPerHour, 0, 60);
        skills.writesPerOutcome = clamp(problems, "skills.writesPerOutcome", skills.writesPerOutcome, 0, 2);
        skills.ownerCount = clamp(problems, "skills.ownerCount", skills.ownerCount, 1, 64);
        skills.serverCount = clamp(problems, "skills.serverCount", skills.serverCount, 1, 32);
        skills.totalChars = clamp(problems, "skills.totalChars", skills.totalChars, 4000, 96_000);
        if (profiles == null) {
            profiles = new LinkedHashMap<>();
            problems.add("profiles was missing");
        }
        var providers = ProviderRegistry.withBuiltins(null);
        profiles.forEach((name, profile) -> validateProfile(name, profile, providers, problems, budgetWarning));
        if (companion == null) {
            companion = new CompanionSection();
            problems.add("companion was missing");
        }
        companion.hintLanguage =
                companion.hintLanguage != null && "zh".equalsIgnoreCase(companion.hintLanguage.strip()) ? "zh" : "";
        if (companion.chunkLoading == null) {
            companion.chunkLoading = new ChunkLoadingSection();
            problems.add("companion.chunkLoading was missing");
        }
        companion.chunkLoading.radius =
                clamp(problems, "companion.chunkLoading.radius", companion.chunkLoading.radius, 0, 4);
        companion.respawnDelaySec = clamp(
                problems,
                "companion.respawnDelaySec",
                companion.respawnDelaySec,
                0,
                CompanionSection.MAX_RESPAWN_WAIT_SEC);
        companion.respawnTimeoutSec = clamp(
                problems,
                "companion.respawnTimeoutSec",
                companion.respawnTimeoutSec,
                companion.respawnDelaySec,
                CompanionSection.MAX_RESPAWN_WAIT_SEC);
        companion.respawnThreatRadius = clamp(
                problems,
                "companion.respawnThreatRadius",
                companion.respawnThreatRadius,
                1,
                CompanionSection.MAX_RESPAWN_THREAT_RADIUS);
        companion.respawnFallbackMaxRadius = clamp(
                problems,
                "companion.respawnFallbackMaxRadius",
                companion.respawnFallbackMaxRadius,
                1,
                CompanionSection.MAX_RESPAWN_FALLBACK_RADIUS);
        companion.respawnFallbackMinRadius = clamp(
                problems,
                "companion.respawnFallbackMinRadius",
                companion.respawnFallbackMinRadius,
                1,
                companion.respawnFallbackMaxRadius);
        // Relaxed means never stricter than the radius that already failed before the deadline.
        companion.respawnFallbackThreatRadius = clamp(
                problems,
                "companion.respawnFallbackThreatRadius",
                companion.respawnFallbackThreatRadius,
                1,
                companion.respawnThreatRadius);
        InteractionStyle interactionStyle = InteractionStyle.fromName(companion.interactionStyle);
        if (interactionStyle == null) {
            problems.add("companion.interactionStyle " + companion.interactionStyle
                    + " is not concise, balanced or expressive, using balanced");
            companion.interactionStyle = InteractionStyle.BALANCED.configValue();
        } else {
            companion.interactionStyle = interactionStyle.configValue();
        }
        if (chat == null) {
            chat = new ChatSection();
            problems.add("chat was missing");
        }
        ProactiveChatFrequency frequency = ProactiveChatFrequency.fromName(chat.proactiveChatFrequency);
        if (frequency == null) {
            problems.add("chat.proactiveChatFrequency must be quiet, normal or chatty, using chatty");
            frequency = ProactiveChatFrequency.CHATTY;
        }
        chat.proactiveChatFrequency = frequency.configValue();
        if (brain == null) {
            brain = new BrainSection();
            problems.add("brain was missing");
        }
        if (tasks == null) {
            tasks = new TasksSection();
            problems.add("tasks was missing");
        }
        if (tasks.resources == null) {
            tasks.resources = new ResourceSection();
            problems.add("tasks.resources was missing");
        }
        tasks.resources.localRadius =
                clamp(problems, "tasks.resources.localRadius", tasks.resources.localRadius, 16, 128);
        tasks.resources.expeditionRadius = clamp(
                problems,
                "tasks.resources.expeditionRadius",
                tasks.resources.expeditionRadius,
                tasks.resources.localRadius,
                2_048);
        tasks.resources.localTicks =
                clamp(problems, "tasks.resources.localTicks", tasks.resources.localTicks, 200, 12_000);
        tasks.resources.expeditionTicks = clamp(
                problems,
                "tasks.resources.expeditionTicks",
                tasks.resources.expeditionTicks,
                tasks.resources.localTicks,
                48_000);
        tasks.resources.observationRadius =
                clamp(problems, "tasks.resources.observationRadius", tasks.resources.observationRadius, 4, 64);
        tasks.resources.ownerSightRadius =
                clamp(problems, "tasks.resources.ownerSightRadius", tasks.resources.ownerSightRadius, 8, 128);
        tasks.resources.ownerHoldDistance = clamp(
                problems,
                "tasks.resources.ownerHoldDistance",
                tasks.resources.ownerHoldDistance,
                tasks.resources.ownerSightRadius + 1,
                512);
        tasks.resources.ownerResumeDistance = clamp(
                problems,
                "tasks.resources.ownerResumeDistance",
                tasks.resources.ownerResumeDistance,
                1,
                tasks.resources.ownerHoldDistance - 1);
        if (tasks.trading == null) {
            tasks.trading = new TradingSection();
            problems.add("tasks.trading was missing");
        }
        tasks.trading.observationRadius =
                clamp(problems, "tasks.trading.observationRadius", tasks.trading.observationRadius, 8, 64);
        tasks.trading.quoteFreshTicks =
                clamp(problems, "tasks.trading.quoteFreshTicks", tasks.trading.quoteFreshTicks, 20, 72_000);
        tasks.trading.locationFreshTicks =
                clamp(problems, "tasks.trading.locationFreshTicks", tasks.trading.locationFreshTicks, 20, 72_000);
        tasks.trading.idleRefreshIntervalTicks = clamp(
                problems,
                "tasks.trading.idleRefreshIntervalTicks",
                tasks.trading.idleRefreshIntervalTicks,
                200,
                12_000);
        tasks.trading.maxWaitTicks =
                clamp(problems, "tasks.trading.maxWaitTicks", tasks.trading.maxWaitTicks, 20, 12_000);
        tasks.trading.waitTicks =
                clamp(problems, "tasks.trading.waitTicks", tasks.trading.waitTicks, 20, tasks.trading.maxWaitTicks);
        tasks.trading.maxBarterIngots =
                clamp(problems, "tasks.trading.maxBarterIngots", tasks.trading.maxBarterIngots, 1, 64);
        tasks.trading.barterDefaultIngots = clamp(
                problems,
                "tasks.trading.barterDefaultIngots",
                tasks.trading.barterDefaultIngots,
                1,
                tasks.trading.maxBarterIngots);
        if (memory == null) {
            memory = new MemorySection();
            problems.add("memory was missing");
        }
        if (pathing == null) {
            pathing = new PathingSection();
            problems.add("pathing was missing");
        }
        if (places == null) {
            places = new PlacesSection();
            problems.add("places was missing");
        }
        places.autoMineMinBlocks = clamp(problems, "places.autoMineMinBlocks", places.autoMineMinBlocks, 1, 256);
        places.maxPlaces = clamp(problems, "places.maxPlaces", places.maxPlaces, 8, 1_024);
        places.mergeRadius = clamp(problems, "places.mergeRadius", places.mergeRadius, 1, 64);
        places.promptLimit = clamp(problems, "places.promptLimit", places.promptLimit, 1, 12);
        places.promptBudget = clamp(problems, "places.promptBudget", places.promptBudget, 200, 4_000);
        places.plannerLimit = clamp(problems, "places.plannerLimit", places.plannerLimit, 1, 128);
        places.villageRadius = clamp(problems, "places.villageRadius", places.villageRadius, 16, 512);
        if (structures == null) {
            structures = new StructuresSection();
            problems.add("structures was missing");
        }
        if (agent == null) {
            agent = new AgentSection();
            problems.add("agent was missing");
        }
        agent.maxReplans = clamp(problems, "agent.maxReplans", agent.maxReplans, 0, 10);
        agent.recoveryFailureLimit = clamp(problems, "agent.recoveryFailureLimit", agent.recoveryFailureLimit, 1, 10);
        agent.recoveryCooldownSec = clamp(problems, "agent.recoveryCooldownSec", agent.recoveryCooldownSec, 0, 600);
        agent.goalTickSec = clamp(problems, "agent.goalTickSec", agent.goalTickSec, 10, 600);
        agent.plannerTimeoutSec = clamp(problems, "agent.plannerTimeoutSec", agent.plannerTimeoutSec, 5, 120);
        agent.plannerRetries = clamp(problems, "agent.plannerRetries", agent.plannerRetries, 1, 4);
        String plannerMode =
                agent.plannerMode == null ? "" : agent.plannerMode.strip().toLowerCase(Locale.ROOT);
        if (!PlannerMode.CONFIG_VALUES.contains(plannerMode)) {
            problems.add("agent.plannerMode " + agent.plannerMode + " is not auto, off or always, using auto");
            plannerMode = "auto";
        }
        agent.plannerMode = plannerMode;
        if (agent.planner != null) {
            agent.planner = agent.planner.strip();
            if (agent.planner.isEmpty()) {
                agent.planner = null;
            } else if (!profiles.containsKey(agent.planner)) {
                problems.add("agent.planner " + agent.planner + " is not a configured profile, using active profile");
                agent.planner = null;
            }
        }
        if (agent.dialogue != null) {
            agent.dialogue = agent.dialogue.strip();
            if (agent.dialogue.isEmpty()) {
                agent.dialogue = null;
            } else if (!profiles.containsKey(agent.dialogue)) {
                problems.add("agent.dialogue is not a configured profile; dialogue will be unavailable");
            }
        }
        if (agent.events != null) {
            agent.events = agent.events.strip();
            if (agent.events.isEmpty()) {
                agent.events = null;
            } else if (!profiles.containsKey(agent.events)) {
                problems.add("agent.events is not a configured profile; using normal event routing");
            }
        }
        if (coach == null) {
            coach = new CoachSection();
            problems.add("coach was missing");
        }
        coach.intervalSec = clamp(problems, "coach.intervalSec", coach.intervalSec, 30, 3_600);
        coach.maxPerHour = clamp(problems, "coach.maxPerHour", coach.maxPerHour, 0, 60);
        coach.unchangedRecheckSec = clamp(problems, "coach.unchangedRecheckSec", coach.unchangedRecheckSec, 30, 86_400);
        if (coach.profile != null) {
            coach.profile = coach.profile.strip();
            if (coach.profile.isEmpty()) {
                coach.profile = null;
            } else if (!profiles.containsKey(coach.profile)) {
                // Kept as written: a profile that is still to be added (or was renamed by hand) must not be erased
                // from the file. coachProfileName() answers with the active profile meanwhile.
                problems.add("coach.profile " + coach.profile + " is not a configured profile, using active profile");
            }
        }
        if (agent.promptBudget != 0) {
            agent.promptBudget = clamp(problems, "agent.promptBudget", agent.promptBudget, 2_000, 60_000);
        }
        if (agent.autonomy == null
                || !List.of("passive", "assistive", "autonomous")
                        .contains(agent.autonomy.toLowerCase(java.util.Locale.ROOT))) {
            problems.add(
                    "agent.autonomy " + agent.autonomy + " is not passive, assistive or autonomous, using assistive");
            agent.autonomy = "assistive";
        } else {
            agent.autonomy = agent.autonomy.toLowerCase(java.util.Locale.ROOT);
        }
        if (autonomy == null) {
            autonomy = new AutonomySection();
            problems.add("autonomy was missing");
        }
        autonomy.idleMinutes = clamp(problems, "autonomy.idleMinutes", autonomy.idleMinutes, 1, 120);
        autonomy.resumeAfterSec = clamp(problems, "autonomy.resumeAfterSec", autonomy.resumeAfterSec, 10, 900);
        autonomy.shiftMinutes = clamp(problems, "autonomy.shiftMinutes", autonomy.shiftMinutes, 3, 120);
        autonomy.maxShiftsPerHour = clamp(problems, "autonomy.maxShiftsPerHour", autonomy.maxShiftsPerHour, 1, 60);
        autonomy.offlineShiftsPerHour =
                clamp(problems, "autonomy.offlineShiftsPerHour", autonomy.offlineShiftsPerHour, 0, 60);
        autonomy.failCooldownMin = clamp(problems, "autonomy.failCooldownMin", autonomy.failCooldownMin, 1, 240);
        autonomy.keepItems = keepItems(problems, autonomy.keepItems);
        structures.maxNearbySpawned =
                clamp(problems, "structures.maxNearbySpawned", structures.maxNearbySpawned, 1, 16);
        if (pathing.breakBlacklist == null) {
            pathing.breakBlacklist = new ArrayList<>(PathingConfig.DEFAULTS.breakBlacklist());
            problems.add("pathing.breakBlacklist was missing");
        }
        if (pathing.placeBlacklist == null) {
            pathing.placeBlacklist = new ArrayList<>(PathingConfig.DEFAULTS.placeBlacklist());
            problems.add("pathing.placeBlacklist was missing");
        }
        pathing.searchBudgetMs = clamp(problems, "pathing.searchBudgetMs", pathing.searchBudgetMs, 1, 10);
        pathing.maxNodes = clamp(problems, "pathing.maxNodes", pathing.maxNodes, 1_000, 100_000);
        pathing.maxGatherBlocks = clamp(problems, "pathing.maxGatherBlocks", pathing.maxGatherBlocks, 0, 256);
        pathing.searchBudgetPerTickMs =
                clamp(problems, "pathing.searchBudgetPerTickMs", pathing.searchBudgetPerTickMs, 5, 200);
        if (mining == null) {
            mining = new MiningSection();
            problems.add("mining was missing");
        }
        if (mining.valuableBlocks == null) {
            mining.valuableBlocks = new ArrayList<>(MiningRuntimeSettings.DEFAULT_VALUABLE);
            problems.add("mining.valuableBlocks was missing");
        }
        mining.catchBlocks = clamp(problems, "mining.catchBlocks", mining.catchBlocks, 0, 27);
        brain.maxToolStepsPerTurn = clamp(problems, "brain.maxToolStepsPerTurn", brain.maxToolStepsPerTurn, 1, 32);
        brain.historyMessages = clamp(problems, "brain.historyMessages", brain.historyMessages, 6, 200);
        brain.requestTimeoutSec = clamp(problems, "brain.requestTimeoutSec", brain.requestTimeoutSec, 5, 600);
        brain.cooldownMs = clamp(problems, "brain.cooldownMs", brain.cooldownMs, 0, 60_000);
        chat.maxReplyChars = clamp(problems, "chat.maxReplyChars", chat.maxReplyChars, 32, 256);
        chat.hearingRadius =
                clamp(problems, "chat.hearingRadius", chat.hearingRadius, 4, ChatSection.MAX_OWNER_HEARING_RADIUS);
        chat.guestCooldownMs = clamp(problems, "chat.guestCooldownMs", chat.guestCooldownMs, 0, 60_000);
        tasks.mineSearchRadius = clamp(problems, "tasks.mineSearchRadius", tasks.mineSearchRadius, 4, 64);
        tasks.taskTimeoutSec = clamp(problems, "tasks.taskTimeoutSec", tasks.taskTimeoutSec, 10, 3600);
        tasks.placeIntervalTicks = clamp(problems, "tasks.placeIntervalTicks", tasks.placeIntervalTicks, 1, 40);
        tasks.queueMaxJobs = clamp(problems, "tasks.queueMaxJobs", tasks.queueMaxJobs, 1, 128);
        tasks.queueMaxPlans = clamp(problems, "tasks.queueMaxPlans", tasks.queueMaxPlans, 1, 16);
        tasks.queueBlockedNoticeSec =
                clamp(problems, "tasks.queueBlockedNoticeSec", tasks.queueBlockedNoticeSec, 5, 600);
        tasks.queueDecisionReminderSec =
                clamp(problems, "tasks.queueDecisionReminderSec", tasks.queueDecisionReminderSec, 1, 3600);
        tasks.queueMaxStepsPerAdd = clamp(problems, "tasks.queueMaxStepsPerAdd", tasks.queueMaxStepsPerAdd, 1, 64);
        tasks.freeTimeWatchdogSec = clamp(problems, "tasks.freeTimeWatchdogSec", tasks.freeTimeWatchdogSec, 1, 600);
        tasks.treeSearchRadius = clamp(problems, "tasks.treeSearchRadius", tasks.treeSearchRadius, 4, 64);
        tasks.treePerceptionRadius = clamp(problems, "tasks.treePerceptionRadius", tasks.treePerceptionRadius, 4, 24);
        memory.maxFactChars = clamp(problems, "memory.maxFactChars", memory.maxFactChars, 40, 512);
        memory.maxFactsPerPlayer = clamp(problems, "memory.maxFactsPerPlayer", memory.maxFactsPerPlayer, 1, 128);
        memory.maxWorldFacts = clamp(problems, "memory.maxWorldFacts", memory.maxWorldFacts, 1, 200);
        memory.transcriptMaxEntries =
                clamp(problems, "memory.transcriptMaxEntries", memory.transcriptMaxEntries, 20, 2_000);
        memory.transcriptMaxTextChars =
                clamp(problems, "memory.transcriptMaxTextChars", memory.transcriptMaxTextChars, 100, 2_000);
        memory.transcriptRetentionDays =
                clamp(problems, "memory.transcriptRetentionDays", memory.transcriptRetentionDays, 1, 90);
        memory.compactAtPercent = clamp(problems, "memory.compactAtPercent", memory.compactAtPercent, 50, 100);
        String retrieval =
                memory.retrieval == null ? "" : memory.retrieval.strip().toLowerCase(java.util.Locale.ROOT);
        if (!List.of("off", "lexical").contains(retrieval)) {
            problems.add("memory.retrieval " + memory.retrieval + " is not off or lexical, using off");
            retrieval = "off";
        }
        memory.retrieval = retrieval;
        memory.retrievalTopK = clamp(problems, "memory.retrievalTopK", memory.retrievalTopK, 1, 8);
        memory.retrievalMaxChars = clamp(problems, "memory.retrievalMaxChars", memory.retrievalMaxChars, 200, 4_000);
        return problems;
    }

    private static final int MAX_KEEP_ITEMS = 32;
    private static final java.util.regex.Pattern ITEM_OR_TAG =
            java.util.regex.Pattern.compile("#?[a-z0-9_.-]+:[a-z0-9_./-]+");

    /** Drops entries that are not an item id or a {@code #tag}, and keeps at most {@value #MAX_KEEP_ITEMS}. */
    private static List<String> keepItems(List<String> problems, List<String> items) {
        if (items == null) {
            problems.add("autonomy.keepItems was missing");
            return new ArrayList<>(AutonomySettings.DEFAULT_KEEP);
        }
        List<String> valid = new ArrayList<>();
        for (String item : items) {
            if (item == null || !ITEM_OR_TAG.matcher(item).matches()) {
                problems.add("autonomy.keepItems entry " + item + " is not an item id or tag, dropped");
            } else if (valid.size() < MAX_KEEP_ITEMS) {
                valid.add(item);
            }
        }
        if (items.size() > valid.size() && valid.size() == MAX_KEEP_ITEMS) {
            problems.add("autonomy.keepItems keeps only the first " + MAX_KEEP_ITEMS + " entries");
        }
        return valid;
    }

    private static int clamp(List<String> problems, String name, int value, int min, int max) {
        int clamped = Math.max(min, Math.min(max, value));
        if (clamped != value) {
            problems.add(name + " " + value + " is outside " + min + ".." + max + ", using " + clamped);
        }
        return clamped;
    }

    private static long clampLong(List<String> problems, String name, long value, long min, long max) {
        long clamped = Math.max(min, Math.min(max, value));
        if (clamped != value) {
            problems.add(name + " " + value + " is outside " + min + ".." + max + ", using " + clamped);
        }
        return clamped;
    }

    private static void validateProfile(
            String name,
            ProfileConfig profile,
            ProviderRegistry providers,
            List<String> problems,
            Consumer<String> budgetWarning) {
        if (profile == null) return;
        String protocol = profile.model == null
                ? ""
                : providers
                        .requestProtocol(profile.provider, profile.model, profile.routing)
                        .orElse("");
        if (profile.reasoningEffort != null) {
            String effort = profile.reasoningEffort.strip().toLowerCase(Locale.ROOT);
            boolean valid = switch (protocol) {
                case "anthropic_messages" ->
                    List.of("low", "medium", "high", "xhigh", "max").contains(effort);
                case "openai_responses", "openai_chat" ->
                    List.of("none", "minimal", "low", "medium", "high", "xhigh", "max")
                            .contains(effort);
                default -> false;
            };
            if (valid) {
                profile.reasoningEffort = effort;
            } else {
                problems.add("Invalid model reasoningEffort; using the provider default");
                profile.reasoningEffort = null;
            }
        }
        int minimum = dev.friendai.agent.llm.protocol.AnthropicMessagesProtocol.MIN_ADAPTIVE_MAX_TOKENS;
        if ("anthropic_messages".equals(protocol)
                && dev.friendai.agent.llm.protocol.AnthropicMessagesProtocol.usesThinking(
                        profile.model, profile.reasoningEffort)
                && profile.maxTokens < minimum) {
            problems.add("Profile " + name + " maxTokens " + profile.maxTokens
                    + " is below the Anthropic thinking minimum, using " + minimum);
            budgetWarning.accept("Anthropic thinking requires maxTokens of at least " + minimum + "; using " + minimum
                    + " for a profile configured with " + profile.maxTokens);
            profile.maxTokens = minimum;
        }
    }

    public LlmProfile toLlmProfile(Function<String, String> env) {
        return toLlmProfile(activeProfile, env);
    }

    /** The named profile as an LLM profile; the planner may use a different one from the main brain. */
    public LlmProfile toLlmProfile(String profileName, Function<String, String> env) {
        ProfileConfig p = profiles == null ? null : profiles.get(profileName);
        if (p == null) {
            throw new ConfigException(UserMessage.of("friendai.error.config.profile_missing", profileName));
        }
        return p.toLlmProfile(env);
    }
}
