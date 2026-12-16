package dev.civilizationsarise.civilization;

import dev.civilizationsarise.CivilizationsArise;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.BoneMealItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.block.Rotation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Creates a first-pass Tier VII kingdom from the structures in data/civilizationsarise/structure/t7. */
public final class KingdomGenerator {
    private static final int TILE = 5;
    private static final int GRID = 51;
    private static final int CENTER = GRID / 2;
    private static final int MIN_POPULATION = 150;
    private static final int MAX_POPULATION = 180;
    private static final int CASTLE_WIDTH = 17;
    private static final int CASTLE_DEPTH = 13;
    private static final int HOUSE_CLEARANCE_BLOCKS = 2;
    /** t7wall and t7wallgate are 7 blocks thick (5 long); t7wallcorner is 7 by 7. */
    private static final int WALL_THICKNESS = 7;
    /** Tiles around the footprint that the walls and corners cover: ceil(WALL_THICKNESS / TILE). */
    private static final int WALL_MARGIN_TILES = (WALL_THICKNESS + TILE - 1) / TILE;
    private static final int PLAN_ATTEMPTS = 8;

    private static final ResourceLocation CASTLE = structure("t7castlev1");
    private static final ResourceLocation HOUSE_1 = structure("t7housev1");
    private static final ResourceLocation HOUSE_2 = structure("t7housev2");
    private static final ResourceLocation GARDEN = structure("t7garden");
    private static final ResourceLocation TREE_1 = structure("t7tree1");
    private static final ResourceLocation TREE_2 = structure("t7tree2");
    private static final List<ResourceLocation> PLANTERS = List.of(
            structure("t7lilacplanter"), structure("t7peonyplanter"), structure("t7pitcherplanter"),
            structure("t7roseplanter"), structure("t7sunflowerplanter"));
    private static final ResourceLocation WALL = structure("t7wall");
    private static final ResourceLocation CORNER = structure("t7wallcorner");
    private static final ResourceLocation GATE = structure("t7wallgate");
    private static final ResourceLocation ROAD = structure("t7road");

    private KingdomGenerator() {}

    private static ResourceLocation structure(String path) {
        return ResourceLocation.fromNamespaceAndPath(CivilizationsArise.MOD_ID, "t7/" + path);
    }

    public record Result(int population, int houses, BlockPos center, int roadTiles) {}

    public static Optional<Result> generate(ServerLevel level, BlockPos center, int population) {
        if (population < MIN_POPULATION || population > MAX_POPULATION) return Optional.empty();
        var manager = level.getStructureManager();
        var castle = manager.get(CASTLE);
        var house1 = manager.get(HOUSE_1);
        var house2 = manager.get(HOUSE_2);
        StructureTemplate garden = manager.get(GARDEN).orElse(null);
        List<StructureTemplate> planters = PLANTERS.stream().map(manager::get)
                .filter(Optional::isPresent).map(Optional::get).toList();
        List<StructureTemplate> trees = List.of(TREE_1, TREE_2).stream().map(manager::get)
                .filter(Optional::isPresent).map(Optional::get).toList();
        var wall = manager.get(WALL);
        var corner = manager.get(CORNER);
        var gate = manager.get(GATE);
        var road = manager.get(ROAD);
        if (castle.isEmpty() || house1.isEmpty() || house2.isEmpty() || wall.isEmpty()
                || corner.isEmpty() || gate.isEmpty() || road.isEmpty()) return Optional.empty();

        RandomSource random = RandomSource.create(level.getSeed() ^ center.asLong() ^ level.random.nextLong());
        // Layout planning only touches the grid, so a failed attempt (no castle site, a gate that
        // cannot reach the castle) is retried with a fresh footprint before anything is built.
        Plan plan = null;
        for (int attempt = 0; attempt < PLAN_ATTEMPTS && plan == null; attempt++) {
            plan = planLayout(population, garden, planters, trees, random);
        }
        if (plan == null) return Optional.empty();

        TerrainLevel terrain = chooseTerrainLevel(level, center, plan.footprint);
        BlockPos cityCenter = new BlockPos(center.getX(), terrain.y, center.getZ());
        // The walls stand just outside the footprint, so level a ring around it for them as well.
        flattenFootprint(level, cityCenter, dilate(plan.footprint, WALL_MARGIN_TILES), terrain.surface);

        for (Cell roadCell : plan.roads) {
            placeTile(level, road.get(), gridWorld(cityCenter, roadCell), Rotation.NONE, random);
        }
        // Corner templates are placed last so their clean blocks replace any wall-junction overlap.
        List<CornerPlacement> corners = placeWalls(
                level, cityCenter, plan.footprint, plan.gates, wall.get(), gate.get(), random);
        placeTile(level, castle.get(), gridWorld(cityCenter, plan.castleCell), Rotation.NONE, random);
        for (HouseSite house : plan.houses) {
            StructureTemplate chosen = house.variant == 0 ? house1.get() : house2.get();
            placeTile(level, chosen, gridWorld(cityCenter, house.cell).offset(house.offsetX, 0, house.offsetZ),
                    house.rotation, random);
        }
        for (FillerSite filler : plan.fillers) {
            placeTile(level, filler.template, gridWorld(cityCenter, filler.cell), filler.rotation, random);
        }
        bonemealGrass(level, cityCenter, plan.footprint);
        for (CornerPlacement cornerPlacement : corners) {
            clearTemplateVolume(level, corner.get(), cornerPlacement.target, cornerPlacement.rotation);
            placeTile(level, corner.get(), cornerPlacement.target, cornerPlacement.rotation, random);
        }
        return Optional.of(new Result(population, plan.houses.size(), cityCenter, plan.roads.size()));
    }

    /** Plans the whole kingdom on the tile grid, or returns null if this footprint cannot fit it. */
    private static Plan planLayout(int population, StructureTemplate garden, List<StructureTemplate> planters,
                                   List<StructureTemplate> trees, RandomSource random) {
        boolean[][] footprint = createFootprint(random);
        boolean[][] interior = erode(footprint);
        List<GateSite> gates = findGates(footprint, interior, random);
        if (gates.size() != 4) return null;

        boolean[][] blocked = new boolean[GRID][GRID];
        markFootprintBoundary(blocked, footprint);
        // Pick a safe off-center castle site first so roads and buildings can plan around it.
        Cell castleCell = chooseCastleSite(interior, blocked, gates, random);
        if (castleCell == null) return null;
        Cell hub = new Cell(castleCell.x + CASTLE_WIDTH / 2, castleCell.z + CASTLE_DEPTH);
        markRect(blocked, castleCell, CASTLE_WIDTH, CASTLE_DEPTH, true);
        Set<Cell> roads = new LinkedHashSet<>();
        for (GateSite site : gates) {
            List<Cell> path = findOrthogonalPath(interior, blocked, site.inside, hub);
            // Every gate must connect to the castle; otherwise try another layout.
            if (path == null) return null;
            roads.add(site.cell);
            roads.addAll(path);
        }
        for (Cell roadCell : roads) blocked[roadCell.z][roadCell.x] = true;

        // A connected orthogonal street grid reaches the residential blocks and leaves room for house lots.
        for (int street = 8; street <= GRID - 8; street += 14) {
            for (int span = 5; span <= GRID - 5; span++) {
                addRoad(roads, blocked, interior, span, street);
                addRoad(roads, blocked, interior, street, span);
            }
        }

        // Aim for roughly one home per three residents, then pack them into every usable lot.
        int desiredHouses = (int) Math.ceil(population / 3.0);
        List<Cell> roadList = List.copyOf(roads);
        List<HouseSite> houses = chooseHouses(interior, blocked, roadList, desiredHouses, random);
        for (HouseSite house : houses) markRect(blocked, house.cell, house.width, house.depth, true);
        List<FillerSite> fillers = chooseFillers(interior, blocked, garden, planters, trees, random);
        return new Plan(footprint, gates, castleCell, roadList, houses, fillers);
    }

    private static TerrainLevel chooseTerrainLevel(ServerLevel level, BlockPos center, boolean[][] footprint) {
        List<TerrainSample> samples = new ArrayList<>();
        for (int z = 0; z < GRID; z++) for (int x = 0; x < GRID; x++) {
            if (!footprint[z][x]) continue;
            int worldX = center.getX() + (x - CENTER) * TILE + TILE / 2;
            int worldZ = center.getZ() + (z - CENTER) * TILE + TILE / 2;
            int surfaceY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, worldX, worldZ);
            BlockState surface = level.getBlockState(new BlockPos(worldX, surfaceY - 1, worldZ));
            if (surface.isAir() || !surface.getFluidState().isEmpty()) surface = Blocks.GRASS_BLOCK.defaultBlockState();
            samples.add(new TerrainSample(surfaceY, surface));
        }
        samples.sort(java.util.Comparator.comparingInt(TerrainSample::y));
        TerrainSample median = samples.get(samples.size() / 2);
        return new TerrainLevel(median.y, median.surface);
    }

    /** Levels every tile in the mask to the kingdom's ground height. */
    private static void flattenFootprint(ServerLevel level, BlockPos center, boolean[][] footprint, BlockState surface) {
        int groundY = center.getY() - 1;
        for (int z = 0; z < GRID; z++) for (int x = 0; x < GRID; x++) {
            if (!footprint[z][x]) continue;
            int tileX = center.getX() + (x - CENTER) * TILE;
            int tileZ = center.getZ() + (z - CENTER) * TILE;
            for (int dz = 0; dz < TILE; dz++) for (int dx = 0; dx < TILE; dx++) {
                int worldX = tileX + dx;
                int worldZ = tileZ + dz;
                int columnTop = level.getHeight(Heightmap.Types.WORLD_SURFACE, worldX, worldZ);
                for (int y = columnTop - 1; y >= center.getY(); y--) {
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

    /** Grows the mask outward by radius tiles in every direction, diagonals included. */
    private static boolean[][] dilate(boolean[][] mask, int radius) {
        boolean[][] grown = new boolean[GRID][GRID];
        for (int z = 0; z < GRID; z++) for (int x = 0; x < GRID; x++) {
            if (!mask[z][x]) continue;
            for (int dz = -radius; dz <= radius; dz++) for (int dx = -radius; dx <= radius; dx++) {
                if (inGrid(x + dx, z + dz)) grown[z + dz][x + dx] = true;
            }
        }
        return grown;
    }

    private static void bonemealGrass(ServerLevel level, BlockPos center, boolean[][] footprint) {
        int grassY = center.getY() - 1;
        for (int z = 0; z < GRID; z++) for (int x = 0; x < GRID; x++) {
            if (!footprint[z][x]) continue;
            int tileX = center.getX() + (x - CENTER) * TILE;
            int tileZ = center.getZ() + (z - CENTER) * TILE;
            for (int dz = 0; dz < TILE; dz++) for (int dx = 0; dx < TILE; dx++) {
                BlockPos grassPos = new BlockPos(tileX + dx, grassY, tileZ + dz);
                if (level.getBlockState(grassPos).is(Blocks.GRASS_BLOCK)) {
                    BoneMealItem.applyBonemeal(new ItemStack(Items.BONE_MEAL), level, grassPos, null);
                }
            }
        }
    }

    private static boolean[][] createFootprint(RandomSource random) {
        boolean[][] mask = new boolean[GRID][GRID];
        int width = 39 + random.nextInt(5);
        int depth = 39 + random.nextInt(5);
        int left = CENTER - width / 2, top = CENTER - depth / 2;
        int right = left + width - 1, bottom = top + depth - 1;
        int[] cutNorthWest = {5 + random.nextInt(4), 5 + random.nextInt(4)};
        int[] cutNorthEast = {5 + random.nextInt(4), 5 + random.nextInt(4)};
        int[] cutSouthEast = {5 + random.nextInt(4), 5 + random.nextInt(4)};
        int[] cutSouthWest = {5 + random.nextInt(4), 5 + random.nextInt(4)};
        for (int z = top; z <= bottom; z++) for (int x = left; x <= right; x++) {
            boolean northWestCut = x < left + cutNorthWest[0] && z < top + cutNorthWest[1];
            boolean northEastCut = x > right - cutNorthEast[0] && z < top + cutNorthEast[1];
            boolean southEastCut = x > right - cutSouthEast[0] && z > bottom - cutSouthEast[1];
            boolean southWestCut = x < left + cutSouthWest[0] && z > bottom - cutSouthWest[1];
            mask[z][x] = !(northWestCut || northEastCut || southEastCut || southWestCut);
        }
        return mask;
    }

    private static Cell chooseCastleSite(boolean[][] interior, boolean[][] blocked, List<GateSite> gates,
                                         RandomSource random) {
        List<Cell> candidates = new ArrayList<>();
        for (int z = 3; z <= GRID - CASTLE_DEPTH - 3; z++) {
            for (int x = 3; x <= GRID - CASTLE_WIDTH - 3; x++) {
                if (!rectIsFree(interior, blocked, x, z, CASTLE_WIDTH, CASTLE_DEPTH)) continue;
                // The castle (plus a one-tile margin) must not cover the cell just inside a gate,
                // or that gate's road starts inside the castle and never reaches the hub.
                int left = x, top = z;
                boolean coversGate = gates.stream().anyMatch(g ->
                        g.inside.x >= left - 1 && g.inside.x <= left + CASTLE_WIDTH
                                && g.inside.z >= top - 1 && g.inside.z <= top + CASTLE_DEPTH);
                if (coversGate) continue;

                Cell hub = new Cell(x + CASTLE_WIDTH / 2, z + CASTLE_DEPTH);
                if (!at(interior, hub.x, hub.z) || blocked[hub.z][hub.x]) continue;

                // Keep the south entrance clear of gate approaches and reject central placements.
                boolean tooCloseToGate = gates.stream().anyMatch(g ->
                        Math.abs(g.inside.x - hub.x) + Math.abs(g.inside.z - hub.z) < 7);
                if (tooCloseToGate) continue;
                int castleCenterX = x + CASTLE_WIDTH / 2;
                int castleCenterZ = z + CASTLE_DEPTH / 2;
                if (Math.abs(castleCenterX - CENTER) + Math.abs(castleCenterZ - CENTER) < 8) continue;
                candidates.add(new Cell(x, z));
            }
        }
        if (candidates.isEmpty()) return null;
        return candidates.get(random.nextInt(candidates.size()));
    }

    private static boolean[][] erode(boolean[][] footprint) {
        boolean[][] inner = new boolean[GRID][GRID];
        for (int z = 1; z < GRID - 1; z++) for (int x = 1; x < GRID - 1; x++) {
            if (!footprint[z][x]) continue;
            boolean surrounded = true;
            for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
                if ((dx != 0 || dz != 0) && !footprint[z + dz][x + dx]) surrounded = false;
            }
            inner[z][x] = surrounded;
        }
        return inner;
    }

    private static List<GateSite> findGates(boolean[][] footprint, boolean[][] interior, RandomSource random) {
        List<GateSite> result = new ArrayList<>();
        for (Direction direction : Direction.values()) {
            List<GateSite> candidates = new ArrayList<>();
            for (int z = 1; z < GRID - 1; z++) for (int x = 1; x < GRID - 1; x++) {
                if (!footprint[z][x]) continue;
                int ix = x + direction.dx, iz = z + direction.dz;
                int ox = x - direction.dx, oz = z - direction.dz;
                if (interior[iz][ix] && !footprint[oz][ox]
                        && hasStraightGateClearance(footprint, x, z, direction)) {
                    candidates.add(new GateSite(new Cell(x, z), new Cell(ix, iz), direction));
                }
            }
            if (candidates.isEmpty()) continue;
            // Center each gate on its side: pick among the candidates nearest the kingdom center.
            // (Corner notches also produce candidates facing this way, but they sit farther out.)
            int nearest = candidates.stream().mapToInt(g -> distanceToCenter(g.cell)).min().getAsInt();
            List<GateSite> central = candidates.stream()
                    .filter(g -> distanceToCenter(g.cell) <= nearest + 2).toList();
            result.add(central.get(random.nextInt(central.size())));
        }
        return result;
    }

    private static boolean hasStraightGateClearance(boolean[][] footprint, int x, int z, Direction side) {
        boolean horizontalWall = side == Direction.NORTH || side == Direction.SOUTH;
        for (int distance = -2; distance <= 2; distance++) {
            int wallX = x + (horizontalWall ? distance : 0);
            int wallZ = z + (horizontalWall ? 0 : distance);
            if (!isBoundarySide(footprint, wallX, wallZ, side)) return false;
        }
        return true;
    }

    private static boolean isBoundarySide(boolean[][] footprint, int x, int z, Direction side) {
        if (!at(footprint, x, z)) return false;
        return switch (side) {
            case NORTH -> !at(footprint, x, z - 1);
            case EAST -> !at(footprint, x + 1, z);
            case SOUTH -> !at(footprint, x, z + 1);
            case WEST -> !at(footprint, x - 1, z);
        };
    }

    private static int distanceToCenter(Cell cell) { return Math.abs(cell.x - CENTER) + Math.abs(cell.z - CENTER); }

    private static List<Cell> findOrthogonalPath(boolean[][] interior, boolean[][] blocked, Cell start, Cell goal) {
        Cell[][] previous = new Cell[GRID][GRID];
        boolean[][] visited = new boolean[GRID][GRID];
        List<Cell> queue = new ArrayList<>();
        queue.add(start);
        visited[start.z][start.x] = true;
        int[][] directions = {{0, -1}, {1, 0}, {0, 1}, {-1, 0}};
        for (int index = 0; index < queue.size() && !visited[goal.z][goal.x]; index++) {
            Cell current = queue.get(index);
            for (int[] direction : directions) {
                int x = current.x + direction[0], z = current.z + direction[1];
                if (!inGrid(x, z) || visited[z][x] || !interior[z][x] || (blocked[z][x] && !(x == goal.x && z == goal.z))) continue;
                Cell next = new Cell(x, z);
                previous[z][x] = current;
                visited[z][x] = true;
                queue.add(next);
            }
        }
        if (!visited[goal.z][goal.x]) return null;
        List<Cell> path = new ArrayList<>();
        for (Cell current = goal; current != null; current = previous[current.z][current.x]) path.add(current);
        Collections.reverse(path);
        return path;
    }

    private static void addRoad(Collection<Cell> roads, boolean[][] blocked, boolean[][] interior, int x, int z) {
        if (inGrid(x, z) && interior[z][x] && !blocked[z][x]) {
            roads.add(new Cell(x, z));
            blocked[z][x] = true;
        }
    }

    private static List<HouseSite> chooseHouses(boolean[][] interior, boolean[][] blocked, List<Cell> roads,
                                                int count, RandomSource random) {
        List<HouseSite> candidates = new ArrayList<>();
        for (int z = 2; z < GRID - 7; z++) for (int x = 2; x < GRID - 7; x++) {
            int variant = random.nextInt(2);
            Rotation rotation = random.nextInt(4) == 0
                    ? Rotation.values()[random.nextInt(Rotation.values().length)]
                    : bestDoorFacingRotation(x, z, variant, roads);
            boolean rotated = rotation == Rotation.CLOCKWISE_90 || rotation == Rotation.COUNTERCLOCKWISE_90;
            int actualWidth = variant == 0 ? 25 : 24;
            int actualDepth = variant == 0 ? 18 : 15;
            if (rotated) {
                int swap = actualWidth;
                actualWidth = actualDepth;
                actualDepth = swap;
            }
            // Reserve only the tiles the structure actually occupies; the old extra tile on
            // every side created a five-block moat around every house.
            int width = (actualWidth + TILE - 1) / TILE;
            int depth = (actualDepth + TILE - 1) / TILE;
            if (!rectIsFree(interior, blocked, x, z, width, depth)) continue;
            candidates.add(new HouseSite(new Cell(x, z), width, depth, variant, rotation,
                    0, 0));
        }
        List<HouseSite> best = new ArrayList<>();
        java.util.Random shuffleRandom = new java.util.Random(random.nextLong());
        // Keep the densest of several randomized layouts instead of accepting the first fit.
        for (int attempt = 0; attempt < 16 && best.size() < count; attempt++) {
            List<HouseSite> shuffled = new ArrayList<>(candidates);
            Collections.shuffle(shuffled, shuffleRandom);
            List<HouseSite> selected = new ArrayList<>();
            for (HouseSite candidate : shuffled) {
                if (selected.size() == count) break;
                boolean overlaps = selected.stream().anyMatch(other -> housesOverlap(candidate, other));
                if (!overlaps) selected.add(candidate);
            }
            if (selected.size() > best.size()) best = selected;
        }
        return best;
    }

    private static List<FillerSite> chooseFillers(boolean[][] interior, boolean[][] blocked,
                                                  StructureTemplate garden, List<StructureTemplate> planters,
                                                  List<StructureTemplate> trees, RandomSource random) {
        List<FillerSite> selected = new ArrayList<>();
        List<Cell> positions = new ArrayList<>();
        for (int z = 0; z < GRID; z++) for (int x = 0; x < GRID; x++) positions.add(new Cell(x, z));
        java.util.Random shuffleRandom = new java.util.Random(random.nextLong());
        Collections.shuffle(positions, shuffleRandom);

        selected.addAll(placeScatteredTrees(interior, blocked, positions, trees, random, shuffleRandom));

        // Trees go first so smaller gardens and planters cannot consume their larger footprints.
        if (garden != null) {
            FillerShape gardenShape = fillerShape(garden, Rotation.NONE);
            for (Cell cell : positions) {
                if (random.nextInt(4) != 0) continue;
                if (!rectIsFree(interior, blocked, cell.x, cell.z, gardenShape.width, gardenShape.depth)) continue;
                selected.add(new FillerSite(cell, garden, Rotation.NONE));
                markRect(blocked, cell, gardenShape.width, gardenShape.depth, true);
            }
        }

        List<FillerShape> planterShapes = new ArrayList<>();
        for (StructureTemplate planter : planters) {
            planterShapes.add(fillerShape(planter, Rotation.NONE));
            planterShapes.add(fillerShape(planter, Rotation.CLOCKWISE_90));
        }
        if (planterShapes.isEmpty()) return selected;

        Collections.shuffle(positions, shuffleRandom);
        for (Cell cell : positions) {
            List<FillerShape> options = new ArrayList<>(planterShapes);
            Collections.shuffle(options, shuffleRandom);
            for (FillerShape shape : options) {
                if (!rectIsFree(interior, blocked, cell.x, cell.z, shape.width, shape.depth)) continue;
                selected.add(new FillerSite(cell, shape.template, shape.rotation));
                markRect(blocked, cell, shape.width, shape.depth, true);
                break;
            }
        }
        return selected;
    }

    private static List<FillerSite> placeScatteredTrees(boolean[][] interior, boolean[][] blocked,
                                                        List<Cell> positions, List<StructureTemplate> trees,
                                                        RandomSource random, java.util.Random shuffleRandom) {
        List<FillerSite> selected = new ArrayList<>();
        if (trees.isEmpty()) return selected;
        List<StructureTemplate> weightedTrees = new ArrayList<>();
        for (StructureTemplate tree : trees) {
            var size = tree.getSize();
            int weight = size.getX() * size.getZ() <= 80 ? 3 : 1;
            for (int i = 0; i < weight; i++) weightedTrees.add(tree);
        }
        int freeTiles = 0;
        for (int z = 0; z < GRID; z++) for (int x = 0; x < GRID; x++) {
            if (interior[z][x] && !blocked[z][x]) freeTiles++;
        }
        // The small tree template is favored because it can fit more often in leftover lots.
        int target = Math.min(16, Math.max(4, freeTiles / 35));
        List<StructureTemplate> smallTrees = trees.stream()
                .filter(tree -> tree.getSize().getX() * tree.getSize().getZ() <= 80).toList();
        int smallTreeTarget = smallTrees.isEmpty() ? 0 : Math.max(1, (target * 2 + 2) / 3);

        for (int pass = 0; pass < 4 && selected.stream().filter(KingdomGenerator::isSmallTree).count() < smallTreeTarget; pass++) {
            Collections.shuffle(positions, shuffleRandom);
            for (Cell cell : positions) {
                if (selected.stream().filter(KingdomGenerator::isSmallTree).count() >= smallTreeTarget) break;
                List<StructureTemplate> choices = new ArrayList<>(smallTrees);
                Collections.shuffle(choices, shuffleRandom);
                for (StructureTemplate tree : choices) {
                    Rotation rotation = random.nextBoolean() ? Rotation.NONE : Rotation.CLOCKWISE_90;
                    if (tryPlaceTree(interior, blocked, selected, cell, tree, rotation)) break;
                }
            }
        }

        for (int pass = 0; pass < 4 && selected.size() < target; pass++) {
            Collections.shuffle(positions, shuffleRandom);
            for (Cell cell : positions) {
                if (selected.size() >= target) break;
                List<StructureTemplate> choices = new ArrayList<>(weightedTrees);
                Collections.shuffle(choices, shuffleRandom);
                for (StructureTemplate tree : choices) {
                    Rotation rotation = random.nextBoolean() ? Rotation.NONE : Rotation.CLOCKWISE_90;
                    if (tryPlaceTree(interior, blocked, selected, cell, tree, rotation)) break;
                }
            }
        }
        return selected;
    }

    private static boolean isSmallTree(FillerSite site) {
        var size = site.template.getSize();
        return size.getX() * size.getZ() <= 80;
    }

    private static boolean tryPlaceTree(boolean[][] interior, boolean[][] blocked, List<FillerSite> selected,
                                        Cell cell, StructureTemplate tree, Rotation rotation) {
        FillerShape shape = fillerShape(tree, rotation);
        if (!rectIsFree(interior, blocked, cell.x, cell.z, shape.width, shape.depth)) return false;
        boolean tooClose = selected.stream().anyMatch(other -> {
            FillerShape otherShape = fillerShape(other.template, other.rotation);
            int otherCenterX = other.cell.x + otherShape.width / 2;
            int otherCenterZ = other.cell.z + otherShape.depth / 2;
            return Math.abs(cell.x + shape.width / 2 - otherCenterX)
                    + Math.abs(cell.z + shape.depth / 2 - otherCenterZ) < 7;
        });
        if (tooClose) return false;
        selected.add(new FillerSite(cell, tree, rotation));
        markRect(blocked, cell, shape.width, shape.depth, true);
        return true;
    }

    private static FillerShape fillerShape(StructureTemplate template, Rotation rotation) {
        var size = template.getSize();
        boolean quarterTurn = rotation == Rotation.CLOCKWISE_90 || rotation == Rotation.COUNTERCLOCKWISE_90;
        int blocksWide = quarterTurn ? size.getZ() : size.getX();
        int blocksDeep = quarterTurn ? size.getX() : size.getZ();
        int tilesWide = (blocksWide + TILE - 1) / TILE;
        int tilesDeep = (blocksDeep + TILE - 1) / TILE;
        return new FillerShape(template, rotation, tilesWide, tilesDeep);
    }

    private static boolean housesOverlap(HouseSite first, HouseSite second) {
        int firstX = first.cell.x * TILE + first.offsetX;
        int firstZ = first.cell.z * TILE + first.offsetZ;
        int secondX = second.cell.x * TILE + second.offsetX;
        int secondZ = second.cell.z * TILE + second.offsetZ;
        int firstWidth = first.variant == 0 ? 25 : 24;
        int firstDepth = first.variant == 0 ? 18 : 15;
        int secondWidth = second.variant == 0 ? 25 : 24;
        int secondDepth = second.variant == 0 ? 18 : 15;
        if (isQuarterTurn(first.rotation)) {
            int swap = firstWidth; firstWidth = firstDepth; firstDepth = swap;
        }
        if (isQuarterTurn(second.rotation)) {
            int swap = secondWidth; secondWidth = secondDepth; secondDepth = swap;
        }
        return firstX < secondX + secondWidth + HOUSE_CLEARANCE_BLOCKS
                && firstX + firstWidth + HOUSE_CLEARANCE_BLOCKS > secondX
                && firstZ < secondZ + secondDepth + HOUSE_CLEARANCE_BLOCKS
                && firstZ + firstDepth + HOUSE_CLEARANCE_BLOCKS > secondZ;
    }

    private static boolean isQuarterTurn(Rotation rotation) {
        return rotation == Rotation.CLOCKWISE_90 || rotation == Rotation.COUNTERCLOCKWISE_90;
    }

    private static Rotation bestDoorFacingRotation(int x, int z, int variant, List<Cell> roads) {
        Rotation[] rotations = {Rotation.NONE, Rotation.CLOCKWISE_90, Rotation.CLOCKWISE_180,
                Rotation.COUNTERCLOCKWISE_90};
        int defaultSide = variant == 0 ? 2 : 1; // v1 door faces south; v2 door faces east.
        Rotation best = Rotation.NONE;
        int bestDistance = Integer.MAX_VALUE;
        for (int quarterTurns = 0; quarterTurns < rotations.length; quarterTurns++) {
            boolean rotated = (quarterTurns & 1) != 0;
            int baseWidth = variant == 0 ? 25 : 24;
            int baseDepth = variant == 0 ? 18 : 15;
            int width = (rotated ? baseDepth : baseWidth) / TILE;
            int depth = (rotated ? baseWidth : baseDepth) / TILE;
            if ((rotated ? baseDepth : baseWidth) % TILE != 0) width++;
            if ((rotated ? baseWidth : baseDepth) % TILE != 0) depth++;
            int doorSide = (defaultSide + quarterTurns) & 3;
            int distance = roadDistanceToSide(x, z, width, depth, roads, doorSide);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = rotations[quarterTurns];
            }
        }
        return best;
    }

    private static int roadDistanceToSide(int x, int z, int width, int depth, List<Cell> roads, int side) {
        int nearest = Integer.MAX_VALUE;
        for (Cell road : roads) {
            int distance = switch (side) {
                case 0 -> Math.abs(road.z - (z - 1)) + distanceFromSpan(road.x, x, x + width - 1);
                case 1 -> Math.abs(road.x - (x + width)) + distanceFromSpan(road.z, z, z + depth - 1);
                case 2 -> Math.abs(road.z - (z + depth)) + distanceFromSpan(road.x, x, x + width - 1);
                default -> Math.abs(road.x - (x - 1)) + distanceFromSpan(road.z, z, z + depth - 1);
            };
            nearest = Math.min(nearest, distance);
        }
        return nearest;
    }

    private static int distanceFromSpan(int value, int start, int end) {
        return value < start ? start - value : value > end ? value - end : 0;
    }

    private static boolean rectIsFree(boolean[][] interior, boolean[][] blocked, int x, int z, int width, int depth) {
        for (int dz = 0; dz < depth; dz++) for (int dx = 0; dx < width; dx++) {
            if (!inGrid(x + dx, z + dz) || !interior[z + dz][x + dx] || blocked[z + dz][x + dx]) return false;
        }
        return true;
    }

    private static void markFootprintBoundary(boolean[][] blocked, boolean[][] footprint) {
        for (int z = 0; z < GRID; z++) for (int x = 0; x < GRID; x++) {
            if (footprint[z][x] && !erodedCell(footprint, x, z)) blocked[z][x] = true;
        }
    }

    private static boolean erodedCell(boolean[][] mask, int x, int z) {
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            int nx = x + dx, nz = z + dz;
            if (!inGrid(nx, nz) || !mask[nz][nx]) return false;
        }
        return true;
    }

    private static List<CornerPlacement> placeWalls(ServerLevel level, BlockPos center, boolean[][] footprint,
                                                    List<GateSite> gates, StructureTemplate wall,
                                                    StructureTemplate gate, RandomSource random) {
        List<CornerPlacement> corners = new ArrayList<>();
        List<BoundaryEdge> edges = traceBoundary(footprint);
        Map<Vertex, List<BoundaryEdge>> outgoing = new HashMap<>();
        for (BoundaryEdge edge : edges) outgoing.computeIfAbsent(edge.start, ignored -> new ArrayList<>()).add(edge);
        Set<BoundaryEdge> unused = new HashSet<>(edges);
        while (!unused.isEmpty()) {
            BoundaryEdge first = unused.iterator().next();
            List<BoundaryEdge> loop = new ArrayList<>();
            BoundaryEdge current = first;
            while (current != null && unused.remove(current)) {
                loop.add(current);
                if (current.end.equals(first.start)) break;
                current = outgoing.getOrDefault(current.end, List.of()).stream()
                        .filter(unused::contains).findFirst().orElse(null);
            }
            for (BoundaryEdge edge : loop) {
                GateSite gateSite = gateAt(gates, edge.cell.x, edge.cell.z);
                boolean isGate = gateSite != null && gateSite.direction == edge.outward;
                Rotation rotation = edge.direction == EdgeDirection.EAST || edge.direction == EdgeDirection.WEST
                        ? Rotation.CLOCKWISE_90 : Rotation.NONE;
                BlockPos target = boundarySegmentPosition(center, edge.cell, edge.outward);
                if (isGate && (edge.outward == Direction.NORTH || edge.outward == Direction.WEST)) {
                    rotation = rotate180(rotation);
                }
                placeTile(level, isGate ? gate : wall, target, rotation, random);
            }
            for (int i = 0; i < loop.size(); i++) {
                BoundaryEdge edge = loop.get(i);
                BoundaryEdge next = loop.get((i + 1) % loop.size());
                Rotation quadrant = cornerRotation(edge.direction, next.direction);
                if (quadrant != null) {
                    // A left turn on this clockwise loop is a concave (inside) corner.
                    int turn = (next.direction.ordinal() - edge.direction.ordinal() + 4) % 4;
                    boolean innerCorner = turn == 3;
                    // Convex and concave corners both sit in the square where the two wall runs
                    // overlap, which is the quadrant cornerRotation names. A concave corner is
                    // turned around so its open walkway sides join the two walls running into it
                    // and its solid parapet faces the town.
                    Rotation facing = innerCorner ? rotate180(quadrant) : quadrant;
                    // Defer concave and convex corners so both use the same clear-and-place pass.
                    corners.add(new CornerPlacement(cornerPosition(center, edge.end, quadrant), facing));
                }
            }
        }
        return corners;
    }

    private static List<BoundaryEdge> traceBoundary(boolean[][] footprint) {
        List<BoundaryEdge> edges = new ArrayList<>();
        for (int z = 0; z < GRID; z++) for (int x = 0; x < GRID; x++) {
            if (!footprint[z][x]) continue;
            boolean north = !at(footprint, x, z - 1), east = !at(footprint, x + 1, z);
            boolean south = !at(footprint, x, z + 1), west = !at(footprint, x - 1, z);
            Cell cell = new Cell(x, z);
            if (north) edges.add(new BoundaryEdge(new Vertex(x, z), new Vertex(x + 1, z), EdgeDirection.EAST, cell, Direction.NORTH));
            if (east) edges.add(new BoundaryEdge(new Vertex(x + 1, z), new Vertex(x + 1, z + 1), EdgeDirection.SOUTH, cell, Direction.EAST));
            if (south) edges.add(new BoundaryEdge(new Vertex(x + 1, z + 1), new Vertex(x, z + 1), EdgeDirection.WEST, cell, Direction.SOUTH));
            if (west) edges.add(new BoundaryEdge(new Vertex(x, z + 1), new Vertex(x, z), EdgeDirection.NORTH, cell, Direction.WEST));
        }
        return edges;
    }

    private static Rotation cornerRotation(EdgeDirection incoming, EdgeDirection outgoing) {
        if (incoming == EdgeDirection.EAST && outgoing == EdgeDirection.SOUTH) return Rotation.CLOCKWISE_90; // NE
        if (incoming == EdgeDirection.SOUTH && outgoing == EdgeDirection.WEST) return Rotation.CLOCKWISE_180; // SE
        if (incoming == EdgeDirection.WEST && outgoing == EdgeDirection.NORTH) return Rotation.COUNTERCLOCKWISE_90; // SW
        if (incoming == EdgeDirection.NORTH && outgoing == EdgeDirection.EAST) return Rotation.NONE; // NW
        if (incoming == EdgeDirection.EAST && outgoing == EdgeDirection.NORTH) return Rotation.NONE; // NW
        if (incoming == EdgeDirection.NORTH && outgoing == EdgeDirection.WEST) return Rotation.COUNTERCLOCKWISE_90; // SW
        if (incoming == EdgeDirection.WEST && outgoing == EdgeDirection.SOUTH) return Rotation.CLOCKWISE_180; // SE
        if (incoming == EdgeDirection.SOUTH && outgoing == EdgeDirection.EAST) return Rotation.CLOCKWISE_90; // NE
        return null;
    }

    private static Rotation rotate180(Rotation rotation) {
        return switch (rotation) {
            case NONE -> Rotation.CLOCKWISE_180;
            case CLOCKWISE_90 -> Rotation.COUNTERCLOCKWISE_90;
            case CLOCKWISE_180 -> Rotation.NONE;
            case COUNTERCLOCKWISE_90 -> Rotation.CLOCKWISE_90;
        };
    }

    /** Returns the transformed bounding-box minimum for a five-block wall segment. */
    private static BlockPos boundarySegmentPosition(BlockPos center, Cell cell, Direction outward) {
        BlockPos tile = gridWorld(center, cell);
        return switch (outward) {
            // Both wall and gate templates share the same seven-by-five footprint; the thickness stays outside.
            case NORTH -> tile.offset(0, 0, -WALL_THICKNESS);
            case EAST -> tile.offset(TILE, 0, 0);
            case SOUTH -> tile.offset(0, 0, TILE);
            case WEST -> tile.offset(-WALL_THICKNESS, 0, 0);
        };
    }

    /**
     * Returns the bounding-box minimum of the corner square that touches the vertex on its
     * quadrant side (NONE = north-west, then clockwise). That square is exactly where the
     * two {@link #WALL_THICKNESS}-thick wall runs meeting at the vertex overlap.
     */
    private static BlockPos cornerPosition(BlockPos center, Vertex vertex, Rotation quadrant) {
        BlockPos point = vertexWorld(center, vertex);
        return switch (quadrant) {
            case NONE -> point.offset(-WALL_THICKNESS, 0, -WALL_THICKNESS); // NW
            case CLOCKWISE_90 -> point.offset(0, 0, -WALL_THICKNESS); // NE
            case CLOCKWISE_180 -> point; // SE
            case COUNTERCLOCKWISE_90 -> point.offset(-WALL_THICKNESS, 0, 0); // SW
        };
    }

    private static BlockPos vertexWorld(BlockPos center, Vertex vertex) {
        return new BlockPos(center.getX() + (vertex.x - CENTER) * TILE, center.getY(),
                center.getZ() + (vertex.z - CENTER) * TILE);
    }

    private static GateSite gateAt(List<GateSite> gates, int x, int z) {
        for (GateSite site : gates) if (site.cell.x == x && site.cell.z == z) return site;
        return null;
    }

    private static boolean at(boolean[][] mask, int x, int z) { return inGrid(x, z) && mask[z][x]; }
    private static boolean inGrid(int x, int z) { return x >= 0 && z >= 0 && x < GRID && z < GRID; }

    private static void markRect(boolean[][] grid, Cell start, int width, int depth, boolean value) {
        for (int z = start.z; z < start.z + depth; z++) for (int x = start.x; x < start.x + width; x++) {
            if (inGrid(x, z)) grid[z][x] = value;
        }
    }

    private static BlockPos gridWorld(BlockPos center, Cell cell) {
        int x = center.getX() + (cell.x - CENTER) * TILE;
        int z = center.getZ() + (cell.z - CENTER) * TILE;
        return new BlockPos(x, center.getY(), z);
    }

    private static void placeTile(ServerLevel level, StructureTemplate template, BlockPos target,
                                  Rotation rotation, RandomSource random) {
        BlockPos origin = template.getZeroPositionWithTransform(target, net.minecraft.world.level.block.Mirror.NONE, rotation);
        StructurePlaceSettings settings = new StructurePlaceSettings().setRotation(rotation).setIgnoreEntities(false);
        template.placeInWorld(level, origin, target, settings, random, 2);
    }

    private static void clearTemplateVolume(ServerLevel level, StructureTemplate template, BlockPos target,
                                            Rotation rotation) {
        BlockPos origin = template.getZeroPositionWithTransform(target, net.minecraft.world.level.block.Mirror.NONE, rotation);
        var size = template.getSize();
        boolean quarterTurn = rotation == Rotation.CLOCKWISE_90 || rotation == Rotation.COUNTERCLOCKWISE_90;
        int width = quarterTurn ? size.getZ() : size.getX();
        int depth = quarterTurn ? size.getX() : size.getZ();
        // Clear the rotated template bounds so the corner is placed onto a clean volume.
        for (int y = 0; y < size.getY(); y++) {
            for (int z = 0; z < depth; z++) {
                for (int x = 0; x < width; x++) {
                    level.setBlock(origin.offset(x, y, z), Blocks.AIR.defaultBlockState(), 2);
                }
            }
        }
    }

    private record Cell(int x, int z) {}
    private record Vertex(int x, int z) {}
    private record BoundaryEdge(Vertex start, Vertex end, EdgeDirection direction, Cell cell, Direction outward) {}
    private enum EdgeDirection { EAST, SOUTH, WEST, NORTH }
    private record TerrainSample(int y, BlockState surface) {}
    private record TerrainLevel(int y, BlockState surface) {}
    private record HouseSite(Cell cell, int width, int depth, int variant, Rotation rotation, int offsetX, int offsetZ) {}
    private record FillerShape(StructureTemplate template, Rotation rotation, int width, int depth) {}
    private record FillerSite(Cell cell, StructureTemplate template, Rotation rotation) {}
    private record CornerPlacement(BlockPos target, Rotation rotation) {}
    private record Plan(boolean[][] footprint, List<GateSite> gates, Cell castleCell, List<Cell> roads,
                        List<HouseSite> houses, List<FillerSite> fillers) {}
    private record GateSite(Cell cell, Cell inside, Direction direction) {}
    /** The wall side a gate is on; dx/dz step from the gate cell toward the inside of the town. */
    private enum Direction {
        NORTH(0, 1), EAST(-1, 0), SOUTH(0, -1), WEST(1, 0);
        final int dx, dz;
        Direction(int dx, int dz) { this.dx = dx; this.dz = dz; }
    }
}
