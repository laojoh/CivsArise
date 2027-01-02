package dev.civilizationsarise.civilization;

import com.mojang.logging.LogUtils;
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
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.configurations.RandomPatchConfiguration;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Optional;
import java.util.Random;
import java.util.function.Function;

/**
 * Builds a kingdom from its tier's {@link KingdomStructures}.
 * {@link KingdomLayout} plans everything on a grid of five-block tiles; this class only turns that
 * plan into blocks.
 */
public final class KingdomGenerator {
    private static final int TILE = KingdomLayout.TILE;
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int PLAN_ATTEMPTS = 64;
    /** How far outside the wall, in blocks, a guard's post is checked for a clear view of the ground. */
    private static final int GUARD_EDGE_INSET = 1;
    private static final int[] GUARD_VIEW_DISTANCES = {6, 10, 15, 22, 30, 40};
    /** The furthest a castle's floor is from the edge of its lot: up to 4 blocks of rounding and 4 empty rows. */
    private static final int MAX_ENTRANCE_GAP = 8;
    /**
     * Every walled tier uses walls and gates 7 blocks thick (5 long) and 7 by 7 corners. Each wall
     * stands on its boundary tile and overhangs the tile's outer edge by the remaining 2 blocks.
     */
    private static final int WALL_THICKNESS = 7;
    private static final int WALL_OVERHANG = WALL_THICKNESS - TILE;

    private KingdomGenerator() {}

    public record Result(int population, int houses, BlockPos center, int roadTiles, int wallGuards, int soldiers) {}

    /** Generates a kingdom, or returns empty if the tier has no structures, one is missing, or nothing fits. */
    public static Optional<Result> generate(ServerLevel level, BlockPos center, int population, CivilizationTier tier) {
        KingdomStructures set = KingdomStructures.forTier(tier).orElse(null);
        if (set == null || population < set.minPopulation() || population > set.maxPopulation()) return Optional.empty();
        Templates templates = Templates.load(level, set);
        if (templates == null) return Optional.empty();

        RandomSource random = RandomSource.create(level.getSeed() ^ center.asLong() ^ level.random.nextLong());
        Layout layout = KingdomLayout.planBest(templates.spec(set), population, new Random(random.nextLong()), PLAN_ATTEMPTS);
        if (layout == null) return Optional.empty();
        int grid = layout.grid();

        boolean[][] buildArea = dilate(layout.footprint(), grid);
        loadChunks(level, center, buildArea, grid);
        TerrainLevel terrain = chooseTerrainLevel(level, center, layout.footprint(), grid);
        BlockPos ground = new BlockPos(center.getX(), terrain.y, center.getZ());
        // Walls overhang the footprint by two blocks, so level one extra tile all around it.
        flatten(level, ground, buildArea, grid, terrain.surface);
        // Where the bottom layer of every structure goes: on the grass, or in place of it.
        BlockPos origin = ground.below(set.depth());

        for (Cell roadCell : layout.roads()) {
            placeRoad(level, templates.road(), set.paving(), tileWorld(origin, grid, roadCell), random);
        }
        if (set.walls() != null && !set.walls().palisade()) {
            for (WallPiece piece : layout.walls()) {
                placeTile(level, piece.gate() ? templates.gate() : templates.wall(), wallPosition(ground, grid, piece),
                        wallRotation(piece), random);
            }
        }
        place(level, templates.castle(), origin, grid, layout.castle(), random);
        paveCastleEntrance(level, set, templates, origin, grid, layout.castle(), random);
        for (Placement landmark : layout.landmarks()) {
            place(level, templates.landmarks().get(landmark.variant()), origin, grid, landmark, random);
        }
        for (Placement house : layout.houses()) {
            boolean onGround = set.houses().get(house.variant()).onGround();
            place(level, templates.houses().get(house.variant()), onGround ? ground : origin, grid, house, random);
        }
        for (Filler filler : layout.fillers()) {
            int variant = filler.placement().variant();
            switch (filler.kind()) {
                case FARM -> place(level, templates.farm(), origin, grid, filler.placement(), random);
                // Stands have no floor, so they always stand on the ground.
                case STAND -> place(level, templates.stand(), ground, grid, filler.placement(), random);
                case TREE -> place(level, templates.trees().get(variant), origin, grid, filler.placement(), random);
                case GARDEN -> place(level, templates.garden(), origin, grid, filler.placement(), random);
                case PLANTER -> place(level, templates.planters().get(variant), origin, grid, filler.placement(), random);
            }
        }
        boolean stoneWalls = set.walls() != null && !set.walls().palisade();
        if (set.walls() != null && set.walls().palisade()) placePalisade(level, templates, ground, grid, layout, random);
        decorateGrass(level, ground, stoneWalls ? layout.interior() : layout.footprint(), grid);
        if (stoneWalls) {
            // Corners go last, onto a cleared volume, so they replace the overlapping wall ends cleanly.
            for (Corner cornerPiece : layout.corners()) {
                BlockPos target = cornerPosition(ground, grid, cornerPiece);
                Rotation rotation = cornerRotation(cornerPiece);
                clearTemplateVolume(level, templates.corner(), target, rotation);
                placeTile(level, templates.corner(), target, rotation, random);
            }
        }
        int wallGuards = !stoneWalls ? 0
                : spawnWallGuards(level, tier, ground, grid, layout.footprint(), layout.walls(), templates.wall(), random);
        int soldiers = spawnSoldiers(level, set, origin, grid, layout, templates.castle(), population, random);
        return Optional.of(new Result(population, layout.houses().size(), ground, layout.roads().size(),
                wallGuards, soldiers));
    }

    /** One tier's loaded structure templates. Parts the tier does not have are null. */
    private record Templates(StructureTemplate castle, StructureTemplate wall, StructureTemplate gate,
                             StructureTemplate corner, StructureTemplate road, List<StructureTemplate> houses,
                             List<StructureTemplate> landmarks, StructureTemplate farm, StructureTemplate stand,
                             StructureTemplate garden, List<StructureTemplate> trees, List<StructureTemplate> planters) {
        /** Loads every structure the tier names, or returns null (and logs which) if any is missing. */
        static Templates load(ServerLevel level, KingdomStructures set) {
            List<ResourceLocation> missing = new ArrayList<>();
            Function<ResourceLocation, StructureTemplate> get = id -> {
                if (id == null) return null;
                StructureTemplate template = level.getStructureManager().get(id).orElse(null);
                if (template == null) missing.add(id);
                return template;
            };
            KingdomStructures.Walls walls = set.walls();
            Templates templates = new Templates(get.apply(set.castle().id()),
                    get.apply(walls == null ? null : walls.wall()), get.apply(walls == null ? null : walls.gate()),
                    get.apply(walls == null ? null : walls.corner()), get.apply(set.road()),
                    set.houses().stream().map(KingdomStructures.Building::id).map(get).toList(),
                    set.landmarks().stream().map(KingdomStructures.Building::id).map(get).toList(),
                    get.apply(set.farm().orElse(null)),
                    get.apply(set.stand().map(KingdomStructures.Building::id).orElse(null)),
                    get.apply(set.garden().orElse(null)),
                    set.trees().stream().map(get).toList(), set.planters().stream().map(get).toList());
            if (missing.isEmpty()) return templates;
            LOGGER.error("Cannot generate a Tier {} kingdom; missing structures: {}", set.tier().numeral(), missing);
            return null;
        }

        Spec spec(KingdomStructures set) {
            return new Spec(set.minPopulation(), set.maxPopulation(), set.baseSize(), size(castle), set.castle().doorSide(),
                    types(houses, set.houses()), types(landmarks, set.landmarks()),
                    farm == null ? null : size(farm),
                    stand == null ? null : new HouseType(size(stand), set.stand().orElseThrow().doorSide()),
                    trees.stream().map(KingdomGenerator::size).toList(), garden == null ? null : size(garden),
                    planters.stream().map(KingdomGenerator::size).toList());
        }

        private static List<HouseType> types(List<StructureTemplate> templates, List<KingdomStructures.Building> buildings) {
            List<HouseType> types = new ArrayList<>();
            for (int i = 0; i < templates.size(); i++) {
                types.add(new HouseType(size(templates.get(i)), buildings.get(i).doorSide()));
            }
            return types;
        }
    }

    /** Places the tier's 5x5 road structure or, for tiers without one, a tile of its mixed paving blocks. */
    private static void placeRoad(ServerLevel level, StructureTemplate road, List<Block> paving, BlockPos tile,
                                  RandomSource random) {
        if (road != null) {
            placeTile(level, road, tile, Rotation.NONE, random);
            return;
        }
        for (int dz = 0; dz < TILE; dz++) for (int dx = 0; dx < TILE; dx++) {
            level.setBlock(tile.offset(dx, 0, dz), paving.get(random.nextInt(paving.size())).defaultBlockState(), 2);
        }
    }

    /**
     * Castles rarely fill their tiles exactly, which leaves a strip of grass between the branch road and
     * the castle's floor. Carries the road on, five blocks wide, until it meets that floor.
     */
    private static void paveCastleEntrance(ServerLevel level, KingdomStructures set, Templates templates, BlockPos origin,
                                           int grid, Placement castle, RandomSource random) {
        BlockPos door = tileWorld(origin, grid, KingdomLayout.doorCell(castle, set.castle().doorSide()));
        // Side n faces out towards 2D direction n + 2, so n itself is the direction back into the castle.
        Direction inward = Direction.from2DDataValue((set.castle().doorSide() + castle.rotation()) % 4);
        List<Block> paving = set.paving();
        StructureTemplate road = templates.road();
        int gap = set.sunken() ? roundingGap(templates.castle(), castle, inward) : 0;
        Direction across = inward.getClockWise();
        BlockPos center = door.offset(TILE / 2, 0, TILE / 2);
        BlockState roadBlock = road == null ? null : level.getBlockState(center);
        for (int lane = -(TILE / 2); lane <= TILE / 2; lane++) {
            for (int step = TILE / 2 + 1; step <= TILE / 2 + MAX_ENTRANCE_GAP; step++) {
                BlockPos pos = center.relative(across, lane).relative(inward, step);
                BlockState current = level.getBlockState(pos);
                // Stop at the castle's first floor block. Sunken ones can have a grass floor, and always fill
                // their lot up to rounding, so there only pave that rounding.
                if (set.sunken() ? step > TILE / 2 + gap
                        : !current.isAir()) break;
                level.setBlock(pos, roadBlock != null ? roadBlock
                        : paving.get(random.nextInt(paving.size())).defaultBlockState(), 2);
            }
        }
    }

    /** Hands the layout's gates, roads and castle position to {@link KingdomGarrison} to place the population. */
    private static int spawnSoldiers(ServerLevel level, KingdomStructures set, BlockPos origin, int grid, Layout layout,
                                     StructureTemplate castle, int population, RandomSource random) {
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
        return KingdomGarrison.spawn(level, set, population, gateSpots, roadSpots, castleBox, random);
    }

    /**
     * Builds a one-block-thick palisade along the outer edge of the boundary tiles. Gates and corners go in
     * after the walls, onto cleared ground, because both overlap the wall segments next to them.
     */
    private static void placePalisade(ServerLevel level, Templates templates, BlockPos ground, int grid,
                                      Layout layout, RandomSource random) {
        for (WallPiece piece : layout.walls()) {
            if (piece.gate()) continue;
            int inset = TILE - templates.wall().getSize().getX();
            placeTile(level, templates.wall(), palisadePosition(ground, grid, piece, inset), wallRotation(piece), random);
        }
        for (Corner corner : layout.corners()) {
            BlockPos vertex = vertexWorld(ground, grid, corner.vertexX(), corner.vertexZ());
            boolean west = corner.quadrant() == 0 || corner.quadrant() == 3;
            boolean north = corner.quadrant() == 0 || corner.quadrant() == 1;
            // Outer corners fill their boundary tile. Inner ones put their post where the two log lines would
            // otherwise only touch diagonally, with their arms lying along those lines.
            int near = corner.inner() ? 1 - TILE : 0, far = corner.inner() ? -1 : -TILE;
            BlockPos target = vertex.offset(west ? near : far, 0, north ? near : far);
            // The piece is a south-west corner; a quarter turn makes it the north-west one cornerRotation expects.
            Rotation rotation = cornerRotation(corner).getRotated(Rotation.CLOCKWISE_90);
            clearTemplateVolume(level, templates.corner(), target, rotation);
            placeTile(level, templates.corner(), target, rotation, random);
        }
        for (WallPiece piece : layout.walls()) {
            if (!piece.gate()) continue;
            boolean alongX = piece.side() == KingdomLayout.NORTH || piece.side() == KingdomLayout.SOUTH;
            Rotation rotation = alongX ? Rotation.NONE : Rotation.CLOCKWISE_90;
            BlockPos target = palisadePosition(ground, grid, piece, TILE - 1);
            clearTemplateVolume(level, templates.gate(), target, rotation);
            placeTile(level, templates.gate(), target, rotation, random);
        }
    }

    /** Puts a palisade piece flush with the outer edge of its tile; inset is the tile's width minus the piece's. */
    private static BlockPos palisadePosition(BlockPos ground, int grid, WallPiece piece, int inset) {
        BlockPos tile = tileWorld(ground, grid, piece.cell());
        return switch (piece.side()) {
            case KingdomLayout.EAST -> tile.offset(inset, 0, 0);
            case KingdomLayout.SOUTH -> tile.offset(0, 0, inset);
            default -> tile;
        };
    }

    private static BlockPos tileCenter(BlockPos origin, int grid, Cell cell) {
        return tileWorld(origin, grid, cell).offset(TILE / 2, 0, TILE / 2);
    }

    /** Spawns one archer on each straight wall segment, leaving gates and corner overlaps clear. */
    private static int spawnWallGuards(ServerLevel level, CivilizationTier tier, BlockPos origin, int grid,
                                       boolean[][] footprint, List<WallPiece> walls, StructureTemplate wallTemplate,
                                       RandomSource random) {
        int spawned = 0;
        for (WallPiece piece : walls) {
            if (piece.gate() || !hasStraightWallRun(footprint, piece)) continue;

            Rotation rotation = wallRotation(piece);
            BlockPos target = wallPosition(origin, grid, piece);
            Vec3i size = wallTemplate.getSize();
            boolean quarterTurn = rotation == Rotation.CLOCKWISE_90
                    || rotation == Rotation.COUNTERCLOCKWISE_90;
            int width = quarterTurn ? size.getZ() : size.getX();
            int depth = quarterTurn ? size.getX() : size.getZ();

            BasicNpc guard = ModEntities.BASIC_NPC.get().create(level);
            if (guard == null) continue;
            guard.setWallGuard(true);
            guard.setHarmingArrows(tier == CivilizationTier.VII);
            // Same hostile faction as the kingdom's soldiers, so the two never fight each other.
            guard.setOpposing(true);
            guard.setTierForCommand(KingdomGarrison.kitFor(tier, random).equipment());
            guard.setPersistenceRequired();
            Vec3 perch = guardPerch(level, new BoundingBox(target.getX(), target.getY(), target.getZ(),
                    target.getX() + width - 1, target.getY() + size.getY() - 1, target.getZ() + depth - 1), piece.side());
            guard.moveTo(perch.x, perch.y, perch.z, wallFacingYaw(piece.side()), 0.0F);
            if (level.addFreshEntity(guard)) spawned++;
        }
        return spawned;
    }

    /**
     * A spot in the wall's battlements: one block in from its outer face, where the ground outside is still in
     * view, and in the gap along that row with the best view. The outermost row itself is only a narrow lip
     * outside the battlements, and further in the wall hides everyone below.
     */
    private static Vec3 guardPerch(ServerLevel level, BoundingBox wall, int side) {
        Direction out = Direction.from2DDataValue((side + 2) % 4);
        int ground = wall.minY();
        Vec3 best = new Vec3((wall.minX() + wall.maxX() + 1) / 2.0, wall.maxY() + 1, (wall.minZ() + wall.maxZ() + 1) / 2.0);
        int bestSeen = 0;
        int bestMisplaced = Integer.MAX_VALUE;
        for (BlockPos column : BlockPos.betweenClosed(wall.minX(), 0, wall.minZ(), wall.maxX(), 0, wall.maxZ())) {
            for (int y = wall.maxY() + 1; y > wall.maxY() - 3; y--) {
                BlockPos feet = new BlockPos(column.getX(), y, column.getZ());
                // Anything exactly one block tall will do, including the stairs some parapets are made of.
                var floor = level.getBlockState(feet.below()).getCollisionShape(level, feet.below());
                if (floor.isEmpty() || floor.max(Direction.Axis.Y) != 1.0) continue;
                // Only stand on the walkway, never on top of the parapet, where a knock would send a guard over the edge.
                if (y > wall.maxY() || !level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
                        || !level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty()) break;
                Vec3 eye = Vec3.atBottomCenterOf(feet).add(0, 1.62, 0);
                int seen = 0;
                for (int distance : GUARD_VIEW_DISTANCES) {
                    Vec3 player = Vec3.atBottomCenterOf(feet.relative(out, distance).atY(ground)).add(0, 1.62, 0);
                    if (level.clip(new ClipContext(eye, player, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE,
                            CollisionContext.empty())).getType() == HitResult.Type.MISS) seen++;
                }
                int edge = switch (out) {
                    case NORTH -> feet.getZ() - wall.minZ();
                    case SOUTH -> wall.maxZ() - feet.getZ();
                    case WEST -> feet.getX() - wall.minX();
                    default -> wall.maxX() - feet.getX();
                };
                int misplaced = Math.abs(edge - GUARD_EDGE_INSET);
                if (seen > 0 && (misplaced < bestMisplaced || (misplaced == bestMisplaced && seen > bestSeen))) {
                    bestMisplaced = misplaced;
                    bestSeen = seen;
                    best = Vec3.atBottomCenterOf(feet);
                }
                break;
            }
        }
        return best;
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

    /** Blocks between the door side of a sunken castle and the edge of its lot. */
    private static int roundingGap(StructureTemplate castle, Placement lot, Direction inward) {
        // Structures start at their lot's north-west, so only the south and east sides have a gap.
        if (inward != Direction.NORTH && inward != Direction.WEST) return 0;
        Size size = KingdomLayout.rotated(size(castle), lot.rotation());
        return inward == Direction.NORTH ? lot.depthTiles() * TILE - size.depth() : lot.widthTiles() * TILE - size.width();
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
     * a quarter. Ladders sit on the west side, which must face the town: east pieces keep them
     * west, south pieces (turned clockwise) get them north; north and west pieces turn around.
     */
    private static Rotation wallRotation(WallPiece piece) {
        boolean eastWest = piece.side() == KingdomLayout.NORTH || piece.side() == KingdomLayout.SOUTH;
        Rotation rotation = eastWest ? Rotation.CLOCKWISE_90 : Rotation.NONE;
        if (piece.side() == KingdomLayout.NORTH || piece.side() == KingdomLayout.WEST) {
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

    /** Heights read as the bottom of the world in unloaded chunks, so load (or generate) the whole site first. */
    private static void loadChunks(ServerLevel level, BlockPos center, boolean[][] mask, int grid) {
        Set<ChunkPos> chunks = new HashSet<>();
        for (int z = 0; z < grid; z++) for (int x = 0; x < grid; x++) {
            if (!mask[z][x]) continue;
            BlockPos tile = vertexWorld(center, grid, x, z);
            chunks.add(new ChunkPos(tile));
            chunks.add(new ChunkPos(tile.offset(TILE - 1, 0, TILE - 1)));
            chunks.add(new ChunkPos(tile.offset(TILE - 1, 0, 0)));
            chunks.add(new ChunkPos(tile.offset(0, 0, TILE - 1)));
        }
        for (ChunkPos chunk : chunks) level.getChunk(chunk.x, chunk.z);
    }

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
