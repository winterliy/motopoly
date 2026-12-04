package dev.motopoly.terrain;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class SolTest {
    private static final int W = 30, D = 24, BAND = 10, M = BAND + 8, FW = W + 2 * M, FD = D + 2 * M;

    private static int[] hills(int base) {
        int[] h = new int[FW * FD];
        for (int z = 0; z < FD; z++) {
            for (int x = 0; x < FW; x++) h[z * FW + x] = base + (int) Math.round(4 * Math.sin(x / 7.0) + 3 * Math.cos(z / 5.0));
        }
        return h;
    }

    private static GeneratePlan plan(Sol sol, int lo, int hi, int band) {
        GenerateParams p = new GenerateParams(lo, hi, Double.NaN, 48, band, 2, 1.0, 99L, -64, 319);
        return TerrainGenerator.plan(hills(70), FW, FD, M, 0, 0, p, hills(80), sol);
    }

    private static void assertZoneWithin(GeneratePlan plan, int lo, int hi) {
        for (int i = 0; i < plan.target().length; i++) {
            if (plan.zone()[i]) assertTrue(plan.target()[i] >= lo && plan.target()[i] <= hi, "zone at " + plan.target()[i]);
        }
    }

    @Test
    void zoneStaysInRangeAndFlatIsFlat() {
        for (Sol sol : new Sol[] {Sol.BLEND, Sol.ERODE, Sol.LEGACY}) {
            assertZoneWithin(plan(sol, 66, 78, BAND), 66, 78);
            assertZoneWithin(plan(sol, 75, 75, BAND), 75, 75);
        }
    }

    @Test
    void sameInputSameGround() {
        for (Sol sol : new Sol[] {Sol.BLEND, Sol.ERODE}) {
            assertArrayEquals(plan(sol, 66, 78, BAND).target(), plan(sol, 66, 78, BAND).target());
        }
    }

    @Test
    void modesDiffer() {
        int[] blend = plan(Sol.BLEND, 66, 78, BAND).target();
        assertFalse(Arrays.equals(blend, plan(Sol.LEGACY, 66, 78, BAND).target()));
        assertFalse(Arrays.equals(blend, plan(Sol.ERODE, 66, 78, BAND).target()));
    }

    @Test
    void bandMeetsOldGroundWithoutAWall() {
        int[] old = hills(70);
        int bw = W + 2 * BAND, bd = D + 2 * BAND, off = M - BAND;
        for (Sol sol : new Sol[] {Sol.BLEND, Sol.ERODE}) {
            int[] t = plan(sol, 74, 74, BAND).target();
            for (int z = 0; z < bd; z++) {
                for (int x = 0; x < bw; x++) {
                    if (x != 0 && z != 0 && x != bw - 1 && z != bd - 1) continue;
                    assertTrue(Math.abs(t[z * bw + x] - old[(z + off) * FW + x + off]) <= 2, sol + " seam at " + x + "," + z);
                }
            }
        }
    }

    @Test
    void betaTakesTheReferenceWhateverTheHeights() {
        int[] t = plan(Sol.BETA, 66, 66, BAND).target();
        int bw = W + 2 * BAND;
        assertEquals(hills(80)[(M + 5) * FW + M + 5], t[(BAND + 5) * bw + BAND + 5]);
        assertTrue(Math.abs(t[0] - hills(70)[(M - BAND) * FW + M - BAND]) <= 1);
    }

    @Test
    void tinySelectionsAndNoBandDoNotThrow() {
        for (Sol sol : new Sol[] {Sol.BLEND, Sol.ERODE, Sol.LEGACY}) {
            GenerateParams p = new GenerateParams(64, 70, Double.NaN, 48, 0, 2, 1.0, 1L, -64, 319);
            TerrainGenerator.plan(new int[9], 3, 3, 1, 0, 0, p, null, sol);
            plan(sol, 66, 78, 0);
        }
    }
}
