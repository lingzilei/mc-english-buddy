package dev.friendai.features.memory.transcript;

import dev.friendai.foundation.conversation.Audience;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;

/**
 * One owner's bounded conversation transcript: both sides, keyed by a monotonic id. Pure Java; the store decides
 * when to persist. Text is normalized and capped here, so a caller cannot grow the file by accident.
 */
public final class TranscriptBook {
    private TranscriptLimits limits;
    private final TreeMap<Long, TranscriptEntry> entries = new TreeMap<>();
    private long nextId = 1;
    private long revision;
    private boolean dirty;

    public TranscriptBook(TranscriptLimits limits) {
        this.limits = Objects.requireNonNull(limits, "limits");
    }

    public TranscriptLimits limits() {
        return limits;
    }

    /** Appends a broadcast line, then prunes by age and count. Blank text and a missing player are ignored. */
    public synchronized TranscriptEntry add(
            UUID playerUuid, String playerName, Speaker speaker, String text, long now) {
        return add(playerUuid, playerName, speaker, text, now, Audience.PUBLIC);
    }

    /** Appends one line with its audience, then prunes by age and count. */
    public synchronized TranscriptEntry add(
            UUID playerUuid, String playerName, Speaker speaker, String text, long now, Audience audience) {
        if (playerUuid == null || speaker == null) {
            return null;
        }
        String normalized = normalize(text);
        if (normalized.isEmpty()) {
            return null;
        }
        TranscriptEntry entry = new TranscriptEntry(
                nextId++,
                now,
                playerUuid,
                playerName == null ? "" : playerName.strip(),
                speaker,
                truncate(normalized),
                audience);
        entries.put(entry.id(), entry);
        pruneLocked(now);
        dirty = true;
        revision++;
        return entry;
    }

    /**
     * Applies new bounds to this live book in place, so a reloaded config reaches a transcript the server already
     * opened. The object, its stored ids and {@link #nextId()} stay as they are; existing text is normalized and
     * capped, entries are pruned by the new age and count limits, and only a real data change marks the book dirty.
     */
    public synchronized void applyLimits(TranscriptLimits limits, long now) {
        if (limits == null) {
            return;
        }
        this.limits = limits;
        boolean changed = pruneLocked(now);
        for (java.util.Map.Entry<Long, TranscriptEntry> entry : entries.entrySet()) {
            TranscriptEntry capped = capped(entry.getValue());
            if (capped != entry.getValue()) {
                entry.setValue(capped);
                changed = true;
            }
        }
        if (changed) {
            dirty = true;
            revision++;
        }
    }

    /** Drops entries older than the retention window, then the oldest entries beyond the count cap. */
    public synchronized void prune(long now) {
        if (pruneLocked(now)) {
            dirty = true;
            revision++;
        }
    }

    private boolean pruneLocked(long now) {
        boolean changed = false;
        if (limits.retentionMillis() > 0) {
            long cutoff = now - limits.retentionMillis();
            while (!entries.isEmpty() && entries.firstEntry().getValue().atMillis() < cutoff) {
                entries.pollFirstEntry();
                changed = true;
            }
        }
        while (entries.size() > limits.maxEntries()) {
            entries.pollFirstEntry();
            changed = true;
        }
        return changed;
    }

    /** Entries of one player inside the window, oldest first unless {@code newestFirst}. */
    public synchronized List<TranscriptEntry> query(
            UUID playerUuid, long sinceMillis, long beforeId, int limit, boolean newestFirst) {
        if (playerUuid == null || limit < 1) {
            return List.of();
        }
        List<TranscriptEntry> matching = new ArrayList<>();
        for (TranscriptEntry entry : entries.values()) {
            if (!playerUuid.equals(entry.playerUuid()) || entry.atMillis() < sinceMillis) {
                continue;
            }
            if (beforeId > 0 && entry.id() >= beforeId) {
                continue;
            }
            matching.add(entry);
        }
        if (matching.size() > limit) {
            matching = newestFirst
                    ? new ArrayList<>(matching.subList(matching.size() - limit, matching.size()))
                    : new ArrayList<>(matching.subList(0, limit));
        }
        if (newestFirst) {
            matching.sort(Comparator.comparingLong(TranscriptEntry::id).reversed());
        }
        return List.copyOf(matching);
    }

    /**
     * The oldest timestamp a retained entry may carry at {@code now}; {@link Long#MIN_VALUE} when age never expires.
     * Every reader uses this one cutoff, so {@code recent_chat}, the memory panel and diagnostics agree.
     */
    public long retentionCutoff(long now) {
        return limits.cutoff(now);
    }

    /**
     * The newest {@code limit} entries inside the retention window at {@code now}, newest first. An entry that has
     * aged out is not returned even when no write or prune has removed it yet; the book itself is untouched.
     */
    public synchronized List<TranscriptEntry> all(int limit, long now) {
        long cutoff = retentionCutoff(now);
        List<TranscriptEntry> matching = new ArrayList<>();
        for (TranscriptEntry entry : entries.values()) {
            if (entry.atMillis() >= cutoff) {
                matching.add(entry);
            }
        }
        int cap = Math.max(0, limit);
        if (matching.size() > cap) {
            matching = new ArrayList<>(matching.subList(matching.size() - cap, matching.size()));
        }
        matching.sort(Comparator.comparingLong(TranscriptEntry::id).reversed());
        return List.copyOf(matching);
    }

    public synchronized List<TranscriptEntry> snapshot() {
        return List.copyOf(entries.values());
    }

    public synchronized int clearPlayer(UUID playerUuid) {
        if (playerUuid == null) {
            return 0;
        }
        int before = entries.size();
        entries.entrySet().removeIf(entry -> playerUuid.equals(entry.getValue().playerUuid()));
        int removed = before - entries.size();
        if (removed > 0) {
            dirty = true;
            revision++;
        }
        return removed;
    }

    public synchronized int clearAll() {
        int removed = entries.size();
        if (removed > 0) {
            entries.clear();
            dirty = true;
            revision++;
        }
        return removed;
    }

    public synchronized long revision() {
        return revision;
    }

    public synchronized boolean isDirty() {
        return dirty;
    }

    public synchronized void markClean() {
        dirty = false;
    }

    public synchronized long nextId() {
        return nextId;
    }

    /** Restores one entry from a file; malformed values are rejected by the caller. */
    synchronized void restore(TranscriptEntry entry) {
        entries.put(entry.id(), entry);
        nextId = Math.max(nextId, entry.id() + 1);
    }

    synchronized void restoreNextId(long value) {
        nextId = Math.max(nextId, value);
    }

    private String normalize(String text) {
        return text == null ? "" : text.strip().replaceAll("\\s+", " ");
    }

    private String truncate(String text) {
        if (text.length() <= limits.maxTextChars()) {
            return text;
        }
        return text.substring(0, Math.max(0, limits.maxTextChars() - 1)) + "…";
    }

    /** The same entry with its text re-normalized and capped, or the entry itself when nothing would change. */
    private TranscriptEntry capped(TranscriptEntry entry) {
        String text = truncate(normalize(entry.text()));
        return text.equals(entry.text())
                ? entry
                : new TranscriptEntry(
                        entry.id(),
                        entry.atMillis(),
                        entry.playerUuid(),
                        entry.playerName(),
                        entry.speaker(),
                        text,
                        entry.audience());
    }
}
