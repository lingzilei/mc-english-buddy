package dev.friendai.features.places;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.places.PlaceKind;
import dev.friendai.foundation.places.PlaceLimits;
import dev.friendai.foundation.places.PlaceSource;
import dev.friendai.foundation.places.PlaceValues;
import dev.friendai.foundation.spatial.Pos;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OwnerLandmarksTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final String NETHER = "minecraft:the_nether";
    private static final UUID OWNER = UUID.fromString("6a2f0e54-9c5b-4f4c-9b1e-2d7c7f6a1b3c");

    @Test
    void aFirstBedBecomesHomeAndANewBedMovesIt() {
        PlaceRegistry book = new PlaceRegistry(PlaceLimits.DEFAULTS);
        Place home = book.remember(
                OwnerLandmarks.home(book, OVERWORLD, new Pos(10, 64, 10), OWNER).orElseThrow(), 1);
        assertEquals("home", home.name());
        assertEquals(PlaceKind.HOUSE, home.kind());
        assertEquals(new Pos(10, 64, 10), home.anchor());

        Place moved = book.remember(
                OwnerLandmarks.home(book, OVERWORLD, new Pos(300, 70, -40), OWNER)
                        .orElseThrow(),
                2);
        assertEquals(home.id(), moved.id());
        assertEquals(new Pos(300, 70, -40), moved.anchor());
        assertEquals(1, book.all().size());
    }

    @Test
    void theSameBedAgainChangesNothing() {
        PlaceRegistry book = new PlaceRegistry(PlaceLimits.DEFAULTS);
        book.remember(
                OwnerLandmarks.home(book, OVERWORLD, new Pos(10, 64, 10), OWNER).orElseThrow(), 1);
        assertEquals(Optional.empty(), OwnerLandmarks.home(book, OVERWORLD, new Pos(10, 64, 10), OWNER));
    }

    @Test
    void movingAHomeTheOwnerDescribedKeepsTheirWords() {
        PlaceRegistry book = new PlaceRegistry(PlaceLimits.DEFAULTS);
        book.remember(
                new PlaceValues(
                        "home",
                        PlaceKind.HOUSE,
                        "cottage",
                        OVERWORLD,
                        new Pos(0, 64, 0),
                        20,
                        Set.of("base"),
                        PlaceSource.MANUAL,
                        OWNER,
                        "the one by the lake"),
                1);
        Place moved = book.remember(
                OwnerLandmarks.home(book, OVERWORLD, new Pos(50, 64, 50), OWNER).orElseThrow(), 2);
        assertEquals(new Pos(50, 64, 50), moved.anchor());
        assertEquals(20, moved.radius());
        assertEquals("cottage", moved.label());
        assertEquals("the one by the lake", moved.note());
        assertTrue(moved.aliases().contains("base"));
    }

    @Test
    void theSameVillageIsRememberedOnceAndAFarOneGetsTheNextName() {
        PlaceRegistry book = new PlaceRegistry(PlaceLimits.DEFAULTS);
        Place first = book.remember(
                OwnerLandmarks.village(book, OVERWORLD, new Pos(100, 64, 100), 40, 80, OWNER)
                        .orElseThrow(),
                1);
        assertEquals("village", first.name());
        assertEquals(PlaceKind.TRADE, first.kind());
        assertEquals(PlaceSource.STRUCTURE, first.source());

        // Another street of the same village has another centre, still well inside the radius.
        assertEquals(Optional.empty(), OwnerLandmarks.village(book, OVERWORLD, new Pos(160, 70, 140), 40, 80, OWNER));

        Place second = book.remember(
                OwnerLandmarks.village(book, OVERWORLD, new Pos(600, 64, 100), 40, 80, OWNER)
                        .orElseThrow(),
                2);
        assertEquals("village 2", second.name());
    }

    @Test
    void aTradingPlaceTheOwnerNamedCountsAsTheVillage() {
        PlaceRegistry book = new PlaceRegistry(PlaceLimits.DEFAULTS);
        book.remember(
                new PlaceValues(
                        "market",
                        PlaceKind.TRADE,
                        "",
                        OVERWORLD,
                        new Pos(20, 64, 20),
                        16,
                        Set.of(),
                        PlaceSource.MANUAL,
                        OWNER,
                        ""),
                1);
        assertEquals(Optional.empty(), OwnerLandmarks.village(book, OVERWORLD, new Pos(60, 64, 20), 40, 80, OWNER));
        assertTrue(OwnerLandmarks.village(book, NETHER, new Pos(60, 64, 20), 40, 80, OWNER)
                .isPresent());
    }

    @Test
    void aVillageReachesNoFurtherThanAPlaceMay() {
        PlaceRegistry book = new PlaceRegistry(PlaceLimits.DEFAULTS);
        PlaceValues village = OwnerLandmarks.village(book, OVERWORLD, new Pos(0, 64, 0), 300, 80, OWNER)
                .orElseThrow();
        assertEquals(Place.RADIUS_MAX, village.radius());
    }

    @Test
    void theNoticesStateTheFactWithoutCoordinates() {
        String home = OwnerLandmarks.homeNotice("Dots", "home", false);
        String moved = OwnerLandmarks.homeNotice("Dots", "home", true);
        String village = OwnerLandmarks.villageNotice("Dots", "village 2");
        assertTrue(home.contains("'home'") && home.contains("Dots"), home);
        assertTrue(moved.contains("new bed"), moved);
        assertTrue(village.contains("'village 2'"), village);
        assertFalse((home + moved + village).matches(".*\\d{2,}.*"), "no coordinates");
    }
}
