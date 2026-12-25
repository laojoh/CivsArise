package dev.civilizationsarise.civilization;

import dev.civilizationsarise.CivilizationsArise;
import dev.civilizationsarise.entity.BasicNpc;
import dev.civilizationsarise.entity.ModEntities;
import dev.civilizationsarise.civilization.KingdomLayout.Cell;
import dev.civilizationsarise.civilization.KingdomLayout.Corner;
import dev.civilizationsarise.civilization.KingdomLayout.Filler;
import dev.civilizationsarise.civilization.KingdomLayout.HouseType;
import dev.civilizationsarise.civilization.KingdomLayout.Layout;
import dev.civilizationsarise.civilization.KingdomLayout.Placement;
import dev.civilizationsarise.civilization.KingdomLayout.Size;
import dev.civilizationsarise.civilization.KingdomLayout.Spec;
import dev.civilizationsarise.civilization.KingdomLayout.WallPiece;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.configurations.RandomPatchConfiguration;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Optional;
import java.util.Random;

/**
 * Builds a kingdom from the structures for its tier in data/civilizationsarise/structure.
 * {@link KingdomLayout} plans everything on a grid of five-block tiles; this class only turns that
 * plan into blocks.
 */
public final class KingdomGenerator {
    private static final int TILE = KingdomLayout.TILE;
    public static final int T6_MIN_POPULATION = 130;
    public static final int T6_MAX_POPULATION = 160;
    public static final int T7_MIN_POPULATION = 150;
    public static final int T7_MAX_POPULATION = 180;
    private static final int PLAN_ATTEMPTS = 16;
    /**
     * Both tiers use walls and gates 7 blocks thick (5 long) and 7 by 7 corners. Each wall
     * stands on its boundary tile and overhangs the tile's outer edge by the remaining 2 blocks.
     */
    private static final int WALL_THICKNESS = 7;
    private static final int WALL_OVERHANG = WALL_THICKNESS - TILE;

    private record Structures(int minPopulation, int maxPopulation, ResourceLocation castle,
                              List<ResourceLocation> houses, List<Integer> houseDoorSides,
                              ResourceLocation garden, List<ResourceLocation> trees,
                              List<ResourceLocation> planters, ResourceLocation wall,
                              ResourceLocation corner, ResourceLocation gate, ResourceLocation road) {}

    // Door sides describe the templates before rotation. T6 entrances are treated as south-facing.
    private static final Structures T6 = structures("t6", T6_MIN_POPULATION, T6_MAX_POPULATION,
            List.of("housev1", "housev2"), List.of(KingdomLayout.SOUTH, KingdomLayout.SOUTH),
            List.of("treev1", "treev2"));
    private static final Structures T7 = structures("t7", T7_MIN_POPULATION, T7_MAX_POPULATION,
            List.of("housev1", "housev2"), List.of(KingdomLayout.SOUTH, KingdomLayout.EAST),
            List.of("tree1", "tree2"));

    private KingdomGenerator() {}

    private static ResourceLocation structure(String tier, String name) {
        return ResourceLocation.fromNamespaceAndPath(CivilizationsArise.MOD_ID, tier + "/" + tier + name);
    }

    private static Structures structures(String tier, int min, int max, List<String> houses,
                                         List<Integer> doorSides, List<String> trees) {
        return new Structures(min, max, structure(tier, "castlev1"),
                houses.stream().map(name -> structure(tier, name)).toList(), doorSides,
                structure(tier, "garden"), trees.stream().map(name -> structure(tier, name)).toList(),
                List.of("lilacplanter", "peonyplanter", "pitcherplanter", "roseplanter", "sunflowerplanter")
                        .stream().map(name -> structure(tier, name)).toList(),
                structure(tier, "wall"), structure(tier, "wallcorner"),
                structure(tier, "wallgate"), structure(tier, "road"));
    }

    public record Result(int population, int houses, BlockPos center, int roadTiles, int wallGuards, int soldiers) {}

    public static Optional<Result> generate(ServerLevel level, BlockPos center, int population) {
        return generate(level, center, population, CivilizationTier.VII);
    }

    public static Optional<Result> generate(ServerLevel level, BlockPos center, int population, CivilizationTier tier) {
        Structures structures = switch (tier) {
            case VI -> T6;
            case VII -> T7;
            default -> null;
        };
        if (structures == null || population < structures.minPopulation() || population > structures.maxPopulation()) {
            return Optional.empty();
        }
        var manager = level.getStructureManager();
        Optional<StructureTemplate> castle = manager.get(structures.castle());
        Optional<StructureTemplate> wall = manager.get(structures.wall());
        Optional<StructureTemplate> corner = manager.get(structures.corner());
        Optional<StructureTemplate> gate = manager.get(structures.gate());
        Optional<StructureTemplate> road = manager.get(structures.road());
        List<StructureTemplate> houses = load(level, structures.houses());
        if (castle.isEmpty() || wall.isEmpty() || corner.isEmpty() || gate.isEmpty() || road.isEmpty()
                || houses.size() != structures.houses().size()) return Optional.empty();
        StructureTemplate garden = manager.get(structures.garden()).orElse(null);
        List<StructureTemplate> trees = load(level, structures.trees());
        List<StructureTemplate> planters = load(level, structures.planters());

        List<HouseType> houseTypes = new ArrayList<>();
        for (int i = 0; i < houses.size(); i++) {
            houseTypes.add(new HouseType(size(houses.get(i)), structures.houseDoorSides().get(i)));
        }
        // The castle's entrance is the middle of its south side.
        Spec spec = new Spec(structures.minPopulation(), structures.maxPopulation(), size(castle.get()), KingdomLayout.SOUTH, houseTypes,
                trees.stream().map(KingdomGenerator::size).toList(), garden == null ? null : size(garden),
                planters.stream().map(KingdomGenerator::size).toList());

        RandomSource random = RandomSource.create(level.getSeed() ^ center.asLong() ^ level.random.nextLong());
        Layout layout = KingdomLayout.planBest(spec, population, new Random(random.nextLong()), PLAN_ATTEMPTS);
        if (layout == null) return Optional.empty();
        int grid = layout.grid();

        TerrainLevel terrain = chooseTerrainLevel(level, center, layout.footprint(), grid);
        BlockPos origin = new BlockPos(center.getX(), terrain.y, center.getZ());
        // Walls overhang the footprint by two blocks, so level one extra tile all around it.
        flatten(level, origin, dilate(layout.footprint(), grid), grid, terrain.surface);

        for (Cell roadCell : layout.roads()) {
            placeTile(level, road.get(), tileWorld(origin, grid, roadCell), Rotation.NONE, random);
        }
        for (WallPiece piece : layout.walls()) {
            placeTile(level, piece.gate() ? gate.get() : wall.get(), wallPosition(origin, grid, piece),
                    wallRotation(piece), random);
        }
        place(level, castle.get(), castleOrigin(origin, tier), grid, layout.castle(), random);
        for (Placement house : layout.houses()) place(level, houses.get(house.variant()), origin, grid, house, random);
        for (Filler filler : layout.fillers()) {
            StructureTemplate template = switch (filler.kind()) {
                case TREE -> trees.get(filler.placement().variant());
                case GARDEN -> garden;
                case PLANTER -> planters.get(filler.placement().variant());
            };
            place(level, template, origin, grid, filler.placement(), random);
        }
        decorateGrass(level, origin, layout.interior(), grid);
        // Corners go last, onto a cleared volume, so they replace the overlapping wall ends cleanly.
        for (Corner cornerPiece : layout.corners()) {
            BlockPos target = cornerPosition(origin, grid, cornerPiece);
            Rotation rotation = cornerRotation(cornerPiece);
            clearTemplateVolume(level, corner.get(), target, rotation);
            placeTile(level, corner.get(), target, rotation, random);
        }
        int wallGuards = 0;
        int soldiers = 0;
        if (tier == CivilizationTier.VII) {
            wallGuards = spawnWallGuards(level, origin, grid, layout.footprint(), layout.walls(), wall.get());
            soldiers = spawnSoldiers(level, origin, grid, layout, castle.get(), population, random);
        }
        return Optional.of(new Result(population, layout.houses().size(), origin, layout.roads().size(),
                wallGuards, soldiers));
    }

    /** Hands the layout's gates, roads and castle position to {@link KingdomGarrison} to place the population. */
    private static int spawnSoldiers(ServerLevel level, BlockPos origin, int grid, Layout layout,
                                     StructureTemplate castle, int population, RandomSource random) {
        CivilizationTier tier = CivilizationTierCalculator.at(level.getSeed(), origin.getX(), origin.getZ());
        Set<Cell> gateCells = new HashSet<>();
        List<BlockPos> gateSpots = new ArrayList<>();
        for (KingdomLayout.Gate gate : layout.gates()) {
            gateCells.add(gate.cell());
            gateSpots.add(tileCenter(origin, grid, gate.inside()));
        }
        // Gate tiles are wall pieces, not street, so nobody is placed on top of them.
        List<BlockPos> roadSpots = new ArrayList<>();
        for (Cell road : layout.roads()) {
            if (!gateCells.contains(road)) roadSpots.add(tileCenter(origin, grid, road));
        }
        Rotation rotation = Rotation.values()[layout.castle().rotation()];
        BlockPos castleTarget = tileWorld(origin, grid, layout.castle().cell());
        BoundingBox castleBox = castle.getBoundingBox(new StructurePlaceSettings().setRotation(rotation),
                castle.getZeroPositionWithTransform(castleTarget, Mirror.NONE, rotation));
        return KingdomGarrison.spawn(level, tier, population, gateSpots, roadSpots, castleBox, random);
    }

    private static BlockPos tileCenter(BlockPos origin, int grid, Cell cell) {
        return tileWorld(origin, grid, cell).offset(TILE / 2, 0, TILE / 2);
    }

    /** Spawns one archer on each straight wall segment, leaving gates and corner overlaps clear. */
    private static int spawnWallGuards(ServerLevel level, BlockPos origin, int grid, boolean[][] footprint,
                                       List<WallPiece> walls, StructureTemplate wallTemplate) {
        int spawned = 0;
        for (WallPiece piece : walls) {
            if (piece.gate() || !hasStraightWallRun(footprint, piece)) continue;

            Rotation rotation = wallRotation(piece);
            BlockPos target = wallPosition(origin, grid, piece);
            BlockPos templateOrigin = wallTemplate.getZeroPositionWithTransform(target, Mirror.NONE, rotation);
            Vec3i size = wallTemplate.getSize();
            boolean quarterTurn = rotation == Rotation.CLOCKWISE_90
                    || rotation == Rotation.COUNTERCLOCKWISE_90;
            int width = quarterTurn ? size.getZ() : size.getX();
            int depth = quarterTurn ? size.getX() : size.getZ();

            BasicNpc guard = ModEntities.BASIC_NPC.get().create(level);
            if (guard == null) continue;
            guard.setWallGuard(true);
            // Same hostile faction as the kingdom's soldiers, so the two never fight each other.
            guard.setOpposing(true);
            guard.setTierForCommand(4);
            guard.setPersistenceRequired();
            guard.moveTo(templateOrigin.getX() + width / 2.0, templateOrigin.getY() + size.getY(),
                    templateOrigin.getZ() + depth / 2.0, wallFacingYaw(piece.side()), 0.0F);
            if (level.addFreshEntity(guard)) spawned++;
        }
        return spawned;
    }

    /** Keeps defenders away from corners where the separate corner template covers the wall ends. */
    private static boolean hasStraightWallRun(boolean[][] footprint, WallPiece piece) {
        int stepX = piece.side() == KingdomLayout.NORTH || piece.side() == KingdomLayout.SOUTH ? 1 : 0;
        int stepZ = stepX == 0 ? 1 : 0;
        int x = piece.cell().x();
        int z = piece.cell().z();
        for (int distance = -2; distance <= 2; distance++) {
            int checkX = x + stepX * distance;
            int checkZ = z + stepZ * distance;
            if (!isBoundarySide(footprint, checkX, checkZ, piece.side())) return false;
        }
        return true;
    }

    private static boolean isBoundarySide(boolean[][] footprint, int x, int z, int side) {
        if (z < 0 || z >= footprint.length || x < 0 || x >= footprint[z].length || !footprint[z][x]) return false;
        return switch (side) {
            case KingdomLayout.NORTH -> z == 0 || !footprint[z - 1][x];
            case KingdomLayout.EAST -> x == footprint[z].length - 1 || !footprint[z][x + 1];
            case KingdomLayout.SOUTH -> z == footprint.length - 1 || !footprint[z + 1][x];
            default -> x == 0 || !footprint[z][x - 1];
        };
    }

    private static float wallFacingYaw(int side) {
        return switch (side) {
            case KingdomLayout.NORTH -> 180.0F;
            case KingdomLayout.EAST -> -90.0F;
            case KingdomLayout.SOUTH -> 0.0F;
            default -> 90.0F;
        };
    }

    private static List<StructureTemplate> load(ServerLevel level, List<ResourceLocation> ids) {
        return ids.stream().map(level.getStructureManager()::get)
                .filter(Optional::isPresent).map(Optional::get).toList();
    }

    /** The T6 castle includes a foundation layer below its main floor. */
    public static BlockPos castleOrigin(BlockPos surfacePos, CivilizationTier tier) {
        return tier == CivilizationTier.VI ? surfacePos.below() : surfacePos;
    }

    private static Size size(StructureTemplate template) {
        Vec3i size = template.getSize();
        return new Size(size.getX(), size.getZ());
    }

    // ---- Layout coordinates to world positions -------------------------------------------------

    private static BlockPos tileWorld(BlockPos origin, int grid, Cell cell) {
        return vertexWorld(origin, grid, cell.x(), cell.z());
    }

    private static BlockPos vertexWorld(BlockPos origin, int grid, int x, int z) {
        return new BlockPos(origin.getX() + (x - grid / 2) * TILE, origin.getY(), origin.getZ() + (z - grid / 2) * TILE);
    }

    private static void place(ServerLevel level, StructureTemplate template, BlockPos origin, int grid,
                              Placement placement, RandomSource random) {
        placeTile(level, template, tileWorld(origin, grid, placement.cell()), Rotation.values()[placement.rotation()], random);
    }

    /** Bounding-box minimum of a wall or gate segment: its boundary tile plus the outward overhang. */
    private static BlockPos wallPosition(BlockPos origin, int grid, WallPiece piece) {
        BlockPos tile = tileWorld(origin, grid, piece.cell());
        return switch (piece.side()) {
            case KingdomLayout.NORTH -> tile.offset(0, 0, -WALL_OVERHANG);
            case KingdomLayout.WEST -> tile.offset(-WALL_OVERHANG, 0, 0);
            default -> tile; // east and south overhang toward larger coordinates
        };
    }

    /**
     * Unrotated, the wall templates run north-south (7 thick along x). North and south walls turn
     * a quarter. A gate's ladders sit on its west half, which must face the town: east gates keep
     * them west, south gates (turned clockwise) get them north; north and west gates turn around.
     */
    private static Rotation wallRotation(WallPiece piece) {
        boolean eastWest = piece.side() == KingdomLayout.NORTH || piece.side() == KingdomLayout.SOUTH;
        Rotation rotation = eastWest ? Rotation.CLOCKWISE_90 : Rotation.NONE;
        if (piece.gate() && (piece.side() == KingdomLayout.NORTH || piece.side() == KingdomLayout.WEST)) {
            rotation = rotation.getRotated(Rotation.CLOCKWISE_180);
        }
        return rotation;
    }

    /**
     * Bounding-box minimum of a 7x7 corner. It covers the square where the two wall bands meeting
     * at the vertex cross: the overhang on the outer side of each band and a full tile on the inner.
     * The same square works for outer and inner corners pointing the same way.
     */
    private static BlockPos cornerPosition(BlockPos origin, int grid, Corner corner) {
        BlockPos vertex = vertexWorld(origin, grid, corner.vertexX(), corner.vertexZ());
        boolean west = corner.quadrant() == 0 || corner.quadrant() == 3;
        boolean north = corner.quadrant() == 0 || corner.quadrant() == 1;
        return vertex.offset(west ? -WALL_OVERHANG : -TILE, 0, north ? -WALL_OVERHANG : -TILE);
    }

    /**
     * Unrotated, the corner template is a north-west corner: solid parapets on its north and west
     * faces, walkway open to the south and east. Rotating by the quadrant points it the right way.
     * An inner corner is turned around so its open sides join the walls running into it and its
     * solid parapets face the town.
     */
    private static Rotation cornerRotation(Corner corner) {
        Rotation rotation = Rotation.values()[corner.quadrant()];
        return corner.inner() ? rotation.getRotated(Rotation.CLOCKWISE_180) : rotation;
    }

    // ---- Terrain -----------------------------------------------------------------------------

    private static TerrainLevel chooseTerrainLevel(ServerLevel level, BlockPos center, boolean[][] footprint, int grid) {
        List<TerrainSample> samples = new ArrayList<>();
        for (int z = 0; z < grid; z++) for (int x = 0; x < grid; x++) {
            if (!footprint[z][x]) continue;
            int worldX = center.getX() + (x - grid / 2) * TILE + TILE / 2;
            int worldZ = center.getZ() + (z - grid / 2) * TILE + TILE / 2;
            int surfaceY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, worldX, worldZ);
            BlockState surface = level.getBlockState(new BlockPos(worldX, surfaceY - 1, worldZ));
            if (surface.isAir() || !surface.getFluidState().isEmpty()) surface = Blocks.GRASS_BLOCK.defaultBlockState();
            samples.add(new TerrainSample(surfaceY, surface));
        }
        samples.sort(java.util.Comparator.comparingInt(TerrainSample::y));
        TerrainSample median = samples.get(samples.size() / 2);
        return new TerrainLevel(median.y, median.surface);
    }

    /** Every tile within one tile of the mask, diagonals included. */
    private static boolean[][] dilate(boolean[][] mask, int grid) {
        boolean[][] grown = new boolean[grid][grid];
        for (int z = 0; z < grid; z++) for (int x = 0; x < grid; x++) {
            if (!mask[z][x]) continue;
            for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
                int nx = x + dx, nz = z + dz;
                if (nx >= 0 && nz >= 0 && nx < grid && nz < grid) grown[nz][nx] = true;
            }
        }
        return grown;
    }

    private static void flatten(ServerLevel level, BlockPos origin, boolean[][] mask, int grid, BlockState surface) {
        int groundY = origin.getY() - 1;
        for (int z = 0; z < grid; z++) for (int x = 0; x < grid; x++) {
            if (!mask[z][x]) continue;
            BlockPos tile = vertexWorld(origin, grid, x, z);
            for (int dz = 0; dz < TILE; dz++) for (int dx = 0; dx < TILE; dx++) {
                int worldX = tile.getX() + dx;
                int worldZ = tile.getZ() + dz;
                int columnTop = level.getHeight(Heightmap.Types.WORLD_SURFACE, worldX, worldZ);
                for (int y = columnTop - 1; y >= origin.getY(); y--) {
                    BlockPos pos = new BlockPos(worldX, y, worldZ);
                    if (!level.getBlockState(pos).isAir()) level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
                }
                for (int y = columnTop; y <= groundY; y++) {
                    level.setBlock(new BlockPos(worldX, y, worldZ), surface, 2);
                }
                level.setBlock(new BlockPos(worldX, groundY, worldZ), surface, 2);
            }
        }
    }

    /** Adds short grass and biome flowers without growing two-block-tall grass. */
    private static void decorateGrass(ServerLevel level, BlockPos origin, boolean[][] interior, int grid) {
        int grassY = origin.getY() - 1;
        RandomSource random = level.random;
        for (int z = 0; z < grid; z++) for (int x = 0; x < grid; x++) {
            if (!interior[z][x]) continue;
            BlockPos tile = vertexWorld(origin, grid, x, z);
            for (int dz = 0; dz < TILE; dz++) for (int dx = 0; dx < TILE; dx++) {
                BlockPos grassPos = new BlockPos(tile.getX() + dx, grassY, tile.getZ() + dz);
                BlockPos plantPos = grassPos.above();
                if (!level.getBlockState(grassPos).is(Blocks.GRASS_BLOCK)
                        || !level.getBlockState(plantPos).isAir() || random.nextInt(3) == 0) continue;

                if (random.nextInt(8) == 0) {
                    // Use the biome's flower patch, as vanilla grass bonemeal does.
                    var flowers = level.getBiome(plantPos).value().getGenerationSettings().getFlowerFeatures();
                    if (!flowers.isEmpty() && flowers.get(0).config() instanceof RandomPatchConfiguration patch) {
                        patch.feature().value().place(level, level.getChunkSource().getGenerator(), random, plantPos);
                    }
                } else {
                    BlockState shortGrass = Blocks.SHORT_GRASS.defaultBlockState();
                    if (shortGrass.canSurvive(level, plantPos)) level.setBlock(plantPos, shortGrass, 2);
                }
            }
        }
    }

    // ---- Template placement ------------------------------------------------------------------

    /** Places a template so that its rotated bounding box starts at target. */
    private static void placeTile(ServerLevel level, StructureTemplate template, BlockPos target,
                                  Rotation rotation, RandomSource random) {
        BlockPos origin = template.getZeroPositionWithTransform(target, Mirror.NONE, rotation);
        StructurePlaceSettings settings = new StructurePlaceSettings().setRotation(rotation).setIgnoreEntities(false);
        template.placeInWorld(level, origin, target, settings, random, 2);
    }

    private static void clearTemplateVolume(ServerLevel level, StructureTemplate template, BlockPos target,
                                            Rotation rotation) {
        Vec3i size = template.getSize();
        boolean quarterTurn = rotation == Rotation.CLOCKWISE_90 || rotation == Rotation.COUNTERCLOCKWISE_90;
        int width = quarterTurn ? size.getZ() : size.getX();
        int depth = quarterTurn ? size.getX() : size.getZ();
        for (int y = 0; y < size.getY(); y++) for (int z = 0; z < depth; z++) for (int x = 0; x < width; x++) {
            level.setBlock(target.offset(x, y, z), Blocks.AIR.defaultBlockState(), 2);
        }
    }

    private record TerrainSample(int y, BlockState surface) {}
    private record TerrainLevel(int y, BlockState surface) {}
}
