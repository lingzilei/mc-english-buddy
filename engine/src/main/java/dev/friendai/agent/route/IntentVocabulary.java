package dev.friendai.agent.route;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.tools.ToolGroup;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The words the router recognizes, English and Russian, loaded from the {@code agent/intents_*.json} resources.
 * Stems match a token when equal, or as a prefix (four letters or more) or substring (five or more).
 */
public final class IntentVocabulary {
    private final List<String> questionMarkers;
    private final List<String> adviceQuestionMarkers;
    private final Map<String, Set<ToolGroup>> actionVerbs;
    private final Map<String, Set<ToolGroup>> topicWords;
    private final List<String> complexMarkers;
    private final List<String> planMarkers;
    private final List<String> conversationMarkers;

    IntentVocabulary(
            List<String> questionMarkers,
            List<String> adviceQuestionMarkers,
            Map<String, Set<ToolGroup>> actionVerbs,
            Map<String, Set<ToolGroup>> topicWords,
            List<String> complexMarkers,
            List<String> planMarkers,
            List<String> conversationMarkers) {
        this.questionMarkers = questionMarkers;
        this.adviceQuestionMarkers = adviceQuestionMarkers;
        this.actionVerbs = actionVerbs;
        this.topicWords = topicWords;
        this.complexMarkers = complexMarkers;
        this.planMarkers = planMarkers;
        this.conversationMarkers = List.copyOf(conversationMarkers);
    }

    /** Both languages merged. */
    public static IntentVocabulary load() {
        List<String> questions = new ArrayList<>();
        List<String> adviceQuestions = new ArrayList<>();
        Map<String, Set<ToolGroup>> verbs = new LinkedHashMap<>();
        Map<String, Set<ToolGroup>> topics = new LinkedHashMap<>();
        List<String> complex = new ArrayList<>();
        List<String> plans = new ArrayList<>();
        List<String> conversation = new ArrayList<>();
        for (String file : List.of("/agent/intents_en.json", "/agent/intents_ru.json")) {
            JsonObject json = read(file);
            strings(json, "question_markers", questions);
            strings(json, "advice_question_markers", adviceQuestions);
            groups(json, "action_verbs", verbs);
            groups(json, "topic_words", topics);
            strings(json, "complex_markers", complex);
            strings(json, "plan_request_markers", plans);
            strings(json, "conversation_markers", conversation);
        }
        return new IntentVocabulary(questions, adviceQuestions, verbs, topics, complex, plans, conversation);
    }

    /** Exact whole-utterance matches only: a greeting beside an order must never hide that order's tools. */
    public boolean isConversation(List<String> tokens) {
        return conversationMarkers.contains(String.join(" ", tokens));
    }

    public boolean startsWithQuestionMarker(String lowerText, List<String> tokens) {
        for (String marker : questionMarkers) {
            if (marker.contains(" ")
                    ? lowerText.startsWith(marker)
                    : (!tokens.isEmpty() && tokens.get(0).equals(marker))) {
                return true;
            }
        }
        return false;
    }

    /** Questions asking for a recommendation should not expose tools that can spend items. */
    public boolean isAdviceQuestion(String lowerText) {
        return adviceQuestionMarkers.stream().anyMatch(lowerText::contains);
    }

    /** Match a whole imperative word without the stems used for broader tool discovery. */
    boolean hasActionWord(String word) {
        return actionVerbs.containsKey(word);
    }

    /** The groups of every action verb in the tokens, keyed by verb stem, in first-seen order. */
    public Map<String, Set<ToolGroup>> verbsIn(List<String> tokens) {
        return match(actionVerbs, tokens);
    }

    /**
     * The action groups each word names, one entry per word that names any. Counting kinds of work by word, not by
     * stem, keeps one verb that two stems match ("добудь" is both a gathering stem and an obtain verb) one kind.
     */
    public List<Set<ToolGroup>> verbGroupsPerWord(List<String> tokens) {
        List<Set<ToolGroup>> words = new ArrayList<>();
        for (String token : tokens) {
            Set<ToolGroup> groups = EnumSet.noneOf(ToolGroup.class);
            for (Map.Entry<String, Set<ToolGroup>> entry : actionVerbs.entrySet()) {
                if (matches(token, entry.getKey())) groups.addAll(entry.getValue());
            }
            if (!groups.isEmpty()) words.add(groups);
        }
        return words;
    }

    public Set<ToolGroup> topicGroupsIn(List<String> tokens) {
        Set<ToolGroup> groups = EnumSet.noneOf(ToolGroup.class);
        match(topicWords, tokens).values().forEach(groups::addAll);
        return groups;
    }

    public boolean hasComplexMarker(String lowerText) {
        return containsWords(complexMarkers, lowerText);
    }

    public boolean hasPlanRequest(String lowerText) {
        return containsWords(planMarkers, lowerText);
    }

    /**
     * True when one marker appears as whole words: "plan" is not found in "planks" or "plant", nor "then" in
     * "strengthen". An inflected form is listed as its own marker.
     */
    private static boolean containsWords(List<String> markers, String lowerText) {
        String words = " " + String.join(" ", words(lowerText)) + " ";
        for (String marker : markers) {
            List<String> markerWords = words(marker);
            if (!markerWords.isEmpty() && words.contains(" " + String.join(" ", markerWords) + " ")) return true;
        }
        return false;
    }

    private static List<String> words(String text) {
        List<String> words = new ArrayList<>();
        for (String word : NON_WORD.split(text)) {
            if (!word.isEmpty()) words.add(word);
        }
        return words;
    }

    private static final java.util.regex.Pattern NON_WORD = java.util.regex.Pattern.compile("[^\\p{L}\\p{N}]+");

    private static Map<String, Set<ToolGroup>> match(Map<String, Set<ToolGroup>> table, List<String> tokens) {
        Map<String, Set<ToolGroup>> found = new LinkedHashMap<>();
        for (String token : tokens) {
            for (Map.Entry<String, Set<ToolGroup>> entry : table.entrySet()) {
                if (matches(token, entry.getKey())) {
                    found.putIfAbsent(entry.getKey(), entry.getValue());
                }
            }
        }
        return found;
    }

    static boolean matches(String token, String stem) {
        if (token.equals(stem)) {
            return true;
        }
        // "farmer" is a noun/topic, not an inflection of the action verb "farm".
        if (stem.equals("farm") && (token.equals("farmer") || token.equals("farmers"))) {
            return false;
        }
        if (stem.length() >= 4 && token.startsWith(stem)) {
            return true;
        }
        return stem.length() >= 5 && token.contains(stem);
    }

    private static JsonObject read(String resource) {
        try (InputStream in = IntentVocabulary.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("missing vocabulary resource " + resource);
            }
            try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                return JsonParser.parseReader(reader).getAsJsonObject();
            }
        } catch (IOException e) {
            throw new IllegalStateException("cannot read " + resource, e);
        }
    }

    private static void strings(JsonObject json, String key, List<String> into) {
        if (json.has(key)) {
            for (JsonElement e : json.getAsJsonArray(key)) {
                into.add(e.getAsString().toLowerCase(java.util.Locale.ROOT));
            }
        }
    }

    private static void groups(JsonObject json, String key, Map<String, Set<ToolGroup>> into) {
        if (!json.has(key)) {
            return;
        }
        for (Map.Entry<String, JsonElement> entry : json.getAsJsonObject(key).entrySet()) {
            Set<ToolGroup> groups = EnumSet.noneOf(ToolGroup.class);
            JsonArray array = entry.getValue().getAsJsonArray();
            for (JsonElement g : array) {
                ToolGroup.parse(g.getAsString()).ifPresent(groups::add);
            }
            into.put(entry.getKey().toLowerCase(java.util.Locale.ROOT), groups);
        }
    }
}
