package dev.friendai.features.places;

import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.places.PlaceKind;
import dev.friendai.foundation.places.PlaceSource;
import dev.friendai.foundation.places.PlaceValues;
import dev.friendai.foundation.spatial.Pos;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The two places the companion remembers for its owner without being asked: "home", where the owner's bed sets
 * their respawn point, and each village the owner walks into ("village", "village 2", …). A decision is pure: it
 * reads the book and returns the values to store, or nothing when the book already knows the place, so the caller
 * applies it through the same {@code remember} as the {@code remember_place} tool.
 */
public final class OwnerLandmarks {

    public static final String HOME = "home";
    public static final String VILLAGE = "village";

    /** The same reach the {@code remember_place} tool gives a place it is not told the size of. */
    static final int HOME_RADIUS = 8;

    private OwnerLandmarks() {}

    /**
     * What the server allows. Each switch already includes {@code places.enabled}; {@code sameVillageRadius} is
     * {@code places.villageRadius}.
     */
    public record Settings(boolean home, boolean villages, int sameVillageRadius) {}

    /**
     * Home at {@code bed}: a new place when the book has no "home" in {@code dimension}, the same place moved when it
     * has one elsewhere (keeping its name, kind, size and note), and nothing when home already is this bed.
     */
    public static Optional<PlaceValues> home(PlaceRegistry book, String dimension, Pos bed, UUID owner) {
        Objects.requireNonNull(book, "book");
        Objects.requireNonNull(bed, "bed");
        Optional<Place> known = book.find(HOME, dimension);
        if (known.isEmpty()) {
            return Optional.of(new PlaceValues(
                    HOME, PlaceKind.HOUSE, "", dimension, bed, HOME_RADIUS, Set.of(), PlaceSource.MANUAL, owner, ""));
        }
        Place home = known.get();
        if (home.anchor().equals(bed)) {
            return Optional.empty();
        }
        return Optional.of(new PlaceValues(
                home.name(),
                home.kind(),
                home.label(),
                home.dimension(),
                bed,
                home.radius(),
                Set.of(),
                home.source(),
                home.author(),
                home.note(),
                home.below(),
                home.above()));
    }

    /**
     * A new village place for the village whose centre is {@code centre}, or nothing when a village (a trading place)
     * the book already knows in {@code dimension} has its anchor closer than {@code sameVillageRadius} blocks across
     * the ground. {@code radius} is how far the village reaches from its centre, capped to what a place may cover.
     * Throws {@link IllegalArgumentException} when every "village N" name is taken.
     */
    public static Optional<PlaceValues> village(
            PlaceRegistry book, String dimension, Pos centre, int radius, int sameVillageRadius, UUID owner) {
        Objects.requireNonNull(book, "book");
        Objects.requireNonNull(centre, "centre");
        long reach = (long) sameVillageRadius * sameVillageRadius;
        for (Place place : book.all()) {
            if (place.kind() == PlaceKind.TRADE
                    && place.dimension().equals(dimension)
                    && groundDistanceSquared(place.anchor(), centre) < reach) {
                return Optional.empty();
            }
        }
        String name = PlaceNamer.firstFree(book, dimension, VILLAGE);
        return Optional.of(new PlaceValues(
                name,
                PlaceKind.TRADE,
                VILLAGE,
                dimension,
                centre,
                Math.clamp(radius, 1, Place.RADIUS_MAX),
                Set.of(),
                PlaceSource.STRUCTURE,
                owner,
                ""));
    }

    /** The fact the companion tells its owner about a home it just remembered or moved; the model words it. */
    public static String homeNotice(String ownerName, String placeName, boolean moved) {
        return moved
                ? "You (the companion) moved the place '" + placeName + "' to " + ownerName
                        + "'s new bed, where they now wake up after dying"
                : "You (the companion) remembered " + ownerName + "'s bed as the place '" + placeName
                        + "', where they wake up after dying";
    }

    /** The fact the companion tells its owner about a village they just walked into for the first time. */
    public static String villageNotice(String ownerName, String placeName) {
        return "You (the companion) remembered the village " + ownerName + " just walked into as the place '"
                + placeName + "'";
    }

    private static long groundDistanceSquared(Pos first, Pos second) {
        long dx = (long) first.x() - second.x();
        long dz = (long) first.z() - second.z();
        return dx * dx + dz * dz;
    }
}
