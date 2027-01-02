package dev.civilizationsarise.civilization;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Plans a kingdom on a grid of five-block tiles, following kingdom-layout-prototype.html:
 * <ol>
 *   <li>a rounded footprint whose size grows with population;</li>
 *   <li>a wall on every boundary tile (any tile without all eight neighbours inside);</li>
 *   <li>one gate per side, near the middle of that side;</li>
 *   <li>roads from each gate to a central hub, with a single bend where possible;</li>
 *   <li>the castle anywhere clear of the roads, door facing the hub, joined by a branch road;</li>
 *   <li>one-off landmarks near the hub, then houses, with a one-tile margin from roads, walls,
 *       the castle and each other.</li>
 * </ol>
 * Farms, market stands, gardens, trees and planters then fill the open lots. This class uses no Minecraft types,
 * so the layout can be generated and checked without a running game.
 *
 * <p>Sides and quarter turns share one numbering: 0 = north / no rotation, 1 = east / clockwise 90,
 * 2 = south / 180, 3 = west / counter-clockwise 90. Grid x grows east, z grows south.
 */
public final class KingdomLayout {
    public static final int TILE = 5;
    public static final int NORTH = 0, EAST = 1, SOUTH = 2, WEST = 3;

    /**
     * The footprint is drawn on a grid of two-by-two tile blocks and then scaled up, so every
     * straight wall run between corners is at least two tiles (ten blocks) long and the 7x7
     * corner pieces at either end never overlap.
     */
    private static final int COARSE = 2;
    /** The largest {@link Spec#baseSize} the grid has room for. */
    private static final int MAX_BASE_SIZE = 25;
    /** How many coarse cells the footprint grows by from the smallest population to the largest. */
    private static final int COARSE_GROWTH = 3;
    /** Room for the largest footprint (size + growth + 1 random) plus two coarse cells of margin per side. */
    private static final int GRID = COARSE * (MAX_BASE_SIZE + COARSE_GROWTH + 1 + 4);

    /** One house per this many residents, as in the prototype. */
    private static final int RESIDENTS_PER_HOUSE = 5;
    private static final int HOUSE_ATTEMPTS = 12;
    /** One farm per this many residents, for tiers that have farms. */
    private static final int RESIDENTS_PER_FARM = 12;
    /** One market stand per this many residents, for tiers that have them. */
    private static final int RESIDENTS_PER_STAND = 10;
    /** At most this many planters per resident, so small ones do not cover every free tile. */
    private static final double PLANTERS_PER_RESIDENT = 0.6;
    /** Trees up to this many square blocks across (t7tree2, 7x8) count as small. */
    private static final int SMALL_TREE_AREA = 80;
    /** One tree per this many free tiles left after houses: few big trees, many small ones. */
    private static final int FREE_TILES_PER_BIG_TREE = 250;
    private static final int FREE_TILES_PER_SMALL_TREE = 28;
    /** Minimum centre-to-centre spacing between trees, in tiles (taxicab). */
    private static final int BIG_TREE_SPACING = 7;
    private static final int SMALL_TREE_SPACING = 5;

    public record Size(int width, int depth) {}
    public record HouseType(Size size, int doorSide) {}

    /**
     * Block sizes of the templates the layout has to fit. {@code baseSize} is the footprint's width in
     * coarse cells (ten blocks) at the smallest population. Farm, stand and garden may be null.
     */
    public record Spec(int minPopulation, int maxPopulation, int baseSize, Size castle, int castleDoorSide,
                       List<HouseType> houses, List<HouseType> landmarks, Size farm, HouseType stand,
                       List<Size> trees, Size garden, List<Size> planters) {
        public Spec {
            if (baseSize > MAX_BASE_SIZE) throw new IllegalArgumentException("baseSize is over " + MAX_BASE_SIZE);
        }
    }

    public record Cell(int x, int z) {}
    /** A wall (or gate) segment on the given side of a boundary tile. */
    public record WallPiece(Cell cell, int side, boolean gate) {}
    /**
     * A corner piece where two wall runs meet at grid vertex (x, z). The quadrant says which way
     * the corner points (0 NW, 1 NE, 2 SE, 3 SW); inner corners are the concave ones.
     */
    public record Corner(int vertexX, int vertexZ, int quadrant, boolean inner) {}
    public record Gate(Cell cell, Cell inside, int side) {}
    /** A placed template: its top-left tile, which variant, its rotation, and its rotated size in tiles. */
    public record Placement(Cell cell, int variant, int rotation, int widthTiles, int depthTiles) {}
    public enum FillerKind { FARM, STAND, TREE, GARDEN, PLANTER }
    public record Filler(Placement placement, FillerKind kind) {}

    public record Layout(int grid, boolean[][] footprint, boolean[][] interior, List<Gate> gates,
                         List<WallPiece> walls, List<Corner> corners, List<Cell> roads, Cell hub,
                         Placement castle, List<Placement> landmarks, List<Placement> houses, List<Filler> fillers) {}

    private KingdomLayout() {}

    public static int grid() { return GRID; }

    /** Houses needed for this population. */
    public static int housesFor(int population) {
        return (int) Math.ceil(population / (double) RESIDENTS_PER_HOUSE);
    }

    /**
     * Plans up to {@code attempts} footprints and returns the first that houses everyone, or
     * else the one with the most houses. Returns null only if no footprint fit at all.
     */
    public static Layout planBest(Spec spec, int population, Random random, int attempts) {
        Layout best = null;
        for (int attempt = 0; attempt < attempts; attempt++) {
            Layout layout = plan(spec, population, random);
            if (layout == null) continue;
            if (layout.houses.size() >= housesFor(population)) return layout;
            if (best == null || layout.houses.size() > best.houses.size()) best = layout;
        }
        return best;
    }

    /** Plans one layout, or returns null when this random footprint cannot fit every part. */
    public static Layout plan(Spec spec, int population, Random random) {
        Style style = Style.roll(random);
        boolean[][] footprint = footprint(spec, population, style, random);
        boolean[][] interior = erode(footprint);

        List<Gate> gates = new ArrayList<>();
        for (int side = 0; side < 4; side++) {
            Gate gate = findGate(footprint, interior, side, random);
            if (gate == null) return null;
            gates.add(gate);
        }

        Cell hub = findHub(interior, style.hubJitter, random);
        if (hub == null) return null;
        Set<Cell> roads = new LinkedHashSet<>(plaza(interior, hub, style.plazaRadius));
        roads.add(hub);
        Collections.shuffle(gates, random);
        for (Gate gate : gates) {
            roads.add(gate.cell);
            List<Cell> path = connect(interior, roads, gate.inside, gate.cell, hub, Set.of(), style.windingChance, random);
            if (path == null) return null;
            roads.addAll(path);
        }

        Placement castle = placeCastle(spec, interior, roads, hub, random);
        if (castle == null) return null;
        Set<Cell> castleCells = cells(castle);
        List<Cell> branch = connect(interior, roads, doorCell(castle, spec.castleDoorSide), null, hub, castleCells, 0, random);
        if (branch == null) return null;
        roads.addAll(branch);
        addSideStreets(interior, roads, castleCells, style.sideStreets, random);

        List<Cell> roadList = List.copyOf(roads);
        boolean[][] taken = new boolean[GRID][GRID];
        for (Cell road : roadList) taken[road.z][road.x] = true;
        for (Cell cell : castleCells) taken[cell.z][cell.x] = true;
        List<Placement> landmarks = placeLandmarks(spec, interior, taken, roadList, hub, random);
        if (landmarks == null) return null;
        List<Placement> houses = placeHouses(spec, population, interior, taken, roadList, random);
        for (Placement house : houses) mark(taken, house);
        List<Filler> fillers = placeFillers(spec, population, interior, taken, roads, style, random);

        List<WallPiece> walls = new ArrayList<>();
        List<Corner> corners = new ArrayList<>();
        traceWalls(footprint, gates, walls, corners);
        return new Layout(GRID, footprint, interior, gates, walls, corners, roadList, hub, castle, landmarks, houses, fillers);
    }

    // ---- Per-kingdom style -------------------------------------------------------------------

    /**
     * Rolled once per kingdom so no two share a character: the outline's proportions and
     * roundness, where the hub sits, whether there is a paved square, how much the gate roads
     * wander, how many side streets branch off, and how leafy or gardened the lots are.
     */
    private record Style(double aspect, double curve, double wobble, int wobbleA, int wobbleB,
                         int hubJitter, int plazaRadius, double windingChance, int sideStreets,
                         double treeFactor, int gardenOdds) {
        static Style roll(Random r) {
            return new Style(
                    Math.exp((r.nextDouble() * 2 - 1) * Math.log(1.25)), // width:depth 0.8 to 1.25
                    2.4 + r.nextDouble() * 1.8,                          // 2.4 round to 4.2 squarish
                    0.02 + r.nextDouble() * 0.05,                        // how much the edge wobbles
                    2 + r.nextInt(3), 4 + r.nextInt(3),                   // wobble frequencies
                    r.nextInt(6),                                         // hub up to 5 tiles off centre
                    r.nextInt(2) == 0 ? 0 : 1 + r.nextInt(2),             // no square, 3x3 or 5x5
                    r.nextDouble() * 0.75,                                // chance a gate road wanders
                    r.nextInt(7),                                         // 0 to 6 side streets
                    0.6 + r.nextDouble() * 0.9,                           // 0.6x to 1.5x the trees
                    3 + r.nextInt(5));                                    // 1 in 3 to 1 in 7 lots try a garden
        }
    }

    // ---- Footprint ---------------------------------------------------------------------------

    private static boolean[][] footprint(Spec spec, int population, Style style, Random random) {
        int coarseGrid = GRID / COARSE;
        double share = (population - spec.minPopulation) / (double) Math.max(1, spec.maxPopulation - spec.minPopulation);
        int growth = (int) Math.round(Math.max(0.0, Math.min(1.0, share)) * COARSE_GROWTH);
        // Leave two coarse cells clear on every side for the wall overhang and terrain levelling.
        int maxSize = coarseGrid - 4;
        // Stretch one way or the other while keeping about the same area, so the town still fits.
        double size = spec.baseSize + growth + random.nextInt(3) - 1;
        double stretch = Math.sqrt(style.aspect);
        // Rounder outlines lose their corners; grow them a little to keep roughly the same area.
        double roundness = Math.sqrt(0.88 / superellipseArea(style.curve));
        int width = Math.min(maxSize, (int) Math.round(size * stretch * roundness));
        int height = Math.min(maxSize, (int) Math.round(size / stretch * roundness));
        int left = (coarseGrid - width) / 2;
        int top = (coarseGrid - height) / 2;
        double centerX = left + (width - 1) / 2.0;
        double centerZ = top + (height - 1) / 2.0;
        double radiusX = (width - 1) / 2.0;
        double radiusZ = (height - 1) / 2.0;
        // A superellipse: a rounded square whose edge wobbles gently so no two kingdoms match.
        double curve = style.curve;
        double phase = random.nextDouble() * Math.PI * 2.0;

        boolean[][] mask = new boolean[GRID][GRID];
        for (int cz = top; cz < top + height; cz++) {
            for (int cx = left; cx < left + width; cx++) {
                double nx = (cx - centerX) / radiusX;
                double nz = (cz - centerZ) / radiusZ;
                double angle = Math.atan2(nz, nx);
                double rounded = Math.pow(Math.pow(Math.abs(nx), curve) + Math.pow(Math.abs(nz), curve), 1.0 / curve);
                double variation = 1.0 + style.wobble * Math.sin(angle * style.wobbleA + phase)
                        + style.wobble * 0.7 * Math.sin(angle * style.wobbleB - phase);
                if (rounded > variation) continue;
                for (int dz = 0; dz < COARSE; dz++) for (int dx = 0; dx < COARSE; dx++) {
                    mask[cz * COARSE + dz][cx * COARSE + dx] = true;
                }
            }
        }
        return mask;
    }

    /** Share of its bounding square a superellipse |x|^n + |z|^n <= 1 covers (0.785 at n = 2, 1 as n grows). */
    private static double superellipseArea(double n) {
        int steps = 200, inside = 0;
        for (int i = 0; i < steps; i++) for (int j = 0; j < steps; j++) {
            double x = (i + 0.5) / steps, z = (j + 0.5) / steps;
            if (Math.pow(x, n) + Math.pow(z, n) <= 1) inside++;
        }
        return inside / (double) (steps * steps);
    }

    /** Tiles whose eight neighbours are all in the footprint; every other footprint tile is wall. */
    private static boolean[][] erode(boolean[][] footprint) {
        boolean[][] inner = new boolean[GRID][GRID];
        for (int z = 1; z < GRID - 1; z++) for (int x = 1; x < GRID - 1; x++) {
            if (!footprint[z][x]) continue;
            boolean surrounded = true;
            for (int dz = -1; dz <= 1 && surrounded; dz++) for (int dx = -1; dx <= 1; dx++) {
                if (!footprint[z + dz][x + dx]) { surrounded = false; break; }
            }
            inner[z][x] = surrounded;
        }
        return inner;
    }

    // ---- Gates, hub and roads ----------------------------------------------------------------

    private static Gate findGate(boolean[][] footprint, boolean[][] interior, int side, Random random) {
        int[] out = step(side);
        List<Gate> candidates = new ArrayList<>();
        for (int z = 1; z < GRID - 1; z++) for (int x = 1; x < GRID - 1; x++) {
            if (!isBoundary(footprint, x, z, side)) continue;
            int insideX = x - out[0], insideZ = z - out[1];
            if (!interior[insideZ][insideX]) continue;
            // Keep the gate on a straight stretch so no corner piece cuts into it.
            boolean alongX = side == NORTH || side == SOUTH;
            int ax = alongX ? 1 : 0, az = alongX ? 0 : 1;
            if (!isBoundary(footprint, x - ax, z - az, side) || !isBoundary(footprint, x + ax, z + az, side)) continue;
            candidates.add(new Gate(new Cell(x, z), new Cell(insideX, insideZ), side));
        }
        if (candidates.isEmpty()) return null;
        // Like the prototype, prefer the middle of the side, but pick anywhere in the central half
        // of the candidates so gates are not always dead centre.
        double center = GRID / 2.0;
        boolean alongX = side == NORTH || side == SOUTH;
        candidates.sort((a, b) -> Double.compare(
                Math.abs((alongX ? a.cell.x : a.cell.z) + 0.5 - center),
                Math.abs((alongX ? b.cell.x : b.cell.z) + 0.5 - center)));
        return candidates.get(random.nextInt(Math.max(1, Math.min(candidates.size(), candidates.size() / 2))));
    }

    /** A random interior tile within jitter tiles of the one nearest the interior's centre of mass. */
    private static Cell findHub(boolean[][] interior, int jitter, Random random) {
        long sumX = 0, sumZ = 0, count = 0;
        for (int z = 0; z < GRID; z++) for (int x = 0; x < GRID; x++) {
            if (interior[z][x]) { sumX += x; sumZ += z; count++; }
        }
        if (count == 0) return null;
        int centerX = Math.round((float) sumX / count), centerZ = Math.round((float) sumZ / count);
        Cell best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (int z = 0; z < GRID; z++) for (int x = 0; x < GRID; x++) {
            int distance = Math.abs(x - centerX) + Math.abs(z - centerZ);
            if (interior[z][x] && distance < bestDistance) { best = new Cell(x, z); bestDistance = distance; }
        }
        if (best == null || jitter == 0) return best;
        List<Cell> near = new ArrayList<>();
        for (int z = best.z - jitter; z <= best.z + jitter; z++) for (int x = best.x - jitter; x <= best.x + jitter; x++) {
            // Stay a few tiles off the wall so every gate road and a plaza still fit around it.
            if (Math.abs(x - best.x) + Math.abs(z - best.z) <= jitter && clearAround(interior, x, z, 3)) near.add(new Cell(x, z));
        }
        return near.isEmpty() ? best : near.get(random.nextInt(near.size()));
    }

    private static boolean clearAround(boolean[][] interior, int x, int z, int radius) {
        for (int dz = -radius; dz <= radius; dz++) for (int dx = -radius; dx <= radius; dx++) {
            if (!at(interior, x + dx, z + dz)) return false;
        }
        return true;
    }

    /** A paved square of side 2 * radius + 1 around the hub (nothing when radius is 0). */
    private static List<Cell> plaza(boolean[][] interior, Cell hub, int radius) {
        List<Cell> cells = new ArrayList<>();
        for (int z = hub.z - radius; z <= hub.z + radius; z++) for (int x = hub.x - radius; x <= hub.x + radius; x++) {
            if (at(interior, x, z)) cells.add(new Cell(x, z));
        }
        return cells;
    }

    /**
     * A new road from start to the existing road network, ending where it first meets a road.
     * It heads for the hub with a single bend, or sometimes jogs through a random point first
     * for a dog-legged street. A route is only taken if it never runs right alongside another
     * road, which would merge into a double-wide street; otherwise a search finds one that
     * meets the network head-on. {@code from} is the tile the road leaves (a gate), or null.
     * Returns null if no such route exists.
     */
    private static List<Cell> connect(boolean[][] interior, Set<Cell> roads, Cell start, Cell from, Cell hub,
                                      Set<Cell> blocked, double windingChance, Random random) {
        if (roads.contains(start)) return List.of();
        List<List<Cell>> options = new ArrayList<>();
        if (random.nextDouble() < windingChance) {
            int minX = Math.min(start.x, hub.x), maxX = Math.max(start.x, hub.x);
            int minZ = Math.min(start.z, hub.z), maxZ = Math.max(start.z, hub.z);
            for (int i = 0; i < 4; i++) {
                Cell via = new Cell(minX + random.nextInt(maxX - minX + 1), minZ + random.nextInt(maxZ - minZ + 1));
                if (!at(interior, via.x, via.z) || blocked.contains(via) || via.equals(start)) continue;
                List<Cell> first = oneBendPath(interior, start, via, blocked, random.nextBoolean());
                List<Cell> second = oneBendPath(interior, via, hub, blocked, random.nextBoolean());
                if (first == null || second == null) continue;
                List<Cell> path = new ArrayList<>(first);
                path.addAll(second.subList(1, second.size()));
                options.add(path);
            }
        }
        boolean xFirst = random.nextBoolean();
        for (boolean axis : new boolean[]{xFirst, !xFirst}) {
            List<Cell> path = oneBendPath(interior, start, hub, blocked, axis);
            if (path != null) options.add(path);
        }
        for (List<Cell> option : options) {
            List<Cell> joined = untilJoin(option, roads, from);
            if (joined != null) return joined;
        }
        return searchJoin(interior, roads, start, from, blocked, random);
    }

    /**
     * Cuts the path where it reaches an existing road. Returns null if, before then, it touches
     * a road from the side or doubles back alongside itself.
     */
    private static List<Cell> untilJoin(List<Cell> path, Set<Cell> roads, Cell from) {
        List<Cell> kept = new ArrayList<>();
        Set<Cell> own = new HashSet<>();
        for (int i = 0; i < path.size(); i++) {
            Cell cell = path.get(i);
            if (roads.contains(cell)) return kept;
            if (!own.add(cell)) return null;
            Cell previous = i == 0 ? from : path.get(i - 1);
            Cell next = i + 1 < path.size() ? path.get(i + 1) : null;
            for (int side = 0; side < 4; side++) {
                int[] d = step(side);
                Cell neighbour = new Cell(cell.x + d[0], cell.z + d[1]);
                if (neighbour.equals(previous) || neighbour.equals(next)) continue;
                if (roads.contains(neighbour) || own.contains(neighbour)) return null;
            }
            kept.add(cell);
        }
        return null;
    }

    /** Breadth-first search to any road, never passing beside one except to step straight onto it. */
    private static List<Cell> searchJoin(boolean[][] interior, Set<Cell> roads, Cell start, Cell from,
                                         Set<Cell> blocked, Random random) {
        Map<Cell, Cell> previous = new HashMap<>();
        previous.put(start, from);
        List<Cell> queue = new ArrayList<>(List.of(start));
        for (int i = 0; i < queue.size(); i++) {
            Cell current = queue.get(i);
            List<Integer> sides = new ArrayList<>(List.of(0, 1, 2, 3));
            Collections.shuffle(sides, random);
            for (int side : sides) {
                int[] d = step(side);
                Cell next = new Cell(current.x + d[0], current.z + d[1]);
                // Never "join" the tile we came from, such as the gate this road starts at.
                if (next.equals(previous.get(current))) continue;
                if (roads.contains(next)) {
                    // Only join head-on: the tile we come from may touch no other road.
                    if (touchesRoadExcept(current, roads, next, previous.get(current))) continue;
                    List<Cell> path = new ArrayList<>();
                    for (Cell cell = current; cell != null && !cell.equals(from); cell = previous.get(cell)) path.add(cell);
                    Collections.reverse(path);
                    return path;
                }
                if (previous.containsKey(next) || !at(interior, next.x, next.z) || blocked.contains(next)) continue;
                if (touchesRoadExcept(next, roads, new Cell(next.x + d[0], next.z + d[1]), current)) continue;
                previous.put(next, current);
                queue.add(next);
            }
        }
        return null;
    }

    private static boolean touchesRoadExcept(Cell cell, Set<Cell> roads, Cell allowedA, Cell allowedB) {
        for (int side = 0; side < 4; side++) {
            int[] d = step(side);
            Cell neighbour = new Cell(cell.x + d[0], cell.z + d[1]);
            if (neighbour.equals(allowedA) || neighbour.equals(allowedB)) continue;
            if (roads.contains(neighbour)) return true;
        }
        return false;
    }

    /**
     * Straight side streets branching off existing roads. Each stops at the wall, the castle, or
     * where it would run right alongside another road; one that reaches another road joins it.
     */
    private static void addSideStreets(boolean[][] interior, Set<Cell> roads, Set<Cell> castle, int count, Random random) {
        int added = 0;
        for (int attempt = 0; attempt < count * 30 && added < count; attempt++) {
            List<Cell> existing = new ArrayList<>(roads);
            Cell from = existing.get(random.nextInt(existing.size()));
            int direction = random.nextInt(4);
            int[] d = step(direction), side = step((direction + 1) % 4);
            int length = 4 + random.nextInt(11);
            List<Cell> street = new ArrayList<>();
            Cell current = from;
            boolean joined = false;
            for (int i = 0; i < length; i++) {
                Cell next = new Cell(current.x + d[0], current.z + d[1]);
                if (roads.contains(next)) { joined = !street.isEmpty(); break; }
                if (!at(interior, next.x, next.z) || castle.contains(next)) break;
                // Do not run alongside another road (that would make a double-wide street).
                Cell left = new Cell(next.x + side[0], next.z + side[1]);
                Cell right = new Cell(next.x - side[0], next.z - side[1]);
                if (roads.contains(left) || roads.contains(right)) break;
                street.add(next);
                current = next;
            }
            if (street.size() >= 3 || (joined && street.size() >= 2)) {
                roads.addAll(street);
                added++;
            }
        }
    }

    /**
     * An orthogonal road from start to goal over passable tiles, avoiding blocked ones (the goal
     * may be blocked). Prefers one of the two single-bend routes, falling back to a search that
     * winds around obstacles. Returns null if the goal cannot be reached.
     */
    static List<Cell> findPath(boolean[][] passable, Cell start, Cell goal, Set<Cell> blocked, Random random) {
        List<List<Cell>> clean = new ArrayList<>();
        for (boolean xFirst : new boolean[]{true, false}) {
            List<Cell> path = oneBendPath(passable, start, goal, blocked, xFirst);
            if (path != null) clean.add(path);
        }
        if (!clean.isEmpty()) return clean.get(random.nextInt(clean.size()));

        Map<Cell, Cell> previous = new HashMap<>();
        previous.put(start, null);
        List<Cell> queue = new ArrayList<>(List.of(start));
        for (int i = 0; i < queue.size() && !previous.containsKey(goal); i++) {
            Cell current = queue.get(i);
            List<int[]> directions = new ArrayList<>(List.of(step(0), step(1), step(2), step(3)));
            Collections.shuffle(directions, random);
            for (int[] d : directions) {
                Cell next = new Cell(current.x + d[0], current.z + d[1]);
                if (!inGrid(next.x, next.z) || previous.containsKey(next)) continue;
                boolean isGoal = next.equals(goal);
                if (!isGoal && (!passable[next.z][next.x] || blocked.contains(next))) continue;
                previous.put(next, current);
                queue.add(next);
            }
        }
        if (!previous.containsKey(goal)) return null;
        List<Cell> path = new ArrayList<>();
        for (Cell cell = goal; cell != null; cell = previous.get(cell)) path.add(cell);
        Collections.reverse(path);
        return path;
    }

    private static List<Cell> oneBendPath(boolean[][] passable, Cell start, Cell goal, Set<Cell> blocked, boolean xFirst) {
        List<Cell> path = new ArrayList<>(List.of(start));
        int x = start.x, z = start.z;
        for (int leg = 0; leg < 2; leg++) {
            boolean moveX = (leg == 0) == xFirst;
            int target = moveX ? goal.x : goal.z;
            while ((moveX ? x : z) != target) {
                if (moveX) x += Integer.signum(target - x); else z += Integer.signum(target - z);
                Cell cell = new Cell(x, z);
                boolean isGoal = cell.equals(goal);
                if (!isGoal && (!inGrid(x, z) || !passable[z][x] || blocked.contains(cell))) return null;
                path.add(cell);
            }
        }
        return path;
    }

    // ---- Castle ------------------------------------------------------------------------------

    private static Placement placeCastle(Spec spec, boolean[][] interior, Set<Cell> roads, Cell hub, Random random) {
        List<Placement> candidates = new ArrayList<>();
        for (int rotation = 0; rotation < 4; rotation++) {
            int width = tiles(rotated(spec.castle, rotation).width);
            int depth = tiles(rotated(spec.castle, rotation).depth);
            for (int z = 0; z + depth <= GRID; z++) for (int x = 0; x + width <= GRID; x++) {
                Placement castle = new Placement(new Cell(x, z), 0, rotation, width, depth);
                if (!rectIsClear(interior, roads, x, z, width, depth)) continue;
                Cell door = doorCell(castle, spec.castleDoorSide);
                if (!inGrid(door.x, door.z) || !interior[door.z][door.x]) continue;
                // The door must be the castle side that faces the hub.
                int doorDistance = distance(door, hub);
                boolean facesHub = true;
                for (int side = 0; side < 4 && facesHub; side++) {
                    if (distance(sideCell(castle, side), hub) < doorDistance) facesHub = false;
                }
                if (facesHub) candidates.add(castle);
            }
        }
        return candidates.isEmpty() ? null : candidates.get(random.nextInt(candidates.size()));
    }

    private static boolean rectIsClear(boolean[][] interior, Set<Cell> roads, int x, int z, int width, int depth) {
        for (int cz = z; cz < z + depth; cz++) for (int cx = x; cx < x + width; cx++) {
            if (!inGrid(cx, cz) || !interior[cz][cx] || roads.contains(new Cell(cx, cz))) return false;
        }
        return true;
    }

    /** The tile just outside the middle of the template's door side, once rotated. */
    static Cell doorCell(Placement placement, int unrotatedDoorSide) {
        return sideCell(placement, (unrotatedDoorSide + placement.rotation) % 4);
    }

    private static Cell sideCell(Placement p, int side) {
        return switch (side) {
            case NORTH -> new Cell(p.cell.x + p.widthTiles / 2, p.cell.z - 1);
            case EAST -> new Cell(p.cell.x + p.widthTiles, p.cell.z + p.depthTiles / 2);
            case SOUTH -> new Cell(p.cell.x + p.widthTiles / 2, p.cell.z + p.depthTiles);
            default -> new Cell(p.cell.x - 1, p.cell.z + p.depthTiles / 2);
        };
    }

    // ---- Landmarks and houses ----------------------------------------------------------------

    /** One of each landmark on a lot among the closest to the hub, or null if one does not fit. */
    private static List<Placement> placeLandmarks(Spec spec, boolean[][] interior, boolean[][] taken,
                                                  List<Cell> roads, Cell hub, Random random) {
        List<Placement> placed = new ArrayList<>();
        for (int variant = 0; variant < spec.landmarks.size(); variant++) {
            List<Placement> lots = new ArrayList<>();
            for (int z = 0; z < GRID; z++) for (int x = 0; x < GRID; x++) {
                Placement lot = bestLot(spec.landmarks.get(variant), variant, x, z, interior, taken, roads, random);
                if (lot != null) lots.add(lot);
            }
            if (lots.isEmpty()) return null;
            lots.sort((a, b) -> Integer.compare(centerDistance(a, hub), centerDistance(b, hub)));
            Placement chosen = lots.get(random.nextInt(Math.min(8, lots.size())));
            placed.add(chosen);
            mark(taken, chosen);
        }
        return placed;
    }

    private static int centerDistance(Placement p, Cell cell) {
        return distance(new Cell(p.cell.x + p.widthTiles / 2, p.cell.z + p.depthTiles / 2), cell);
    }

    /** The building at this tile, turned so its door is as near a road as it can be; null if the lot is not free. */
    private static Placement bestLot(HouseType type, int variant, int x, int z, boolean[][] interior,
                                     boolean[][] taken, List<Cell> roads, Random random) {
        Placement best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (int rotation = 0; rotation < 4; rotation++) {
            Size size = rotated(type.size, rotation);
            Placement lot = new Placement(new Cell(x, z), variant, rotation, tiles(size.width), tiles(size.depth));
            if (!lotIsFree(interior, taken, lot)) continue;
            int doorDistance = nearestRoad(doorCell(lot, type.doorSide), roads);
            if (doorDistance < bestDistance || (doorDistance == bestDistance && random.nextBoolean())) {
                best = lot;
                bestDistance = doorDistance;
            }
        }
        return best;
    }

    private static List<Placement> placeHouses(Spec spec, int population, boolean[][] interior, boolean[][] taken,
                                               List<Cell> roads, Random random) {
        int wanted = housesFor(population);
        // Every free lot, once per house variant, turned so its door faces the nearest road.
        List<Placement> spots = new ArrayList<>();
        for (int z = 0; z < GRID; z++) for (int x = 0; x < GRID; x++) {
            for (int variant = 0; variant < spec.houses.size(); variant++) {
                Placement best = bestLot(spec.houses.get(variant), variant, x, z, interior, taken, roads, random);
                if (best != null) spots.add(best);
            }
        }

        // Like the prototype, take lots greedily in a random order, keeping the fullest of several
        // tries. Lots that hug the town edge go first so houses pack outward-in instead of leaving
        // unusable slivers against the wall.
        List<Placement> best = List.of();
        for (int attempt = 0; attempt < HOUSE_ATTEMPTS && best.size() < wanted; attempt++) {
            List<Placement> order = new ArrayList<>(spots);
            Collections.shuffle(order, random);
            if (attempt % 2 == 1) order.sort((a, b) -> Integer.compare(edgeDistance(interior, a), edgeDistance(interior, b)));
            List<Placement> chosen = new ArrayList<>();
            boolean[][] used = new boolean[GRID][GRID];
            for (Placement spot : order) {
                if (chosen.size() >= wanted) break;
                if (touches(used, spot)) continue;
                chosen.add(spot);
                // Reserve the house plus a one-tile margin so the next house keeps its distance.
                for (int z = spot.cell.z - 1; z <= spot.cell.z + spot.depthTiles; z++) {
                    for (int x = spot.cell.x - 1; x <= spot.cell.x + spot.widthTiles; x++) {
                        if (inGrid(x, z)) used[z][x] = true;
                    }
                }
            }
            if (chosen.size() > best.size()) best = chosen;
        }
        return best;
    }

    private static boolean touches(boolean[][] used, Placement p) {
        for (int z = p.cell.z; z < p.cell.z + p.depthTiles; z++) {
            for (int x = p.cell.x; x < p.cell.x + p.widthTiles; x++) if (used[z][x]) return true;
        }
        return false;
    }

    /** How many tiles the lot's nearest corner is from a non-interior tile (smaller = nearer the wall). */
    private static int edgeDistance(boolean[][] interior, Placement p) {
        int best = Integer.MAX_VALUE;
        int[][] corners = {{p.cell.x, p.cell.z}, {p.cell.x + p.widthTiles - 1, p.cell.z},
                {p.cell.x, p.cell.z + p.depthTiles - 1}, {p.cell.x + p.widthTiles - 1, p.cell.z + p.depthTiles - 1}};
        for (int[] c : corners) {
            for (int r = 1; r < GRID && r < best; r++) {
                if (!at(interior, c[0] - r, c[1]) || !at(interior, c[0] + r, c[1])
                        || !at(interior, c[0], c[1] - r) || !at(interior, c[0], c[1] + r)) { best = r; break; }
            }
        }
        return best;
    }

    /** The house fits on interior tiles with a one-tile margin clear of roads, walls and the castle. */
    private static boolean lotIsFree(boolean[][] interior, boolean[][] taken, Placement house) {
        for (int z = house.cell.z; z < house.cell.z + house.depthTiles; z++) {
            for (int x = house.cell.x; x < house.cell.x + house.widthTiles; x++) {
                if (!inGrid(x, z) || !interior[z][x]) return false;
            }
        }
        for (int z = house.cell.z - 1; z <= house.cell.z + house.depthTiles; z++) {
            for (int x = house.cell.x - 1; x <= house.cell.x + house.widthTiles; x++) {
                if (!inGrid(x, z) || !interior[z][x] || taken[z][x]) return false;
            }
        }
        return true;
    }

    private static int nearestRoad(Cell door, List<Cell> roads) {
        int nearest = Integer.MAX_VALUE;
        for (Cell road : roads) nearest = Math.min(nearest, distance(door, road));
        return nearest;
    }

    // ---- Farms, stands, gardens, trees and planters -----------------------------------------------------------

    private static List<Filler> placeFillers(Spec spec, int population, boolean[][] interior, boolean[][] taken,
                                             Set<Cell> roads, Style style, Random random) {
        List<Filler> placed = new ArrayList<>();
        List<Cell> positions = new ArrayList<>();
        for (int z = 0; z < GRID; z++) for (int x = 0; x < GRID; x++) positions.add(new Cell(x, z));

        if (spec.stand != null) placeStands(spec.stand, population, interior, taken, roads, positions, placed, random);
        if (spec.farm != null) {
            int wanted = Math.max(1, population / RESIDENTS_PER_FARM);
            Collections.shuffle(positions, random);
            for (Cell cell : positions) {
                if (wanted == 0) break;
                Placement farm = fit(spec.farm, 0, random.nextInt(2), cell, interior, taken);
                if (farm == null) continue;
                placed.add(new Filler(farm, FillerKind.FARM));
                mark(taken, farm);
                wanted--;
            }
        }

        // Order matters: each kind can only use lots the ones before it left. Big trees go in first
        // and widely spaced, then gardens, then many small trees (t7tree2), then planters.
        int free = 0;
        for (int z = 0; z < GRID; z++) for (int x = 0; x < GRID; x++) if (interior[z][x] && !taken[z][x]) free++;
        List<Integer> big = new ArrayList<>(), small = new ArrayList<>();
        for (int i = 0; i < spec.trees.size(); i++) {
            Size size = spec.trees.get(i);
            (size.width * size.depth <= SMALL_TREE_AREA ? small : big).add(i);
        }
        placeTrees(spec, big, Math.max(2, (int) (free * style.treeFactor / FREE_TILES_PER_BIG_TREE)), BIG_TREE_SPACING,
                interior, taken, positions, placed, random);

        if (spec.garden != null) {
            Collections.shuffle(positions, random);
            for (Cell cell : positions) {
                if (random.nextInt(style.gardenOdds) != 0) continue;
                Placement garden = fit(spec.garden, 0, 0, cell, interior, taken);
                if (garden == null) continue;
                placed.add(new Filler(garden, FillerKind.GARDEN));
                mark(taken, garden);
            }
        }

        placeTrees(spec, small, Math.max(8, (int) (free * style.treeFactor / FREE_TILES_PER_SMALL_TREE)), SMALL_TREE_SPACING,
                interior, taken, positions, placed, random);

        if (!spec.planters.isEmpty()) {
            int left = (int) (population * PLANTERS_PER_RESIDENT);
            Collections.shuffle(positions, random);
            for (Cell cell : positions) {
                if (left == 0) break;
                int variant = random.nextInt(spec.planters.size());
                int first = random.nextInt(2);
                for (int r = 0; r < 2; r++) {
                    Placement planter = fit(spec.planters.get(variant), variant, (first + r) % 2, cell, interior, taken);
                    if (planter == null) continue;
                    placed.add(new Filler(planter, FillerKind.PLANTER));
                    mark(taken, planter);
                    left--;
                    break;
                }
            }
        }
        return placed;
    }

    /** Market stands on free tiles right beside a road, open side towards it. */
    private static void placeStands(HouseType stand, int population, boolean[][] interior, boolean[][] taken,
                                    Set<Cell> roads, List<Cell> positions, List<Filler> placed, Random random) {
        int wanted = Math.max(1, population / RESIDENTS_PER_STAND);
        Collections.shuffle(positions, random);
        for (Cell cell : positions) {
            if (wanted == 0) return;
            for (int rotation = 0; rotation < 4; rotation++) {
                Placement spot = fit(stand.size, 0, rotation, cell, interior, taken);
                if (spot == null || !roads.contains(doorCell(spot, stand.doorSide))) continue;
                placed.add(new Filler(spot, FillerKind.STAND));
                mark(taken, spot);
                wanted--;
                break;
            }
        }
    }

    private static Placement fit(Size size, int variant, int rotation, Cell cell, boolean[][] interior, boolean[][] taken) {
        Size turned = rotated(size, rotation);
        Placement placement = new Placement(cell, variant, rotation, tiles(turned.width), tiles(turned.depth));
        for (int z = cell.z; z < cell.z + placement.depthTiles; z++) {
            for (int x = cell.x; x < cell.x + placement.widthTiles; x++) {
                if (!inGrid(x, z) || !interior[z][x] || taken[z][x]) return null;
            }
        }
        return placement;
    }

    /** Places up to target trees from the given variants, at least spacing tiles (centre to centre) from any tree. */
    private static void placeTrees(Spec spec, List<Integer> variants, int target, int spacing, boolean[][] interior,
                                   boolean[][] taken, List<Cell> positions, List<Filler> placed, Random random) {
        if (variants.isEmpty()) return;
        int count = 0;
        for (int pass = 0; pass < 4 && count < target; pass++) {
            Collections.shuffle(positions, random);
            for (Cell cell : positions) {
                if (count >= target) break;
                int variant = variants.get(random.nextInt(variants.size()));
                Placement tree = fit(spec.trees.get(variant), variant, random.nextInt(2), cell, interior, taken);
                if (tree == null || tooCloseToTree(tree, placed, spacing)) continue;
                placed.add(new Filler(tree, FillerKind.TREE));
                mark(taken, tree);
                count++;
            }
        }
    }

    private static boolean tooCloseToTree(Placement tree, List<Filler> placed, int spacing) {
        for (Filler other : placed) {
            if (other.kind != FillerKind.TREE) continue;
            Placement p = other.placement;
            int dx = Math.abs(tree.cell.x + tree.widthTiles / 2 - (p.cell.x + p.widthTiles / 2));
            int dz = Math.abs(tree.cell.z + tree.depthTiles / 2 - (p.cell.z + p.depthTiles / 2));
            if (dx + dz < spacing) return true;
        }
        return false;
    }

    // ---- Walls -------------------------------------------------------------------------------

    private record Edge(int startX, int startZ, int endX, int endZ, int travel, Cell cell, int side) {}

    /**
     * Walks the footprint outline clockwise. Every boundary edge gets a wall piece (a gate where
     * one was chosen), and every change of direction gets a corner piece.
     */
    private static void traceWalls(boolean[][] footprint, List<Gate> gates, List<WallPiece> walls, List<Corner> corners) {
        // Travel directions: 0 east, 1 south, 2 west, 3 north (the outside is on the left).
        List<Edge> edges = new ArrayList<>();
        for (int z = 0; z < GRID; z++) for (int x = 0; x < GRID; x++) {
            if (!footprint[z][x]) continue;
            Cell cell = new Cell(x, z);
            if (!at(footprint, x, z - 1)) edges.add(new Edge(x, z, x + 1, z, 0, cell, NORTH));
            if (!at(footprint, x + 1, z)) edges.add(new Edge(x + 1, z, x + 1, z + 1, 1, cell, EAST));
            if (!at(footprint, x, z + 1)) edges.add(new Edge(x + 1, z + 1, x, z + 1, 2, cell, SOUTH));
            if (!at(footprint, x - 1, z)) edges.add(new Edge(x, z + 1, x, z, 3, cell, WEST));
        }
        Set<Cell> gateCells = new HashSet<>();
        Map<Cell, Integer> gateSides = new HashMap<>();
        for (Gate gate : gates) { gateCells.add(gate.cell); gateSides.put(gate.cell, gate.side); }
        for (Edge edge : edges) {
            boolean gate = gateCells.contains(edge.cell) && gateSides.get(edge.cell) == edge.side;
            walls.add(new WallPiece(edge.cell, edge.side, gate));
        }

        Map<Long, List<Edge>> outgoing = new HashMap<>();
        for (Edge edge : edges) outgoing.computeIfAbsent(vertexKey(edge.startX, edge.startZ), k -> new ArrayList<>()).add(edge);
        Set<Edge> unused = new LinkedHashSet<>(edges);
        while (!unused.isEmpty()) {
            Edge first = unused.iterator().next();
            List<Edge> loop = new ArrayList<>();
            Edge current = first;
            while (current != null && unused.remove(current)) {
                loop.add(current);
                if (current.endX == first.startX && current.endZ == first.startZ) break;
                // Where two loops touch at a vertex, prefer turning right, then straight, as the prototype does.
                Edge next = null;
                int bestRank = Integer.MAX_VALUE;
                for (Edge choice : outgoing.getOrDefault(vertexKey(current.endX, current.endZ), List.of())) {
                    if (!unused.contains(choice)) continue;
                    int turn = (choice.travel - current.travel + 4) % 4;
                    int rank = turn == 1 ? 0 : turn == 0 ? 1 : turn == 3 ? 2 : 3;
                    if (rank < bestRank) { bestRank = rank; next = choice; }
                }
                current = next;
            }
            for (int i = 0; i < loop.size(); i++) {
                Edge edge = loop.get(i);
                Edge next = loop.get((i + 1) % loop.size());
                int turn = (next.travel - edge.travel + 4) % 4;
                if (turn == 0 || turn == 2) continue;
                corners.add(new Corner(edge.endX, edge.endZ, cornerQuadrant(edge.travel, next.travel), turn == 3));
            }
        }
    }

    /** Which way a corner points: 0 NW, 1 NE, 2 SE, 3 SW, for both right (outer) and left (inner) turns. */
    private static int cornerQuadrant(int incoming, int outgoing) {
        // Right turns: east->south NE, south->west SE, west->north SW, north->east NW.
        // Left turns point into the notch: east->north NW, north->west SW, west->south SE, south->east NE.
        int key = incoming * 4 + outgoing;
        return switch (key) {
            case 0 * 4 + 1, 1 * 4 + 0 -> 1;
            case 1 * 4 + 2, 2 * 4 + 1 -> 2;
            case 2 * 4 + 3, 3 * 4 + 2 -> 3;
            default -> 0;
        };
    }

    // ---- Small helpers -----------------------------------------------------------------------

    /** Grid step pointing out of the given side. */
    private static int[] step(int side) {
        return switch (side) {
            case NORTH -> new int[]{0, -1};
            case EAST -> new int[]{1, 0};
            case SOUTH -> new int[]{0, 1};
            default -> new int[]{-1, 0};
        };
    }

    private static boolean isBoundary(boolean[][] footprint, int x, int z, int side) {
        int[] out = step(side);
        return at(footprint, x, z) && !at(footprint, x + out[0], z + out[1]);
    }

    static Size rotated(Size size, int rotation) {
        return rotation % 2 == 0 ? size : new Size(size.depth, size.width);
    }

    static int tiles(int blocks) { return (blocks + TILE - 1) / TILE; }

    private static Set<Cell> cells(Placement p) {
        Set<Cell> cells = new HashSet<>();
        for (int z = p.cell.z; z < p.cell.z + p.depthTiles; z++) {
            for (int x = p.cell.x; x < p.cell.x + p.widthTiles; x++) cells.add(new Cell(x, z));
        }
        return cells;
    }

    private static void mark(boolean[][] grid, Placement p) {
        for (Cell cell : cells(p)) if (inGrid(cell.x, cell.z)) grid[cell.z][cell.x] = true;
    }

    private static int distance(Cell a, Cell b) { return Math.abs(a.x - b.x) + Math.abs(a.z - b.z); }
    private static long vertexKey(int x, int z) { return ((long) x << 32) | (z & 0xffffffffL); }
    private static boolean at(boolean[][] mask, int x, int z) { return inGrid(x, z) && mask[z][x]; }
    private static boolean inGrid(int x, int z) { return x >= 0 && z >= 0 && x < GRID && z < GRID; }
}
