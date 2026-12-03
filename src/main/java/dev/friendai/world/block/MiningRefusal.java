package dev.friendai.world.block;

import dev.friendai.foundation.mining.DropRisk;
import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.places.PlaceKind;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.task.TaskContext;
import dev.friendai.task.autonomy.PlaceGuard;
import dev.friendai.world.movement.LevelCellView;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * Why the companion may not break a block. A single typed cause instead of one "protected": the task summary,
 * the debug target and the recovery advice all render the same sentence, so the model learns which rule refused
 * it and what it can do instead.
 *
 * <p>{@link #check} is the only classifier. {@link BreakAction} and {@link BlockBreaker} carry its result; every
 * caller that used to print "is protected" prints {@link #describe()} and {@link #remedy()} instead.
 */
public sealed interface MiningRefusal {
    /** The block that was refused. */
    BlockPos pos();

    /** What refused it, in one model-facing sentence. */
    String describe();

    /** What the companion can do instead; never empty. */
    String remedy();

    /** A short label for lists and debug lines, where a whole sentence does not fit. */
    default String cause() {
        return switch (this) {
            case ServerProtected p -> "server protection";
            case PlaceProtected p -> "inside " + p.name();
            case OwnSupport p -> p.safeDrop() ? "under your feet" : "unsafe drop under your feet";
            case LavaBelow l -> "lava below";
            case Blacklisted p -> "break list";
            case Unbreakable p -> "unbreakable";
            case OutOfReach p -> "out of reach";
            case DropUnprotected p -> "no landing for the drop";
            case WrongTool p -> "no tool that harvests it";
        };
    }

    /**
     * The refusal for {@code pos}, or null when the companion may break it.
     *
     * @param allowSupport whether the caller deliberately asked to break the block under the companion; an unsafe
     *     drop is still refused
     */
    static @Nullable MiningRefusal check(TaskContext c, BlockPos pos, boolean allowSupport) {
        var companion = c.companion();
        var level = c.level();
        if (!companion.hands().canInteract(pos)) {
            return new ServerProtected(pos);
        }
        if (SupportSafety.occupies(companion, pos)) {
            boolean safe = SupportSafety.safeDrop(level, pos);
            if (!allowSupport || !safe) {
                return new OwnSupport(pos, safe);
            }
        }
        if (!allowSupport && level.getBlockState(pos.below()).getFluidState().is(net.minecraft.tags.FluidTags.LAVA)) {
            return new LavaBelow(pos);
        }
        BlockState state = level.getBlockState(pos);
        String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        boolean creative = companion.creativeMode();
        if (creative && c.breakList().matches(blockId, LevelCellView.tagsOf(state))) {
            return new Blacklisted(pos, blockId);
        }
        if (!creative && state.getDestroySpeed(level, pos) < 0) {
            return new Unbreakable(pos, blockId);
        }
        // Breaking a valuable block without a tool that harvests it destroys what it holds: "mine that diamond" with
        // only a wooden pickaxe broke the ore and the diamond was gone. Stone, dirt and logs are never valuable here.
        if (!creative
                && state.requiresCorrectToolForDrops()
                && c.valuableBlocks().matches(blockId, LevelCellView.tagsOf(state))
                && MiningToolView.currentToolFor(companion, state).isEmpty()) {
            return new WrongTool(pos, blockId);
        }
        Place place = PlaceGuard.protecting(c, pos);
        if (place != null) {
            return new PlaceProtected(
                    pos,
                    place.name(),
                    place.kind(),
                    place.radius(),
                    place.anchor().x(),
                    place.anchor().z());
        }
        return null;
    }

    /** The server's own protection: spawn protection and world rules say no. */
    record ServerProtected(BlockPos pos) implements MiningRefusal {
        @Override
        public String describe() {
            return coords(pos) + " is protected by the server (spawn protection or a world rule)";
        }

        @Override
        public String remedy() {
            return "mine outside the server's protected area";
        }
    }

    /** A place the owner cares about; the sentence names it, and the remedy says which way the edge is. */
    record PlaceProtected(BlockPos pos, String name, PlaceKind kind, int radius, int anchorX, int anchorZ)
            implements MiningRefusal {
        @Override
        public String describe() {
            return coords(pos) + " is inside the " + kind.name().toLowerCase(Locale.ROOT) + " place \"" + name
                    + "\" (r=" + radius + ")";
        }

        @Override
        public String remedy() {
            int dx = pos.getX() - anchorX;
            int dz = pos.getZ() - anchorZ;
            int fromAnchor = Math.max(Math.abs(dx), Math.abs(dz));
            int outside = Math.max(1, radius + 1 - fromAnchor);
            String direction;
            if (Math.abs(dx) >= Math.abs(dz)) {
                direction = dx >= 0 ? "east" : "west";
            } else {
                direction = dz >= 0 ? "south" : "north";
            }
            return "mine outside " + name + ": " + outside + " blocks " + direction;
        }
    }

    /** The block the companion stands on: breaking it drops the companion as well. */
    record OwnSupport(BlockPos pos, boolean safeDrop) implements MiningRefusal {
        @Override
        public String describe() {
            return coords(pos) + " is the block you are standing on"
                    + (safeDrop ? "" : " and the drop below is not safe (lava or a long fall)");
        }

        @Override
        public String remedy() {
            return safeDrop
                    ? "break it and drop one block, or mine a neighbouring block"
                    : "mine a neighbouring block instead";
        }
    }

    /** The block above lava: breaking it opens a hole into the lava. */
    record LavaBelow(BlockPos pos) implements MiningRefusal {
        @Override
        public String describe() {
            return coords(pos) + " has lava directly below it";
        }

        @Override
        public String remedy() {
            return "mine it from a side with solid ground below, or seal the lava first";
        }
    }

    /** The creative break list forbids this block. */
    record Blacklisted(BlockPos pos, String blockId) implements MiningRefusal {
        @Override
        public String describe() {
            return coords(pos) + " is on the break list (" + blockId + ")";
        }

        @Override
        public String remedy() {
            return "mine a block that is not on the break list";
        }
    }

    /** The block can never be broken by a survival companion. */
    record Unbreakable(BlockPos pos, String blockId) implements MiningRefusal {
        @Override
        public String describe() {
            return coords(pos) + " cannot be broken (" + blockId + ")";
        }

        @Override
        public String remedy() {
            return "choose another block";
        }
    }

    /** A valuable block whose drop no carried tool can harvest: breaking it now would destroy the drop. */
    record WrongTool(BlockPos pos, String blockId) implements MiningRefusal {
        @Override
        public String describe() {
            return coords(pos) + " (" + blockId + ") needs a better tool than you carry; breaking it now would destroy"
                    + " what it drops";
        }

        @Override
        public String remedy() {
            return "get a pickaxe of the right tier first (obtain_item plans the chain), then mine it";
        }
    }

    /** No route or no stance from which the block can be hit. */
    record OutOfReach(BlockPos pos, String why) implements MiningRefusal {
        @Override
        public String describe() {
            return "can't reach " + coords(pos) + (why == null || why.isBlank() ? "" : " (" + why + ")");
        }

        @Override
        public String remedy() {
            return "go closer or approach from another side";
        }
    }

    /**
     * The block is worth taking but its drop has nowhere to land and no catch block can be built there. Mining it
     * anyway burns the drop in lava, strands it in a ravine or drops it out of the world.
     */
    record DropUnprotected(BlockPos pos, Pos landing, DropRisk.Reason reason, String detail) implements MiningRefusal {
        @Override
        public String describe() {
            String where = landing == null
                    ? ""
                    : " and would fall from " + landing.x() + " " + landing.y() + " " + landing.z();
            String suffix = detail == null || detail.isBlank() ? "" : " (" + detail + ")";
            return switch (reason) {
                case DESTROYS_DROP -> coords(pos) + " would drop into lava or fire below" + where + suffix;
                case DEEP_BELOW -> coords(pos) + " would drop out of reach below" + where + suffix;
                case VOID_BELOW -> coords(pos) + " has the void below it" + suffix;
                case TOO_MANY_BLOCKS -> coords(pos) + " would need a platform wider than the configured limit" + suffix;
                case PROTECTED_CELL -> coords(pos) + " has nowhere safe to build a catch block" + where + suffix;
                case LANDS_BELOW, CATCHES_DROP -> coords(pos) + " would lose its drop" + where + suffix;
            };
        }

        @Override
        public String remedy() {
            return switch (reason) {
                case DESTROYS_DROP, DEEP_BELOW ->
                    "place a block under the ore first (mine it from a side that has ground below), then break it";
                case PROTECTED_CELL -> "ask the owner to allow building there, or mine it from another side";
                case VOID_BELOW -> "leave it: a drop over the void cannot be recovered";
                case TOO_MANY_BLOCKS -> "carry more blocks, or mine it from a side with ground below";
                case LANDS_BELOW, CATCHES_DROP -> "mine it from another side";
            };
        }
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }
}
