package dev.friendai.infrastructure.persistence.social;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.friendai.features.social.SocialMemoryRepository;
import dev.friendai.features.social.SocialMemorySave;
import dev.friendai.foundation.persistence.StoreCodec;
import dev.friendai.foundation.persistence.StoreWriteStatus;
import dev.friendai.foundation.persistence.UnsupportedStoreVersionException;
import dev.friendai.infrastructure.persistence.OwnerFileStore;
import dev.friendai.infrastructure.persistence.OwnerStoreWriter;
import java.nio.file.Path;
import java.util.UUID;

/**
 * One independently versioned record per owner for the social director's raised subjects and learned taste.
 *
 * <p>A missing file, a corrupt one and a record from a newer build all read as {@link SocialMemorySave#EMPTY}, so the
 * director starts a clean session instead of failing the tick; the underlying store backs up corruption and leaves a
 * newer record untouched, which {@link #save} respects by writing nothing.
 */
public final class SocialMemoryStore implements SocialMemoryRepository, AutoCloseable {
    public static final int FORMAT_VERSION = 1;
    private static final long MAX_BYTES = 128 * 1024;
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();
    private final OwnerFileStore<State> store;

    public SocialMemoryStore(Path directory, OwnerStoreWriter writer) {
        this(OwnerFileStore.Factory.borrowing(writer), directory);
    }

    public SocialMemoryStore(OwnerFileStore.Factory stores, Path directory) {
        store = stores.create(directory, new Codec());
    }

    @Override
    public SocialMemorySave state(UUID owner) {
        try {
            return SocialMemorySave.decode(store.book(owner).payload).orElse(SocialMemorySave.EMPTY);
        } catch (UnsupportedStoreVersionException newer) {
            return SocialMemorySave.EMPTY;
        }
    }

    @Override
    public void save(UUID owner, SocialMemorySave value) {
        String payload = value.encode();
        State state;
        try {
            state = store.book(owner);
        } catch (UnsupportedStoreVersionException newer) {
            // A newer build owns this record: the session keeps going and its file is never replaced.
            return;
        }
        if (payload.equals(state.payload)) {
            return;
        }
        state.payload = payload;
        state.revision++;
    }

    public StoreWriteStatus status(UUID owner) {
        return store.status(owner);
    }

    public void flushIfDue() {
        store.flushIfDue();
    }

    public void flushAll() {
        store.flushAll();
    }

    @Override
    public void close() {
        store.close();
    }

    private record File(int formatVersion, long revision, String payload) {}

    private static final class State {
        private long revision;
        private String payload;

        private File snapshot() {
            return new File(FORMAT_VERSION, revision, payload);
        }
    }

    private static final class Codec implements StoreCodec<State> {
        @Override
        public State load(String json) {
            State state = new State();
            if (json == null) return state;
            File file = GSON.fromJson(json, File.class);
            if (file == null) throw new IllegalArgumentException("Empty social memory file.");
            if (file.formatVersion() != FORMAT_VERSION) throw new UnsupportedStoreVersionException();
            if (file.payload() != null
                    && SocialMemorySave.decode(file.payload()).isEmpty())
                throw new IllegalArgumentException("Invalid social memory payload.");
            state.revision = Math.max(0, file.revision());
            state.payload = file.payload();
            return state;
        }

        @Override
        public String save(State value) {
            return GSON.toJson(value.snapshot());
        }

        @Override
        public long revision(State value) {
            return value.revision;
        }

        @Override
        public long maxBytes() {
            return MAX_BYTES;
        }
    }

    /** Write status per loaded owner, for the runtime store-health view. */
    public java.util.Map<java.util.UUID, dev.friendai.foundation.persistence.StoreWriteStatus> statuses() {
        return store.statuses();
    }
}
