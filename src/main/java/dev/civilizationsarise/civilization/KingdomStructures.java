package dev.civilizationsarise.civilization;

import dev.civilizationsarise.CivilizationsArise;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Everything that differs between civilization tiers: which structures in
 * data/civilizationsarise/structure/t[n] a kingdom is built from, how many people live there and how
 * big its town is. To add or change a tier's buildings, edit its entry here; {@link KingdomLayout}
 * and {@link KingdomGenerator} contain nothing tier-specific.
 *
 * <p>Conventions for stone walls: walls and gates are 7 wide (x) by 5 long (z) with the town on their west
 * side, and corners are 7x7 north-west corners. See {@link Walls} for palisades.
 *
 * @param baseSize  town width, in ten-block steps, at the smallest population
 * @param sunken    true when floors replace the grass layer instead of sitting on top of it; walls never do
 * @param castle    the castle, or the town center of a tier too small for one
 * @param landmarks buildings that appear once per kingdom, close to the hub
 * @param walls     null for an open village without walls or gates
 * @param road      the 5x5 road structure, or null to pave with {@code paving}
 * @param paving    blocks mixed at random for roads; repeat one to make it more common
 * @param castleFloors the castle's floors, used to spread its garrison
 */
public record KingdomStructures(CivilizationTier tier, int minPopulation, int maxPopulation, int baseSize,
                                boolean sunken, Building castle, List<Building> houses,
                                List<Building> landmarks, Optional<ResourceLocation> farm,
                                Optional<Building> stand, Optional<ResourceLocation> garden,
                                List<ResourceLocation> trees, List<ResourceLocation> planters,
                                Walls walls, ResourceLocation road, List<Block> paving,
                                List<CastleFloor> castleFloors) {

    /**
     * A structure with an entrance. The door side (a {@link KingdomLayout} side) is before rotation.
     * {@code onGround} buildings have no ground layer of their own, so they stand on the grass even in a
     * sunken tier.
     */
    public record Building(ResourceLocation id, int doorSide, boolean onGround) {}
    /**
     * A palisade is one block thick and has no walkway, so no archers: walls are 2 wide (x) by 5 long (z) with
     * their logs on the east, the gate is 6 long (x) by 1, and the corner is a 5x5 south-west corner.
     */
    public record Walls(ResourceLocation wall, ResourceLocation gate, ResourceLocation corner, boolean palisade) {}
    /** Standing height above the castle's base, and the share of the castle garrison posted there. */
    public record CastleFloor(int height, double share) {}

    private static final int NORTH = KingdomLayout.NORTH, EAST = KingdomLayout.EAST,
            SOUTH = KingdomLayout.SOUTH, WEST = KingdomLayout.WEST;

    private static final Map<CivilizationTier, KingdomStructures> BY_TIER = new EnumMap<>(CivilizationTier.class);

    static {
        new Builder(CivilizationTier.I, 40, 50, 10).sunken().castle("centerv1", WEST)
                .house("housev1", WEST).houseOnGround("housev2", NORTH)
                .houseOnGround("housev3", WEST).houseOnGround("housev4", WEST)
                // One big shared field. It goes in before the houses, or there is rarely room left for it.
                .landmark("farm2", SOUTH).landmark("pond", SOUTH).landmark("pond", SOUTH)
                .palisade()
                .paving(Blocks.DIRT_PATH, Blocks.DIRT_PATH, Blocks.COARSE_DIRT)
                .floor(1, 1.0)
                .register();
        new Builder(CivilizationTier.II, 50, 80, 12).sunken()
                .house("housev1", SOUTH).house("housev2", SOUTH)
                .farm().stand(SOUTH)
                .paving(Blocks.DIRT_PATH)
                .floor(1, 0.7).floor(7, 0.3)
                .register();
        new Builder(CivilizationTier.III, 80, 100, 16)
                .house("housev1", SOUTH).house("housev2", WEST).landmark("church", SOUTH)
                .farm().garden().planters("planter1", "planter2").walls()
                .paving(Blocks.COBBLED_DEEPSLATE, Blocks.COBBLED_DEEPSLATE, Blocks.POLISHED_DEEPSLATE, Blocks.DEEPSLATE_BRICKS)
                .floor(1, 0.5).floor(10, 0.3).floor(18, 0.2)
                .register();
        new Builder(CivilizationTier.IV, 110, 130, 18)
                .house("housev1", WEST).house("housev2", NORTH).house("shack", NORTH).landmark("fountain", SOUTH)
                .farm().planters("planter1", "planter2").walls()
                .paving(Blocks.POLISHED_DIORITE, Blocks.POLISHED_DIORITE, Blocks.DIORITE)
                .floor(1, 0.4).floor(10, 0.35).floor(24, 0.25)
                .register();
        new Builder(CivilizationTier.V, 120, 150, 25)
                .house("housev1", SOUTH)
                .trees("tree1", "tree2").planters("planter1", "planter2", "planter3", "planter4").walls()
                .paving(Blocks.COBBLESTONE, Blocks.COBBLESTONE, Blocks.STONE_BRICKS)
                .floor(1, 0.45).floor(14, 0.3).floor(27, 0.25)
                .register();
        new Builder(CivilizationTier.VI, 130, 160, 24)
                .house("housev1", SOUTH).house("housev2", SOUTH)
                .garden().trees("treev1", "treev2")
                .planters("lilacplanter", "peonyplanter", "pitcherplanter", "roseplanter", "sunflowerplanter")
                .walls().roadStructure()
                .floor(1, 0.4).floor(9, 0.35).floor(28, 0.25)
                .register();
        // Courtyard, main hall, two upper floors and the two floors at the top of the keep.
        new Builder(CivilizationTier.VII, 150, 180, 24)
                .house("housev1", SOUTH).house("housev2", EAST)
                .garden().trees("tree1", "tree2")
                .planters("lilacplanter", "peonyplanter", "pitcherplanter", "roseplanter", "sunflowerplanter")
                .walls().roadStructure()
                .floor(1, 0.30).floor(12, 0.25).floor(28, 0.20).floor(41, 0.15).floor(71, 0.05).floor(79, 0.05)
                .register();
    }

    /** This tier's structures, or empty if it has none yet. */
    public static Optional<KingdomStructures> forTier(CivilizationTier tier) {
        return Optional.ofNullable(BY_TIER.get(tier));
    }

    public static List<KingdomStructures> all() {
        return List.copyOf(BY_TIER.values());
    }

    /** How far below the first block above ground this tier's structures start. */
    public int depth() {
        return sunken ? 1 : 0;
    }

    private static final class Builder {
        private final CivilizationTier tier;
        private final int min, max, baseSize;
        private boolean sunken;
        private final List<Building> houses = new java.util.ArrayList<>();
        private final List<Building> landmarks = new java.util.ArrayList<>();
        private final List<CastleFloor> floors = new java.util.ArrayList<>();
        private ResourceLocation farm, garden, road;
        private Building castle;
        private Building stand;
        private List<ResourceLocation> trees = List.of(), planters = List.of();
        private List<Block> paving = List.of();
        private Walls walls;

        Builder(CivilizationTier tier, int min, int max, int baseSize) {
            this.tier = tier;
            this.min = min;
            this.max = max;
            this.baseSize = baseSize;
            castle("castlev1", SOUTH);
        }

        /** Structures are named t[n]/t[n][name]. */
        private ResourceLocation id(String name) {
            String prefix = "t" + tier.level();
            return ResourceLocation.fromNamespaceAndPath(CivilizationsArise.MOD_ID, prefix + "/" + prefix + name);
        }

        private List<ResourceLocation> ids(String... names) { return Arrays.stream(names).map(this::id).toList(); }

        Builder sunken() { sunken = true; return this; }
        Builder castle(String name, int doorSide) { castle = new Building(id(name), doorSide, false); return this; }
        Builder house(String name, int doorSide) { houses.add(new Building(id(name), doorSide, false)); return this; }
        Builder houseOnGround(String name, int doorSide) { houses.add(new Building(id(name), doorSide, true)); return this; }
        Builder landmark(String name, int doorSide) { landmarks.add(new Building(id(name), doorSide, false)); return this; }
        Builder farm() { farm = id("farm"); return this; }
        Builder stand(int openSide) { stand = new Building(id("stand"), openSide, true); return this; }
        Builder garden() { garden = id("garden"); return this; }
        Builder trees(String... names) { trees = ids(names); return this; }
        Builder planters(String... names) { planters = ids(names); return this; }
        Builder walls() { walls = walls(false); return this; }
        Builder palisade() { walls = walls(true); return this; }
        private Walls walls(boolean palisade) { return new Walls(id("wall"), id("wallgate"), id("wallcorner"), palisade); }
        Builder roadStructure() { road = id("road"); return this; }
        Builder paving(Block... blocks) { paving = List.of(blocks); return this; }
        Builder floor(int height, double share) { floors.add(new CastleFloor(height, share)); return this; }

        void register() {
            BY_TIER.put(tier, new KingdomStructures(tier, min, max, baseSize, sunken, castle,
                    List.copyOf(houses), List.copyOf(landmarks), Optional.ofNullable(farm), Optional.ofNullable(stand),
                    Optional.ofNullable(garden), trees, planters, walls, road, paving, List.copyOf(floors)));
        }
    }
}
