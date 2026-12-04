package dev.motopoly.terrain;

import dev.motopoly.terrain.TreeCleanup.Kind;
import dev.motopoly.terrain.TreeCleanup.Pos;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class TreeCleanupTest {
    private final Map<Pos, Kind> blocks = new HashMap<>();

    private Pos put(int x, int y, int z, Kind kind) {
        Pos p = new Pos(x, y, z);
        blocks.put(p, kind);
        return p;
    }

    private Set<Pos> hanging(Pos... removed) {
        return new HashSet<>(TreeCleanup.hanging((x, y, z) -> blocks.getOrDefault(new Pos(x, y, z), Kind.OTHER),
                Set.of(removed)));
    }

    @Test
    void cutTrunkTakesItsTopAndCanopy() {
        put(0, 0, 0, Kind.GROUND);
        Pos foot = put(0, 1, 0, Kind.LOG);
        Pos top = put(0, 2, 0, Kind.LOG);
        Pos leaf = put(1, 2, 0, Kind.LEAF);
        Pos far = put(2, 2, 0, Kind.LEAF);
        assertEquals(Set.of(top, leaf, far), hanging(foot));
    }

    @Test
    void neighbourTreeKeepsItsOwnLeaves() {
        put(0, 0, 0, Kind.GROUND);
        Pos foot = put(0, 1, 0, Kind.LOG);
        Pos own = put(1, 1, 0, Kind.LEAF);
        put(3, 0, 0, Kind.GROUND);
        put(3, 1, 0, Kind.LOG);
        put(2, 1, 0, Kind.LEAF);
        // Both leaves still reach the standing log at x=3.
        assertTrue(hanging(foot).isEmpty(), "held leaves stay: " + own);
    }

    @Test
    void treeRootedOutsideTheEditKeepsItsCrown() {
        put(0, 0, 0, Kind.GROUND);
        put(0, 1, 0, Kind.LOG);
        Pos overhang = put(1, 1, 0, Kind.LEAF);
        Set<Pos> spared = TreeCleanup.spared((x, y, z) -> blocks.getOrDefault(new Pos(x, y, z), Kind.OTHER),
                Set.of(overhang), (x, z) -> x == 1);
        assertEquals(Set.of(overhang), spared);
    }

    @Test
    void logsWithoutLeavesAreABuilding() {
        Pos cut = put(0, 1, 0, Kind.LOG);
        put(0, 2, 0, Kind.LOG);
        assertTrue(hanging(cut).isEmpty());
    }
}
