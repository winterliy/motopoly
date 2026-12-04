package dev.motopoly.terrain;

import java.util.ArrayList;
import java.util.List;

/**
 * Designs brand-new ground for a selection and blends it into the
 * surrounding landscape.
 *
 * <p>The selection is the generating zone. Whatever is inside it now
 * (buildings, water, holes) is ignored:
 * <ol>
 *   <li><b>Zone.</b> With a single level the whole selection is dead flat at
 *       that Y. With a height range the level rolls between its two ends,
 *       following the large shapes of the vanilla terrain there (or slow
 *       noise), plus small natural bumps; the ground never leaves the range
 *       and keeps to the slope limit.</li>
 *   <li><b>Natural detail</b> (ranges only). Preferably the real thing: the
 *       heightmap the vanilla generator produces for these very coordinates,
 *       high-pass filtered so only the small bumps remain. Without a
 *       reference, low-amplitude octave noise modulated by a slower "erosion"
 *       noise, which is what vanilla plains boil down to.</li>
 *   <li><b>Transition band.</b> A band of {@code edge} columns around the
 *       zone eases from the zone's edge to the existing
 *       terrain along a smoothstep curve: flat where it leaves the zone, flat
 *       where it meets the surroundings, so neither side shows a crease.
 *       With {@code round} the zone's corners are rounded off; those
 *       selection corners belong to the band and keep their own ground
 *       wherever it lies farther out than the band.</li>
 *   <li>Optionally, thermal erosion caps slopes in the band; then everything
 *       is rounded to whole blocks. The zone is pinned: if the band is too
 *       narrow for the climb, the ramp simply gets steeper (several blocks
 *       per column if need be) instead of the zone moving.</li>
 * </ol>
 *
 * <p>Input is the selection plus a margin on every side, wider than the band.
 * Columns beyond the band are never changed; they hold the band's outer end
 * and supply the roughness analysis.
 */
public final class TerrainGenerator {
    // Octave noise rarely reaches its theoretical range; this stretches typical
    // output so `roughness` is close to the real peak deviation in blocks.
    private static final double NOISE_GAIN = 1.6;
    // Blend modes: deepest bite into the selection's edge, its size, and the band relief's strength.
    private static final int MAX_AUTO_WIDTH = 40;
    private static final double MAX_INSET = 7;
    private static final double INSET_SCALE = 13.0;
    private static final double BAND_RELIEF = 3.0;
    private static final double SILT = 0.2;
    private static final long WARP_SALT = 0x1B873593CC9E2D51L;
    // How far (as a share of the band) and over what size the blend front wanders.
    private static final double WARP_STRENGTH = 0.45;
    private static final double WARP_SCALE = 11.0;
    private static final long EROSION_SALT = 0x5DEECE66DL;
    private static final long RANGE_SALT = 0x2545F4914F6CDD1DL;
    // Large vanilla shapes flatter than this inside the selection can't shape a height range.
    private static final double MIN_SHAPE_SPAN = 1.0;
    // Vanilla relief keeps its natural size under rough=auto, within these bounds.
    private static final double AUTO_RELIEF_MIN = 0.4;
    private static final double AUTO_RELIEF_MAX = 2.5;
    // 5x5 median: removes holes and spikes up to two blocks wide, keeps real slopes.
    private static final int DESPIKE_RADIUS = 2;
    // A pinned zone this far outside the ring's cones still rounds to a one-block ramp.
    private static final double FIT_SLACK = 0.5;
    // Columns whose centre lies this close outside a rounded corner still count as zone: smoother outline.
    private static final double ROUND_SLACK = 0.5;

    private TerrainGenerator() {
    }

    /**
     * @param heights surface Y over the expanded grid, row-major; only the margin is read
     * @param fullW   expanded grid width  (selection width  + 2 * margin)
     * @param fullD   expanded grid depth  (selection depth  + 2 * margin)
     * @param margin  margin width on each side, at least 1; the band is at most {@code margin - 1}
     * @param originX world X of the expanded grid's first column
     * @param originZ world Z of the expanded grid's first row
     */
    public static GeneratePlan plan(int[] heights, int fullW, int fullD, int margin,
                                    int originX, int originZ, GenerateParams params) {
        return plan(heights, fullW, fullD, margin, originX, originZ, params, null);
    }

    /**
     * @param reference vanilla-generated surface Y over the same expanded grid,
     *                  used as the source of natural detail; {@code null} falls back to noise
     */
    public static GeneratePlan plan(int[] heights, int fullW, int fullD, int margin,
                                    int originX, int originZ, GenerateParams params, int[] reference) {
        return plan(heights, fullW, fullD, margin, originX, originZ, params, reference, Sol.LEGACY);
    }

    /**
     * Band width the blend modes want: wide enough to climb from the surroundings to the asked
     * heights gently, never narrower than {@code distance}. 0 stays 0.
     */
    public static int blendWidth(int distance, int lowY, int highY, TerrainStats around) {
        if (distance == 0) return 0;
        int rise = Math.max(around.max() - lowY, highY - around.min());
        return Math.max(distance, Math.min(MAX_AUTO_WIDTH, (int) Math.ceil(rise * 1.5)));
    }

    public static GeneratePlan plan(int[] heights, int fullW, int fullD, int margin,
                                    int originX, int originZ, GenerateParams params, int[] reference, Sol sol) {
        if (heights.length != fullW * fullD) {
            throw new IllegalArgumentException("heights must be fullW*fullD");
        }
        if (reference != null && reference.length != fullW * fullD) {
            throw new IllegalArgumentException("reference must be fullW*fullD");
        }
        int w = fullW - 2 * margin;
        int d = fullD - 2 * margin;
        if (margin < 1 || w <= 0 || d <= 0) {
            throw new IllegalArgumentException("need margin >= 1 and a selection of at least 1x1");
        }
        // At least one fixed column must stay beyond the band to hold its outer end.
        int band = Math.min(params.edge(), margin - 1);
        int ring = margin - band;
        // A ravine or cave mouth just outside would otherwise drag the band down into it.
        heights = despikeMargin(heights, fullW, fullD, margin, DESPIKE_RADIUS);

        TerrainStats around = TerrainStats.ofBand(heights, fullW, fullD, margin);
        if (sol == Sol.BETA) {
            if (reference == null) throw new IllegalStateException("beta needs vanilla terrain");
            return seedTerrain(heights, fullW, fullD, margin, band, params, reference, around);
        }

        double[] zone = new double[w * d];
        double roughness = 0;
        boolean vanilla = false;
        boolean blend = sol == Sol.BLEND || sol == Sol.ERODE;
        // Small natural bumps for the band (blend modes): vanilla's, high-pass filtered and scaled to [-1.5, 1.5].
        double[] bumps = null;
        if (blend && reference != null) {
            double[] smooth = lowPass(reference, fullW, fullD, reliefRadius(params.scale()));
            for (int i = 0; i < smooth.length; i++) smooth[i] = reference[i] - smooth[i];
            double size = innerPercentile95(smooth, fullW, fullD, margin);
            if (size > 1e-6) {
                for (int i = 0; i < smooth.length; i++) smooth[i] = clamp(smooth[i] / size, -1.5, 1.5);
                bumps = smooth;
            }
        }
        if (params.isFlat()) {
            java.util.Arrays.fill(zone, params.lowY());
        } else {
            // One blur of the reference feeds both the large shapes and, subtracted, the small bumps.
            double[] hills = reference == null ? null : lowPass(reference, fullW, fullD, reliefRadius(params.scale()));
            double[] relief = null;
            if (hills != null) {
                relief = new double[hills.length];
                for (int i = 0; i < relief.length; i++) relief[i] = reference[i] - hills[i];
            }
            double reliefSize = relief == null ? 0 : innerPercentile95(relief, fullW, fullD, margin);
            vanilla = reliefSize > 1e-6;
            OctaveNoise noise = null;
            OctaveNoise erosion = null;
            if (vanilla) {
                roughness = Double.isNaN(params.roughness())
                        ? clamp(reliefSize, AUTO_RELIEF_MIN, AUTO_RELIEF_MAX) : params.roughness();
            } else {
                roughness = Double.isNaN(params.roughness()) ? autoRoughness(around) : params.roughness();
                noise = new OctaveNoise(params.seed(), 4);
                erosion = new OctaveNoise(params.seed() ^ EROSION_SALT, 2);
            }
            double[] levels = rangeLevels(params.lowY(), params.highY(),
                    hills, fullW, fullD, margin, originX, originZ, params.scale(), params.seed());
            if (blend) softenLevels(levels, params.lowY(), params.highY());
            for (int z = 0; z < d; z++) {
                for (int x = 0; x < w; x++) {
                    double detail;
                    if (vanilla) {
                        detail = roughness * clamp(relief[(z + margin) * fullW + (x + margin)] / reliefSize, -1.5, 1.5);
                    } else {
                        int wx = originX + margin + x;
                        int wz = originZ + margin + z;
                        double n = clamp(noise.sample(wx / params.scale(), wz / params.scale()) * NOISE_GAIN, -1, 1);
                        double e = erosion.sample(wx / (params.scale() * 4), wz / (params.scale() * 4));
                        detail = roughness * (0.35 + 0.65 * smoothstep((e + 1) * 0.5)) * n;
                    }
                    zone[z * w + x] = levels[z * w + x] + detail;
                }
            }
            for (int pass = 0; pass < params.smoothPasses(); pass++) zone = blurZone(zone, w, d);
            for (int i = 0; i < zone.length; i++) zone[i] = clamp(zone[i], params.lowY(), params.highY());
            // Cutting only lowers ground toward a neighbour, so it stays inside the range.
            if (params.maxStep() > 0) capSlopes(zone, w, d, talus(params.maxStep()));
        }

        // The band eases from the zone's nearest edge column to the existing ground.
        // The zone is the selection as a rounded rectangle: the inner rectangle grown by the corner radius.
        double radius = params.cornerRadius(w, d);
        int bw = w + 2 * band;
        int bd = d + 2 * band;
        boolean[] inZone = new boolean[bw * bd];
        double[] field = new double[fullW * fullD];
        for (int i = 0; i < field.length; i++) field[i] = heights[i];
        boolean[] pinned = new boolean[fullW * fullD];
        // Blend modes: the zone's outline columns, and the noise that makes the band's width wander.
        OctaveNoise warp = blend ? new OctaveNoise(params.seed() ^ WARP_SALT, 2) : null;
        // Blend modes also let the band eat unevenly into the selection, so its outline isn't a ruled rectangle.
        double[] inset = new double[w * d];
        boolean[] mask = new boolean[w * d];
        double deepest = blend && band > 0 ? Math.min(MAX_INSET, Math.min(w, d) / 6.0) : 0;
        for (int z = 0; z < d; z++) {
            for (int x = 0; x < w; x++) {
                if (deepest >= 1) {
                    double n = clamp(warp.sample((originX + margin + x) / INSET_SCALE + 57.3,
                            (originZ + margin + z) / INSET_SCALE - 11.9) * NOISE_GAIN, -1, 1);
                    inset[z * w + x] = deepest * (n + 1) / 2;
                }
                int edge = Math.min(Math.min(x, w - 1 - x), Math.min(z, d - 1 - z));
                mask[z * w + x] = inRounded(x, z, w, d, radius) && edge >= Math.floor(inset[z * w + x]);
            }
        }
        List<int[]> outline = blend ? outline(mask, w, d) : null;
        double bumpSize = Double.isNaN(params.roughness())
                ? clamp(BAND_RELIEF * autoRoughness(around), 2.0, 4.5) : params.roughness();
        for (int z = -band; z < d + band; z++) {
            for (int x = -band; x < w + band; x++) {
                int fi = (z + margin) * fullW + (x + margin);
                double px = clamp(x, radius, w - 1 - radius);
                double pz = clamp(z, radius, d - 1 - radius);
                double dist = Math.hypot(x - px, z - pz);
                double gap = dist - radius;
                boolean inSelection = x >= 0 && x < w && z >= 0 && z < d;
                boolean inside = inSelection && (blend ? mask[z * w + x] : gap <= ROUND_SLACK);
                if (inside) {
                    field[fi] = zone[z * w + x];
                    pinned[fi] = true;
                    inZone[(z + band) * bw + (x + band)] = true;
                    continue;
                }
                if (blend && band > 0) {
                    // How deep the zone's edge was pushed in here (the nearest selection column's inset).
                    double in = inset[clampIndex(z, d) * w + clampIndex(x, w)];
                    double out = inSelection
                            ? Math.max(1, in - Math.min(Math.min(x, w - 1 - x), Math.min(z, d - 1 - z)))
                            : Math.max(0, gap) + in;
                    double u = Math.min(1.0, out / (band + in + 1.0));
                    double wx = originX + margin + x;
                    double wz = originZ + margin + z;
                    // The envelope is zero where the band meets the zone and the old ground, so neither seam moves.
                    double envelope = 4 * u * (1 - u);
                    double n = clamp(warp.sample(wx / WARP_SCALE, wz / WARP_SCALE) * NOISE_GAIN, -1, 1);
                    double a = smoothstep(clamp(u + WARP_STRENGTH * envelope * n, 0, 1));
                    double edgeHeight = weightedEdge(zone, outline, w, x, z);
                    double hummock = clamp(warp.sample(wx / 9.0 + 31.7, wz / 9.0 - 17.3) * NOISE_GAIN, -1, 1);
                    double bump = bumps != null ? clamp(0.5 * bumps[fi] + hummock, -1.5, 1.5) : hummock;
                    field[fi] = edgeHeight + (heights[fi] - edgeHeight) * a + bumpSize * envelope * bump;
                    continue;
                }
                // Nearest point on the zone's outline.
                double k = dist > 0 ? radius / dist : 0;
                int cx = clampIndex((int) Math.round(px + (x - px) * k), w);
                int cz = clampIndex((int) Math.round(pz + (z - pz) * k), d);
                double inner = zone[cz * w + cx];
                double t = band == 0 ? 1 : smoothstep(Math.min(1.0, gap / (band + 1.0)));
                field[fi] = inner + (heights[fi] - inner) * t;
            }
        }
        if (sol == Sol.ERODE) {
            erode(field, pinned, fullW, fullD, margin, band, w, d, inZone, params);
        }
        if (params.maxStep() > 0 && band > 0) {
            thermalErosion(field, fullW, fullD, ring, params.maxStep(), pinned);
        }

        int[] target = new int[bw * bd];
        for (int z = 0; z < bd; z++) {
            for (int x = 0; x < bw; x++) {
                int y = (int) Math.round(field[(z + ring) * fullW + (x + ring)]);
                target[z * bw + x] = Math.max(params.minY(), Math.min(params.maxY(), y));
            }
        }
        return new GeneratePlan(target, band, inZone, roughness, around, vanilla);
    }

    /**
     * Vanilla first: the selection takes the terrain the seed makes there ({@code reference}, already
     * bent towards the old ground by vanilla's blender) and the band eases from it into the old ground.
     * Heights, corner rounding and roughness settings don't apply.
     */
    private static GeneratePlan seedTerrain(int[] heights, int fullW, int fullD, int margin, int band,
                                            GenerateParams params, int[] reference, TerrainStats around) {
        int w = fullW - 2 * margin;
        int d = fullD - 2 * margin;
        int bw = w + 2 * band;
        int[] target = new int[bw * (d + 2 * band)];
        boolean[] inZone = new boolean[target.length];
        for (int z = -band; z < d + band; z++) {
            for (int x = -band; x < w + band; x++) {
                int fi = (z + margin) * fullW + (x + margin);
                int i = (z + band) * bw + (x + band);
                double gap = Math.hypot(x - clamp(x, 0, w - 1), z - clamp(z, 0, d - 1));
                inZone[i] = gap == 0;
                double a = smoothstep(Math.min(1, gap / (band + 1.0)));
                int y = (int) Math.round(reference[fi] + (heights[fi] - reference[fi]) * a);
                target[i] = Math.max(params.minY(), Math.min(params.maxY(), y));
            }
        }
        return new GeneratePlan(target, band, inZone, 0, around, true);
    }

    /** Water erosion over the zone (ranges only) and band; the zone stays inside its range. */
    private static void erode(double[] field, boolean[] pinned, int fullW, int fullD, int margin, int band,
                              int w, int d, boolean[] inZone, GenerateParams params) {
        boolean[] fixed = new boolean[field.length];
        java.util.Arrays.fill(fixed, true);
        int cells = 0;
        for (int z = -band; z < d + band; z++) {
            for (int x = -band; x < w + band; x++) {
                int fi = (z + margin) * fullW + (x + margin);
                // A flat zone is a building site: it stays as asked.
                fixed[fi] = params.isFlat() && pinned[fi];
                if (!fixed[fi]) cells++;
            }
        }
        double[] before = field.clone();
        HydraulicErosion.erode(field, fullW, fullD, fixed, params.seed(), cells);
        // Keep the gullies but only a little of the silt: left whole, it fills every hollow dead level.
        for (int i = 0; i < field.length; i++) {
            if (field[i] > before[i]) field[i] = before[i] + (field[i] - before[i]) * SILT;
        }
        for (int z = 0; z < d; z++) {
            for (int x = 0; x < w; x++) {
                int fi = (z + margin) * fullW + (x + margin);
                if (pinned[fi] && !params.isFlat()) field[fi] = squeeze(field[fi], params.lowY(), params.highY());
            }
        }
    }

    /**
     * Brings {@code v} into [lo, hi] by compressing whatever nears or passes an end, so ground eroded
     * past the range keeps its shape instead of being cut off into a flat floor.
     */
    private static double squeeze(double v, int lo, int hi) {
        double knee = (hi - lo) * 0.3;
        if (v < lo + knee) return lo + knee - knee * Math.tanh((lo + knee - v) / knee);
        if (v > hi - knee) return hi - knee + knee * Math.tanh((v - hi + knee) / knee);
        return v;
    }

    /** Zone columns that touch the band: the heights the band blends from. */
    private static List<int[]> outline(boolean[] mask, int w, int d) {
        List<int[]> out = new ArrayList<>();
        for (int z = 0; z < d; z++) {
            for (int x = 0; x < w; x++) {
                if (!mask[z * w + x]) continue;
                if (x == 0 || z == 0 || x == w - 1 || z == d - 1 || !mask[z * w + x - 1] || !mask[z * w + x + 1]
                        || !mask[(z - 1) * w + x] || !mask[(z + 1) * w + x]) {
                    out.add(new int[] {x, z});
                }
            }
        }
        return out;
    }

    private static boolean inRounded(int x, int z, int w, int d, double radius) {
        double px = clamp(x, radius, w - 1 - radius);
        double pz = clamp(z, radius, d - 1 - radius);
        return Math.hypot(x - px, z - pz) - radius <= ROUND_SLACK;
    }

    /**
     * Zone-edge height seen from (x, z): all outline columns, weighted by inverse distance to the fourth,
     * the way vanilla weighs old chunk heights when it blends new terrain into them.
     */
    // ponytail: O(band cells x outline); bucket the outline if huge selections plan too slowly.
    private static double weightedEdge(double[] zone, List<int[]> outline, int w, int x, int z) {
        double sum = 0;
        double weights = 0;
        for (int[] c : outline) {
            double dx = c[0] - x;
            double dz = c[1] - z;
            double d2 = dx * dx + dz * dz;
            double k = 1 / (d2 * d2);
            sum += k * zone[c[1] * w + c[0]];
            weights += k;
        }
        return sum / weights;
    }

    /**
     * Rounds off a linearly stretched range: most ground sits between the two heights and only the
     * strongest shapes approach them, instead of the extremes always being hit exactly.
     */
    private static void softenLevels(double[] levels, int lo, int hi) {
        double mid = (lo + hi) / 2.0;
        double half = (hi - lo) / 2.0;
        for (int i = 0; i < levels.length; i++) {
            levels[i] = mid + half * Math.tanh(1.4 * (levels[i] - mid) / half);
        }
    }

    /**
     * Median filter over the margin only (the selection's own cells are
     * neither changed nor read): narrow ravines, cave mouths, single pillars
     * and the like stop counting as the surroundings' ground level.
     */
    static int[] despikeMargin(int[] heights, int fullW, int fullD, int margin, int radius) {
        int[] out = heights.clone();
        int[] window = new int[(2 * radius + 1) * (2 * radius + 1)];
        for (int z = 0; z < fullD; z++) {
            for (int x = 0; x < fullW; x++) {
                if (isInner(x, z, fullW, fullD, margin)) continue;
                int n = 0;
                for (int dz = -radius; dz <= radius; dz++) {
                    for (int dx = -radius; dx <= radius; dx++) {
                        int xx = x + dx;
                        int zz = z + dz;
                        if (xx < 0 || zz < 0 || xx >= fullW || zz >= fullD || isInner(xx, zz, fullW, fullD, margin)) {
                            continue;
                        }
                        window[n++] = heights[zz * fullW + xx];
                    }
                }
                java.util.Arrays.sort(window, 0, n);
                out[z * fullW + x] = window[n / 2];
            }
        }
        return out;
    }

    private static boolean isInner(int x, int z, int fullW, int fullD, int margin) {
        return x >= margin && x < fullW - margin && z >= margin && z < fullD - margin;
    }

    /** Features wider than about this many blocks count as hills, not bumps. */
    static int reliefRadius(double scale) {
        return (int) Math.max(4, Math.min(24, Math.round(scale / 4)));
    }

    /**
     * High-pass filter: the heightmap minus a blurred copy of itself. What is
     * left are the small natural bumps; mountains, valleys and slopes cancel out.
     */
    static double[] relief(int[] heights, int width, int depth, int radius) {
        double[] smooth = lowPass(heights, width, depth, radius);
        double[] out = new double[heights.length];
        for (int i = 0; i < out.length; i++) out[i] = heights[i] - smooth[i];
        return out;
    }

    /** Blurred heightmap: the hills and valleys without the small bumps. */
    static double[] lowPass(int[] heights, int width, int depth, int radius) {
        double[] smooth = new double[heights.length];
        for (int i = 0; i < heights.length; i++) smooth[i] = heights[i];
        // Three box blurs approximate a Gaussian.
        for (int pass = 0; pass < 3; pass++) {
            smooth = boxBlur(smooth, width, depth, radius, true);
            smooth = boxBlur(smooth, width, depth, radius, false);
        }
        return smooth;
    }

    /**
     * Ground level per selection column for a height range, row-major over the
     * selection: the large vanilla shapes at these coordinates (or slow noise
     * when there are none) stretched so the lowest spot sits at {@code lo} and
     * the highest at {@code hi}.
     *
     * @param hills low-passed reference heightmap over the expanded grid, or {@code null}
     */
    static double[] rangeLevels(int lo, int hi, double[] hills, int fullW, int fullD, int margin,
                                int originX, int originZ, double scale, long seed) {
        int w = fullW - 2 * margin;
        int d = fullD - 2 * margin;
        double[] shape = new double[w * d];
        if (hi == lo) {
            java.util.Arrays.fill(shape, lo);
            return shape;
        }
        if (hills != null) {
            for (int z = 0; z < d; z++) {
                for (int x = 0; x < w; x++) shape[z * w + x] = hills[(z + margin) * fullW + (x + margin)];
            }
        }
        if (hills == null || span(shape) < MIN_SHAPE_SPAN) {
            OctaveNoise noise = new OctaveNoise(seed ^ RANGE_SALT, 3);
            for (int z = 0; z < d; z++) {
                for (int x = 0; x < w; x++) {
                    shape[z * w + x] = noise.sample((originX + margin + x) / scale, (originZ + margin + z) / scale);
                }
            }
        }
        double min = Double.POSITIVE_INFINITY;
        for (double v : shape) min = Math.min(min, v);
        double spread = span(shape);
        for (int i = 0; i < shape.length; i++) {
            double f = spread > 1e-9 ? (shape[i] - min) / spread : 0.5;
            shape[i] = lo + (hi - lo) * f;
        }
        return shape;
    }

    private static double span(double[] values) {
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        for (double v : values) {
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
        return max - min;
    }

    private static double[] boxBlur(double[] src, int width, int depth, int radius, boolean horizontal) {
        double[] out = new double[src.length];
        int lines = horizontal ? depth : width;
        int len = horizontal ? width : depth;
        for (int line = 0; line < lines; line++) {
            double sum = 0;
            // Running sum with clamped edges.
            for (int k = -radius; k <= radius; k++) sum += src[at(line, clampIndex(k, len), width, horizontal)];
            for (int i = 0; i < len; i++) {
                out[at(line, i, width, horizontal)] = sum / (2 * radius + 1);
                sum += src[at(line, clampIndex(i + radius + 1, len), width, horizontal)];
                sum -= src[at(line, clampIndex(i - radius, len), width, horizontal)];
            }
        }
        return out;
    }

    private static int at(int line, int i, int width, boolean horizontal) {
        return horizontal ? line * width + i : i * width + line;
    }

    private static int clampIndex(int i, int len) {
        return i < 0 ? 0 : (i >= len ? len - 1 : i);
    }

    /** 95th percentile of |values| over the selection cells: the relief's typical peak size. */
    static double innerPercentile95(double[] values, int fullW, int fullD, int margin) {
        int w = fullW - 2 * margin;
        int d = fullD - 2 * margin;
        double[] abs = new double[w * d];
        for (int z = 0; z < d; z++) {
            for (int x = 0; x < w; x++) {
                abs[z * w + x] = Math.abs(values[(z + margin) * fullW + (x + margin)]);
            }
        }
        java.util.Arrays.sort(abs);
        return abs[Math.min(abs.length - 1, (int) Math.floor(abs.length * 0.95))];
    }

    /** Slack below the step so rounded heights stay within one step of each other. */
    private static double talus(double maxStep) {
        return Math.max(0.05, maxStep - 0.05);
    }

    /**
     * Cuts cliffs inside the zone alone, looking only at zone neighbours: every
     * cell drops to at most its neighbour plus the talus (a min-plus distance
     * transform; two raster passes are exact on a rectangle).
     */
    static void capSlopes(double[] v, int w, int d, double talus) {
        for (int z = 0; z < d; z++) {
            for (int x = 0; x < w; x++) {
                int i = z * w + x;
                if (x > 0) v[i] = Math.min(v[i], v[i - 1] + talus);
                if (z > 0) v[i] = Math.min(v[i], v[i - w] + talus);
            }
        }
        for (int z = d - 1; z >= 0; z--) {
            for (int x = w - 1; x >= 0; x--) {
                int i = z * w + x;
                if (x < w - 1) v[i] = Math.min(v[i], v[i + 1] + talus);
                if (z < d - 1) v[i] = Math.min(v[i], v[i + w] + talus);
            }
        }
    }

    /**
     * The end state of thermal erosion, solved directly instead of simulated:
     * no two neighbouring columns may differ by more than the talus step.
     * <ol>
     *   <li>The fixed ring bounds every cell to {@code ring ± talus·distance}
     *       (cones grown inward from the boundary), so pits next to high
     *       ground and plateaus above low ground both get a ramp.</li>
     *   <li>Remaining cliffs inside are cut down to the largest slope-limited
     *       surface below them (a min-plus distance transform).</li>
     * </ol>
     * Each step is two raster sweeps (exact for 4-neighbour distance). A little
     * slack keeps rounded heights within one block of each other.
     *
     * <p>{@code pinned} cells (may be {@code null}) keep their height and act
     * as fixed sources like the ring. When the gap between them and the ring
     * is too short for the talus, the talus is relaxed until the climb fits.
     */
    static void thermalErosion(double[] h, int fullW, int fullD, int margin, double maxStep, boolean[] pinned) {
        double talus = talus(maxStep);
        int w = fullW - 2 * margin;
        int d = fullD - 2 * margin;
        double[] upper = new double[h.length];
        double[] lower = new double[h.length];
        if (pinned != null) {
            // Judged at the full step: the slack below the talus is only there for rounding.
            for (int tries = 0; tries < 60 && !pinnedFit(h, upper, lower, fullW, margin, w, d, talus + 0.05, pinned); tries++) {
                talus *= 1.1;
            }
        }
        bounds(h, upper, lower, fullW, margin, w, d, pinned);
        sweep(upper, fullW, margin, w, d, talus, true, pinned);
        sweep(lower, fullW, margin, w, d, -talus, false, pinned);

        for (int round = 0; round < 3; round++) {
            for (int z = margin; z < margin + d; z++) {
                for (int x = margin; x < margin + w; x++) {
                    int i = z * fullW + x;
                    if (pinned != null && pinned[i]) continue;
                    double lo = lower[i];
                    double hi = upper[i];
                    // A boundary steeper than the talus leaves no valid range: split the difference.
                    h[i] = lo > hi ? (lo + hi) / 2 : clamp(h[i], lo, hi);
                }
            }
            sweep(h, fullW, margin, w, d, talus, true, pinned);
        }
    }

    /** Seeds the cone bounds: fixed heights on the ring (and pinned cells), open everywhere else. */
    private static void bounds(double[] h, double[] upper, double[] lower, int fullW, int margin, int w, int d,
                               boolean[] pinned) {
        for (int z = margin - 1; z <= margin + d; z++) {
            for (int x = margin - 1; x <= margin + w; x++) {
                int i = z * fullW + x;
                boolean inner = x >= margin && x < margin + w && z >= margin && z < margin + d;
                boolean open = inner && (pinned == null || !pinned[i]);
                upper[i] = open ? Double.POSITIVE_INFINITY : h[i];
                lower[i] = open ? Double.NEGATIVE_INFINITY : h[i];
            }
        }
    }

    /** Whether every pinned cell lies within the ring's cones at this talus. */
    private static boolean pinnedFit(double[] h, double[] upper, double[] lower, int fullW, int margin, int w, int d,
                                     double talus, boolean[] pinned) {
        bounds(h, upper, lower, fullW, margin, w, d, null);
        sweep(upper, fullW, margin, w, d, talus, true, null);
        sweep(lower, fullW, margin, w, d, -talus, false, null);
        for (int z = margin; z < margin + d; z++) {
            for (int x = margin; x < margin + w; x++) {
                int i = z * fullW + x;
                if (pinned[i] && (h[i] > upper[i] + FIT_SLACK || h[i] < lower[i] - FIT_SLACK)) return false;
            }
        }
        return true;
    }

    /**
     * Raster passes over the selection, reading the ring as fixed:
     * {@code v = min(v, neighbour + step)} when {@code takeMin}, else
     * {@code v = max(v, neighbour + step)}. Two passes are exact for a plain
     * distance transform, but the ring doesn't relay values along itself, so
     * a path like "in from the right, then down" needs another round; repeat
     * forward/backward pairs until nothing changes.
     */
    static void sweep(double[] v, int fullW, int margin, int w, int d, double step, boolean takeMin, boolean[] fixed) {
        for (int round = 0; round < w + d; round++) {
            boolean changed = false;
            for (int z = margin; z < margin + d; z++) {
                for (int x = margin; x < margin + w; x++) {
                    int i = z * fullW + x;
                    if (fixed != null && fixed[i]) continue;
                    double next = pick(v[i], v[i - 1] + step, v[i - fullW] + step, takeMin);
                    if (next != v[i]) {
                        v[i] = next;
                        changed = true;
                    }
                }
            }
            for (int z = margin + d - 1; z >= margin; z--) {
                for (int x = margin + w - 1; x >= margin; x--) {
                    int i = z * fullW + x;
                    if (fixed != null && fixed[i]) continue;
                    double next = pick(v[i], v[i + 1] + step, v[i + fullW] + step, takeMin);
                    if (next != v[i]) {
                        v[i] = next;
                        changed = true;
                    }
                }
            }
            if (!changed) return;
        }
    }

    private static double pick(double a, double b, double c, boolean takeMin) {
        return takeMin ? Math.min(a, Math.min(b, c)) : Math.max(a, Math.max(b, c));
    }

    /** Flat land stays nearly flat; rugged surroundings leave gentle bumps. */
    public static double autoRoughness(TerrainStats stats) {
        return clamp(0.4 + 0.5 * stats.roughness(), 0.4, 2.0);
    }

    /** 1-2-1 blur over the zone alone; columns outside it don't count. */
    private static double[] blurZone(double[] src, int w, int d) {
        double[] out = new double[src.length];
        for (int z = 0; z < d; z++) {
            for (int x = 0; x < w; x++) {
                double sum = 0;
                double weight = 0;
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        int zz = z + dz;
                        if (xx < 0 || zz < 0 || xx >= w || zz >= d) continue;
                        // 1-2-1 kernel: centre 4, edges 2, corners 1
                        double k = (dx == 0 ? 2 : 1) * (dz == 0 ? 2 : 1);
                        sum += src[zz * w + xx] * k;
                        weight += k;
                    }
                }
                out[z * w + x] = sum / weight;
            }
        }
        return out;
    }

    private static double smoothstep(double t) {
        return t * t * (3 - 2 * t);
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
