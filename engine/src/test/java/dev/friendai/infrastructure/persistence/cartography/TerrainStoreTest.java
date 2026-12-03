package dev.friendai.infrastructure.persistence.cartography;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.friendai.features.cartography.TerrainCell;
import dev.friendai.features.cartography.TerrainGrid;
import dev.friendai.features.cartography.TerrainMapSave;
import dev.friendai.features.cartography.TerrainRoad;
import dev.friendai.features.cartography.TerrainSite;
import dev.friendai.foundation.persistence.StoreReadOnlyReason;
import dev.friendai.infrastructure.persistence.OwnerStoreWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TerrainStoreTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-0000000000c1");

    @TempDir
    Path dir;

    @Test
    void aMissingRecordIsEmptyAndSaveRoundTrips() throws Exception {
        TerrainGrid saved = new TerrainGrid();
        saved.setGeneration(42);
        saved.addSite(new TerrainSite("minecraft:overworld", 4, -7, "village", "oak hollow", 1234));
        saved.addRoad(new TerrainRoad("minecraft:overworld", 4, -7, 40, 12, "path", 1235));
        saved.observe(new TerrainCell(
                new TerrainCell.CellKey("minecraft:overworld", 4, -7),
                "minecraft:forest",
                70,
                true,
                "minecraft:village",
                1234));
        try (var writer = new OwnerStoreWriter();
                var store = new TerrainStore(dir, writer)) {
            assertTrue(store.grid(OWNER).cells().isEmpty());
            assertFalse(Files.exists(dir.resolve(OWNER + ".json")));
            store.save(OWNER, saved);
            assertEquals(1, store.status(OWNER).currentRevision());
        }
        try (var writer = new OwnerStoreWriter();
                var reopened = new TerrainStore(dir, writer)) {
            TerrainGrid loaded = reopened.grid(OWNER);
            assertEquals(1, loaded.size());
            TerrainCell cell = loaded.cells().getFirst();
            assertEquals("minecraft:forest", cell.biome());
            assertTrue(cell.water());
            assertEquals(1234, cell.lastSeenTick());
            assertEquals(42, loaded.generation());
            assertEquals("oak hollow", loaded.sites().getFirst().name());
            assertEquals("path", loaded.roads().getFirst().kind());
        }
    }

    @ParameterizedTest
    // The smaller map fits the old file limit but exceeds the old payload limit.
    @ValueSource(ints = {2_300, TerrainGrid.MAX_CELLS})
    void reopensTheTerrainCollectedAcrossALargeMap(int cells) {
        TerrainGrid travelled = travelledMap(cells);
        travelled.setGeneration(42);
        for (int i = 0; i < TerrainGrid.MAX_SITES; i++) {
            travelled.addSite(new TerrainSite("minecraft:overworld", 1000 + i, -1200, "village", "oak hollow", 1234));
        }
        for (int i = 0; i < TerrainGrid.MAX_ROADS; i++) {
            travelled.addRoad(new TerrainRoad("minecraft:overworld", 1000 + i, -1200, 1001 + i, -1200, "path", 1235));
        }
        try (var writer = new OwnerStoreWriter();
                var store = new TerrainStore(dir, writer)) {
            store.save(OWNER, travelled);
        }
        assertTrue(Files.isRegularFile(dir.resolve(OWNER + ".json")), "the map was saved");
        try (var writer = new OwnerStoreWriter();
                var reopened = new TerrainStore(dir, writer)) {
            TerrainGrid loaded = reopened.grid(OWNER);
            assertEquals(cells, loaded.size());
            assertEquals(travelled.cells(), loaded.cells());
            assertEquals(travelled.sites(), loaded.sites());
            assertEquals(travelled.roads(), loaded.roads());
            assertEquals(travelled.generation(), loaded.generation());
        }
    }

    @Test
    void anOversizedRecordIsRejectedAndNeverOverwritten() throws Exception {
        Path path = dir.resolve(OWNER + ".json");
        TerrainGrid saved = new TerrainGrid();
        saved.setGeneration(42);
        try (var writer = new OwnerStoreWriter();
                var store = new TerrainStore(dir, writer)) {
            store.save(OWNER, saved);
        }
        byte[] valid = Files.readAllBytes(path);
        byte[] oversized = Arrays.copyOf(valid, 8 * 1024 * 1024 + 1);
        // JSON whitespace crosses the file limit without changing the valid terrain payload.
        Arrays.fill(oversized, valid.length, oversized.length, (byte) ' ');
        Files.write(path, oversized);

        TerrainGrid replacement = new TerrainGrid();
        replacement.setGeneration(43);
        try (var writer = new OwnerStoreWriter();
                var store = new TerrainStore(dir, writer)) {
            assertEquals(0, store.grid(OWNER).generation());
            assertEquals(StoreReadOnlyReason.OVERSIZED, store.status(OWNER).readOnlyReason());
            store.save(OWNER, replacement);
            store.flushAll();
        }
        assertArrayEquals(oversized, Files.readAllBytes(path));
    }

    @Test
    void aLargeRecordWithAnInvalidCellRemainsReadOnly() throws Exception {
        TerrainGrid travelled = travelledMap(2_300);
        String payload = TerrainMapSave.encode(travelled).replace("\"surfaceY\":71", "\"surfaceY\":400");
        JsonObject envelope = new JsonObject();
        envelope.addProperty("formatVersion", TerrainStore.FORMAT_VERSION);
        envelope.addProperty("revision", 1);
        envelope.addProperty("payload", payload);
        Path file = dir.resolve(OWNER + ".json");
        String corrupt = envelope.toString();
        Files.writeString(file, corrupt);

        try (var writer = new OwnerStoreWriter();
                var store = new TerrainStore(dir, writer)) {
            assertTrue(store.grid(OWNER).cells().isEmpty());
            assertEquals(StoreReadOnlyReason.CORRUPT, store.status(OWNER).readOnlyReason());
            store.save(OWNER, travelled);
        }
        assertEquals(corrupt, Files.readString(file));
    }

    private static TerrainGrid travelledMap(int cells) {
        TerrainGrid travelled = new TerrainGrid();
        for (int i = 0; i < cells; i++) {
            travelled.observe(new TerrainCell(
                    new TerrainCell.CellKey("minecraft:overworld", 1000 + i, -1200),
                    "minecraft:old_growth_birch_forest",
                    71,
                    false,
                    "",
                    24_000L + i));
        }
        return travelled;
    }

    @Test
    void aNewerRecordIsLeftUnread() throws Exception {
        Files.writeString(dir.resolve(OWNER + ".json"), "{\"formatVersion\":3,\"revision\":1,\"payload\":null}");
        try (var writer = new OwnerStoreWriter();
                var store = new TerrainStore(dir, writer)) {
            assertTrue(store.grid(OWNER).cells().isEmpty());
        }
    }
}
