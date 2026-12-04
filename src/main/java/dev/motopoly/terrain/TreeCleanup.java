package dev.motopoly.terrain;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Finds what is left hanging of trees that generation cut into. */
public final class TreeCleanup {
    /** LEAF means a naturally grown leaf; player-placed leaves count as OTHER. */
    public enum Kind { LOG, LEAF, GROUND, OTHER }

    public interface World {
        Kind at(int x, int y, int z);
    }

    public record Pos(int x, int y, int z) {
    }

    // Natural leaves decay beyond this many steps from a log.
    private static final int LEAF_REACH = 6;
    // Larger than any vanilla tree; anything bigger is left alone.
    private static final int MAX_LOGS = 400;

    private TreeCleanup() {
    }

    /**
     * @param before  the world before the edit
     * @param removed log and natural leaf positions the edit already takes away
     * @return further positions to clear: trunks left in the air and leaves no remaining log holds up
     */
    public static List<Pos> hanging(World before, Set<Pos> removed) {
        Set<Pos> fallen = new HashSet<>();
        Set<Pos> seen = new HashSet<>();
        for (Pos start : removed) {
            for (Pos n : around(start)) {
                if (removed.contains(n) || seen.contains(n) || before.at(n.x, n.y, n.z) != Kind.LOG) continue;
                trunk(before, removed, n, seen, fallen);
            }
        }
        // Leaves near anything removed are candidates; the ones a standing log reaches stay.
        Set<Pos> gone = new HashSet<>(removed);
        gone.addAll(fallen);
        Map<Pos, Integer> candidates = spread(before, gone, gone, LEAF_REACH);
        Set<Pos> logs = new HashSet<>();
        for (Pos leaf : candidates.keySet()) {
            for (int dx = -LEAF_REACH; dx <= LEAF_REACH; dx++) {
                for (int dy = -LEAF_REACH; dy <= LEAF_REACH; dy++) {
                    for (int dz = -LEAF_REACH; dz <= LEAF_REACH; dz++) {
                        if (Math.abs(dx) + Math.abs(dy) + Math.abs(dz) > LEAF_REACH) continue;
                        Pos p = new Pos(leaf.x + dx, leaf.y + dy, leaf.z + dz);
                        if (!gone.contains(p) && before.at(p.x, p.y, p.z) == Kind.LOG) logs.add(p);
                    }
                }
            }
        }
        Map<Pos, Integer> held = spread(before, logs, gone, LEAF_REACH);
        List<Pos> out = new ArrayList<>(fallen);
        for (Pos leaf : candidates.keySet()) {
            if (!held.containsKey(leaf)) out.add(leaf);
        }
        return out;
    }

    public interface Columns {
        boolean touched(int x, int z);
    }

    /**
     * Trees rooted in columns the edit leaves alone stay whole: returns the positions of {@code removed}
     * that belong to them (their logs, and the leaves those logs hold).
     */
    public static Set<Pos> spared(World before, Set<Pos> removed, Columns columns) {
        Set<Pos> logs = new HashSet<>();
        Set<Pos> seen = new HashSet<>();
        for (Pos start : removed) {
            for (Pos n : around(start)) {
                if (seen.contains(n) || before.at(n.x, n.y, n.z) != Kind.LOG) continue;
                List<Pos> tree = new ArrayList<>();
                ArrayDeque<Pos> queue = new ArrayDeque<>(List.of(n));
                seen.add(n);
                boolean rooted = false;
                while (!queue.isEmpty() && tree.size() < MAX_LOGS) {
                    Pos p = queue.poll();
                    tree.add(p);
                    if (!columns.touched(p.x, p.z) && before.at(p.x, p.y - 1, p.z) == Kind.GROUND) rooted = true;
                    for (int dx = -1; dx <= 1; dx++) {
                        for (int dy = -1; dy <= 1; dy++) {
                            for (int dz = -1; dz <= 1; dz++) {
                                Pos next = new Pos(p.x + dx, p.y + dy, p.z + dz);
                                if (before.at(next.x, next.y, next.z) == Kind.LOG && seen.add(next)) queue.add(next);
                            }
                        }
                    }
                }
                if (rooted) logs.addAll(tree);
            }
        }
        Set<Pos> out = new HashSet<>(logs);
        out.addAll(spread(before, logs, Set.of(), LEAF_REACH).keySet());
        out.retainAll(removed);
        return out;
    }

    /** One connected set of logs; it falls if it no longer stands on ground and carries natural leaves. */
    private static void trunk(World world, Set<Pos> removed, Pos start, Set<Pos> seen, Set<Pos> fallen) {
        List<Pos> logs = new ArrayList<>();
        ArrayDeque<Pos> queue = new ArrayDeque<>(List.of(start));
        seen.add(start);
        boolean standing = false;
        boolean leafy = false;
        while (!queue.isEmpty() && logs.size() < MAX_LOGS) {
            Pos p = queue.poll();
            logs.add(p);
            Pos below = new Pos(p.x, p.y - 1, p.z);
            if (!removed.contains(below) && world.at(below.x, below.y, below.z) == Kind.GROUND) standing = true;
            // Branches join diagonally, as on acacias.
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        Pos n = new Pos(p.x + dx, p.y + dy, p.z + dz);
                        Kind kind = world.at(n.x, n.y, n.z);
                        if (kind == Kind.LEAF) leafy = true;
                        if (kind == Kind.LOG && !removed.contains(n) && seen.add(n)) queue.add(n);
                    }
                }
            }
        }
        // Logs without natural leaves are someone's building.
        if (!standing && leafy && queue.isEmpty()) fallen.addAll(logs);
    }

    /** Natural leaves reachable from {@code sources} within {@code reach} steps, skipping {@code gone}. */
    private static Map<Pos, Integer> spread(World world, Set<Pos> sources, Set<Pos> gone, int reach) {
        Map<Pos, Integer> steps = new HashMap<>();
        ArrayDeque<Pos> queue = new ArrayDeque<>(sources);
        while (!queue.isEmpty()) {
            Pos p = queue.poll();
            int next = steps.getOrDefault(p, 0) + 1;
            if (next > reach) continue;
            for (Pos n : around(p)) {
                if (gone.contains(n) || steps.containsKey(n) || world.at(n.x, n.y, n.z) != Kind.LEAF) continue;
                steps.put(n, next);
                queue.add(n);
            }
        }
        return steps;
    }

    private static List<Pos> around(Pos p) {
        return List.of(new Pos(p.x + 1, p.y, p.z), new Pos(p.x - 1, p.y, p.z), new Pos(p.x, p.y + 1, p.z),
                new Pos(p.x, p.y - 1, p.z), new Pos(p.x, p.y, p.z + 1), new Pos(p.x, p.y, p.z - 1));
    }
}
