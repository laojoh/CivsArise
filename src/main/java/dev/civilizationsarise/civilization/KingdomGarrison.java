package dev.civilizationsarise.civilization;

import dev.civilizationsarise.entity.BasicNpc;
import dev.civilizationsarise.entity.ModEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Fills a freshly built kingdom with its population of ordinary soldiers.
 *
 * A few guard each gate, a quarter garrison the castle (spread over every floor, from the courtyard up to the
 * top of the keep), and the rest live in town along the roads. Every soldier gets a post it stays near and
 * returns to after a fight. Soldiers only act while their chunks are loaded, so a kingdom costs nothing
 * while no player is nearby, and those killed in a raid stay dead.
 */
final class KingdomGarrison {
    private static final int GUARDS_PER_GATE = 2;
    private static final double CASTLE_SHARE = 0.25;
    private static final int GATE_POST_RADIUS = 4;
    private static final int CASTLE_POST_RADIUS = 6;
    private static final int TOWN_POST_RADIUS = 24;
    /**
     * Standing heights of the castle's floors above its base, found by reading t7castlev1: courtyard,
     * main hall, two upper floors and the two floors at the top of the keep. Each floor gets this share of
     * the castle garrison, so the keep is still defended even though its floors are small.
     */
    private static final int[] CASTLE_FLOORS = {1, 12, 28, 41, 71, 79};
    private static final double[] CASTLE_FLOOR_SHARE = {0.30, 0.25, 0.20, 0.15, 0.05, 0.05};

    private KingdomGarrison() {}

    /** Equipment tier (1-4), emerald enchantment level (0-4) and totem for one soldier. */
    record Kit(int equipment, int enchantment, boolean totem) {}

    /** The soldier mix for each civilization tier, from the design doc. */
    static Kit kitFor(CivilizationTier tier, RandomSource random) {
        return switch (tier) {
            case I -> new Kit(1, 0, false);
            case II -> new Kit(random.nextBoolean() ? 1 : 2, random.nextBoolean() ? 1 : 0, false);
            case III -> new Kit(2, 0, false);
            case IV -> new Kit(random.nextBoolean() ? 2 : 3, 2 + random.nextInt(2), false);
            case V -> new Kit(3, 2 + random.nextInt(2), false);
            case VI -> new Kit(random.nextBoolean() ? 3 : 4, 2 + random.nextInt(3), false);
            case VII -> new Kit(4, 3 + random.nextInt(2), random.nextBoolean());
        };
    }

    /**
     * Spawns {@code population} soldiers and returns how many were placed.
     *
     * @param gateSpots one road position just inside each gate
     * @param roadSpots the centres of all road tiles
     * @param castle    the castle's placed bounding box; its minY is the castle's base
     */
    static int spawn(ServerLevel level, CivilizationTier tier, int population, List<BlockPos> gateSpots,
                     List<BlockPos> roadSpots, BoundingBox castle, RandomSource random) {
        int spawned = 0;

        int gateGuards = Math.min(population, gateSpots.size() * GUARDS_PER_GATE);
        for (int i = 0; i < gateGuards; i++) {
            BlockPos spot = jitter(level, gateSpots.get(i % gateSpots.size()), 1, random);
            if (spawnSoldier(level, tier, spot, GATE_POST_RADIUS, random)) spawned++;
        }

        int castleCount = (int) Math.round((population - gateGuards) * CASTLE_SHARE);
        int placedInCastle = 0;
        for (int floor = 0; floor < CASTLE_FLOORS.length && placedInCastle < castleCount; floor++) {
            int wanted = floor == CASTLE_FLOORS.length - 1 ? castleCount - placedInCastle
                    : (int) Math.round(castleCount * CASTLE_FLOOR_SHARE[floor]);
            List<BlockPos> spots = standingSpots(level, castle, castle.minY() + CASTLE_FLOORS[floor]);
            Collections.shuffle(spots, new java.util.Random(random.nextLong()));
            for (int i = 0; i < wanted && i < spots.size(); i++) {
                placedInCastle++;
                if (spawnSoldier(level, tier, spots.get(i), CASTLE_POST_RADIUS, random)) spawned++;
            }
        }

        // Everyone else, including any castle places that could not be found, lives in town.
        int townCount = population - gateGuards - placedInCastle;
        for (int i = 0; i < townCount && !roadSpots.isEmpty(); i++) {
            BlockPos spot = jitter(level, roadSpots.get(random.nextInt(roadSpots.size())), 2, random);
            if (spawnSoldier(level, tier, spot, TOWN_POST_RADIUS, random)) spawned++;
        }
        return spawned;
    }

    private static boolean spawnSoldier(ServerLevel level, CivilizationTier tier, BlockPos spot, int postRadius,
                                        RandomSource random) {
        BasicNpc soldier = ModEntities.BASIC_NPC.get().create(level);
        if (soldier == null) return false;
        Kit kit = kitFor(tier, random);
        soldier.moveTo(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5, random.nextFloat() * 360.0F, 0.0F);
        // Kingdom soldiers share the hostile faction: they attack players and player-owned NPCs on sight.
        soldier.setOpposing(true);
        soldier.setTierForCommand(kit.equipment());
        soldier.setEnchantmentForCommand(kit.enchantment());
        if (kit.totem()) soldier.giveTotem();
        soldier.setHome(spot, postRadius);
        return level.addFreshEntity(soldier);
    }

    /** A random standing spot near a road position, on top of whatever is there. */
    private static BlockPos jitter(ServerLevel level, BlockPos center, int spread, RandomSource random) {
        int x = center.getX() + random.nextInt(spread * 2 + 1) - spread;
        int z = center.getZ() + random.nextInt(spread * 2 + 1) - spread;
        return new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
    }

    /** Every spot at height {@code y} inside the castle where a soldier can stand: solid floor, two clear blocks. */
    private static List<BlockPos> standingSpots(ServerLevel level, BoundingBox box, int y) {
        List<BlockPos> spots = new ArrayList<>();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = box.minX(); x <= box.maxX(); x++) {
            for (int z = box.minZ(); z <= box.maxZ(); z++) {
                pos.set(x, y - 1, z);
                BlockState floor = level.getBlockState(pos);
                if (!floor.isFaceSturdy(level, pos, Direction.UP)) continue;
                if (!isClear(level, pos.set(x, y, z)) || !isClear(level, pos.set(x, y + 1, z))) continue;
                spots.add(new BlockPos(x, y, z));
            }
        }
        return spots;
    }

    private static boolean isClear(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.getCollisionShape(level, pos).isEmpty() && state.getFluidState().isEmpty();
    }
}
