package dev.civilizationsarise.civilization;

import java.util.Random;

/** Estimates a location's civilization tier from its distance to world origin. */
public final class CivilizationTierCalculator {
    /** Provisional tuning value: each 5,000-block band advances one tier. */
    public static final double BLOCKS_PER_TIER = 5_000.0;
    public static final int MAX_TIER = 7;

    private CivilizationTierCalculator() {}

    public static CivilizationTier at(long worldSeed, int blockX, int blockZ) {
        double distance = distanceFromOrigin(blockX, blockZ);
        double progression = Math.min(distance / BLOCKS_PER_TIER, MAX_TIER - 1.0);

        int lowerLevel = (int) Math.floor(progression) + 1;
        if (lowerLevel >= MAX_TIER) {
            return CivilizationTier.fromLevel(MAX_TIER);
        }

        double chanceForNextTier = progression - Math.floor(progression);
        if (isInNextTier(worldSeed, blockX >> 4, blockZ >> 4, chanceForNextTier)) {
            lowerLevel++;
        }

        return CivilizationTier.fromLevel(lowerLevel);
    }

    public static double distanceFromOrigin(int blockX, int blockZ) {
        return Math.hypot((double) blockX, (double) blockZ);
    }

    private static boolean isInNextTier(long worldSeed, int chunkX, int chunkZ, double chance) {
        if (chance <= 0.0) {
            return false;
        }

        long locationSeed = worldSeed
                ^ (chunkX * 341_873_128_712L)
                ^ (chunkZ * 132_897_987_541L);
        return new Random(locationSeed).nextDouble() < chance;
    }
}
