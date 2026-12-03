package dev.friendai.server.agent;

import dev.friendai.FriendaiMod;
import dev.friendai.agent.llm.StreamingHttpTransport;
import dev.friendai.agent.llm.provider.ProviderRegistry;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.foundation.diagnostics.ConfigException;
import dev.friendai.foundation.diagnostics.SecretRedactor;
import dev.friendai.infrastructure.config.SecretResolver;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.llm.LlmClient;
import dev.friendai.llm.http.HttpTransport;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.UnaryOperator;

/** Builds the configured model gateways and keeps their redacted display metadata. */
public final class AgentGatewayFactory {
    private final HttpClient httpClient = HttpClient.newHttpClient();
    private final UnaryOperator<String> redactor = SecretRedactor.of(this::configuredSecrets);
    private ServerConfig config;
    private LlmGateway current;
    private LlmGateway planner;
    private LlmGateway dialogue;
    private LlmGateway events;
    private LlmGateway coach;
    private boolean usable;
    private String activeModel = "";
    private String activeProvider = "";
    private String plannerProfileName = "";
    private String plannerModel = "";

    /** Rebuilds configured clients; broken profiles become reportable gateways. */
    public void reload(ServerConfig cfg) {
        this.config = cfg;
        this.usable = false;
        ServerConfig.ProfileConfig profile = cfg.profiles.get(cfg.activeProfile);
        activeProvider = profile == null ? "?" : profile.provider;
        activeModel = profile == null ? "?" : profile.model;
        Duration timeout = Duration.ofSeconds(cfg.brain.requestTimeoutSec);
        // One budget for the whole exchange: a retry and a streamed fallback spend it, they do not each get a fresh
        // one.
        HttpTransport transport = new HttpTransport(httpClient, timeout, 2, Duration.ofMillis(500), timeout);
        StreamingHttpTransport streaming =
                new dev.friendai.infrastructure.llm.HttpStreamingTransport(httpClient, timeout);
        try {
            current = new LlmClient(
                    ProviderRegistry.withBuiltins(transport), cfg.toLlmProfile(System::getenv), streaming, timeout);
            usable = true;
        } catch (ConfigException e) {
            current = (system, messages, toolSpecs) -> CompletableFuture.failedFuture(e);
        }
        planner = null;
        plannerProfileName = cfg.activeProfile;
        plannerModel = profile == null ? "?" : profile.model;
        String selectedProfile = cfg.agent.planner;
        if (selectedProfile != null && !selectedProfile.isBlank()) {
            if (cfg.profiles.containsKey(selectedProfile)) {
                try {
                    planner = new LlmClient(
                            ProviderRegistry.withBuiltins(transport),
                            cfg.toLlmProfile(selectedProfile, System::getenv),
                            streaming,
                            timeout);
                    plannerProfileName = selectedProfile;
                    plannerModel = cfg.profiles.get(selectedProfile).model;
                } catch (ConfigException e) {
                    FriendaiMod.LOGGER.warn("The planner profile is unusable; the main profile plans instead");
                }
            } else {
                FriendaiMod.LOGGER.warn("agent.planner names an unknown profile; the main profile plans instead");
            }
        }
        dialogue = speakingGateway(cfg, cfg.agent.dialogue, transport, streaming, timeout);
        String eventProfile = cfg.agent.events;
        events = eventProfile != null && cfg.profiles.containsKey(eventProfile)
                ? speakingGateway(cfg, eventProfile, transport, streaming, timeout)
                : null;
        coach = coachGateway(cfg, transport, streaming, timeout);
        FriendaiMod.LOGGER.info(
                "Planner profile: {} (model {})",
                redactor.apply(String.valueOf(plannerProfileName)),
                redactor.apply(String.valueOf(plannerModel)));
    }

    private static LlmGateway speakingGateway(
            ServerConfig cfg,
            String name,
            HttpTransport transport,
            StreamingHttpTransport streaming,
            Duration timeout) {
        if (name == null || name.isBlank()) return null;
        try {
            return new LlmClient(
                    ProviderRegistry.withBuiltins(transport),
                    cfg.toLlmProfile(name, System::getenv),
                    streaming,
                    timeout);
        } catch (ConfigException e) {
            // A profile that failed to open must not give a speaking turn access to game tools.
            return (system, messages, toolSpecs) -> CompletableFuture.failedFuture(e);
        }
    }

    /**
     * The guide's gateway: the named coach profile, else the active (work) profile. A profile without the credentials
     * its provider needs yields none, so a server with no usable model never spends the proactive cadence on looks
     * that cannot be answered.
     */
    private LlmGateway coachGateway(
            ServerConfig cfg, HttpTransport transport, StreamingHttpTransport streaming, Duration timeout) {
        // Validation already dropped an unknown coach profile, so null here means the active profile.
        String name = cfg.coach.profile != null && cfg.profiles.containsKey(cfg.coach.profile)
                ? cfg.coach.profile
                : cfg.activeProfile;
        dev.friendai.agent.llm.provider.LlmProfile profile;
        try {
            profile = cfg.toLlmProfile(name, System::getenv);
        } catch (ConfigException e) {
            return null;
        }
        boolean keyless = ProviderRegistry.withBuiltins(transport)
                .preset(profile.provider())
                .map(preset -> preset.authStyle() == dev.friendai.agent.llm.provider.AuthStyle.NONE)
                .orElse(false);
        if (!keyless && (profile.apiKey() == null || profile.apiKey().isBlank())) return null;
        return name.equals(cfg.activeProfile) ? current : speakingGateway(cfg, name, transport, streaming, timeout);
    }

    LlmGateway main(CompanionSession session) {
        return Optional.ofNullable(session.gatewayOverride()).orElse(current);
    }

    LlmGateway planner(CompanionSession session) {
        return planner == null ? main(session) : planner;
    }

    LlmGateway dialogue(CompanionSession session) {
        return session.gatewayOverride() == null ? dialogue : null;
    }

    LlmGateway events(CompanionSession session) {
        return session.gatewayOverride() == null ? events : null;
    }

    /**
     * The words-only gateway for the guide's look at the owner's progress, or null when no usable model answers it; a
     * scripted session keeps its script.
     */
    LlmGateway coach(CompanionSession session) {
        return Optional.ofNullable(session.gatewayOverride()).orElse(coach);
    }

    UnaryOperator<String> redactor() {
        return redactor;
    }

    public String activeProvider() {
        return activeProvider;
    }

    public boolean usable() {
        return usable;
    }

    public String activeModel() {
        return activeModel;
    }

    public String plannerProfileName() {
        return plannerProfileName;
    }

    public String plannerModel() {
        return plannerModel;
    }

    private List<String> configuredSecrets() {
        List<String> secrets = new ArrayList<>();
        if (config != null) {
            for (ServerConfig.ProfileConfig profile : config.profiles.values()) {
                secrets.add(SecretResolver.resolve(profile.apiKey, System::getenv));
            }
        }
        return secrets;
    }
}
