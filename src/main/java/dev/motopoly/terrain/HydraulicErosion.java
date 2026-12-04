package dev.motopoly.terrain;

import java.util.Random;

/**
 * Droplet erosion on a heightmap: each drop runs downhill, picks soil up while it is fast
 * and drops it where it slows, cutting gullies and leaving small fans.
 */
public final class HydraulicErosion {
    private static final int LIFETIME = 30;
    private static final double INERTIA = 0.1;
    private static final double CAPACITY = 3.0;
    private static final double ERODE = 0.25;
    private static final double DEPOSIT = 0.25;
    private static final double EVAPORATE = 0.03;

    private HydraulicErosion() {
    }

    /** Erodes {@code h} (row-major, w x d) in place; {@code fixed} columns never change. */
    public static void erode(double[] h, int w, int d, boolean[] fixed, long seed, int drops) {
        if (w < 3 || d < 3) return;
        Random random = new Random(seed);
        for (int n = 0; n < drops; n++) {
            double x = random.nextDouble() * (w - 1);
            double z = random.nextDouble() * (d - 1);
            double dirX = 0;
            double dirZ = 0;
            double speed = 1;
            double water = 1;
            double soil = 0;
            for (int step = 0; step < LIFETIME; step++) {
                int ix = (int) x;
                int iz = (int) z;
                int i = iz * w + ix;
                double fx = x - ix;
                double fz = z - iz;
                double gx = (h[i + 1] - h[i]) * (1 - fz) + (h[i + w + 1] - h[i + w]) * fz;
                double gz = (h[i + w] - h[i]) * (1 - fx) + (h[i + w + 1] - h[i + 1]) * fx;
                dirX = dirX * INERTIA - gx * (1 - INERTIA);
                dirZ = dirZ * INERTIA - gz * (1 - INERTIA);
                double length = Math.hypot(dirX, dirZ);
                if (length < 1e-6) break;
                dirX /= length;
                dirZ /= length;
                double before = height(h, w, x, z);
                double nx = x + dirX;
                double nz = z + dirZ;
                if (nx < 0 || nz < 0 || nx >= w - 1 || nz >= d - 1) break;
                double drop = height(h, w, nx, nz) - before;
                double capacity = Math.max(-drop, 0.05) * speed * water * CAPACITY;
                double amount;
                if (soil > capacity || drop > 0) {
                    amount = drop > 0 ? Math.min(drop, soil) : (soil - capacity) * DEPOSIT;
                    soil -= amount;
                } else {
                    // Never dig deeper than the step down, or drops would drill pits.
                    amount = -Math.min((capacity - soil) * ERODE, -drop);
                    soil -= amount;
                }
                spread(h, w, fixed, i, fx, fz, amount);
                speed = Math.sqrt(Math.max(0, speed * speed - drop));
                water *= 1 - EVAPORATE;
                x = nx;
                z = nz;
            }
        }
    }

    private static double height(double[] h, int w, double x, double z) {
        int ix = (int) x;
        int iz = (int) z;
        int i = iz * w + ix;
        double fx = x - ix;
        double fz = z - iz;
        return (h[i] * (1 - fx) + h[i + 1] * fx) * (1 - fz) + (h[i + w] * (1 - fx) + h[i + w + 1] * fx) * fz;
    }

    private static void spread(double[] h, int w, boolean[] fixed, int i, double fx, double fz, double amount) {
        add(h, fixed, i, amount * (1 - fx) * (1 - fz));
        add(h, fixed, i + 1, amount * fx * (1 - fz));
        add(h, fixed, i + w, amount * (1 - fx) * fz);
        add(h, fixed, i + w + 1, amount * fx * fz);
    }

    private static void add(double[] h, boolean[] fixed, int i, double amount) {
        if (!fixed[i]) h[i] += amount;
    }
}
