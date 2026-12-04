package dev.motopoly.terrain;

/** Generation method, chosen with {@code //sol}. */
public enum Sol {
    BLEND("1"), ERODE("2"), LEGACY("legacy"), BETA("beta");

    private final String id;

    Sol(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    /** The method named {@code id}, or {@code null}. */
    public static Sol of(String id) {
        for (Sol sol : values()) {
            if (sol.id.equalsIgnoreCase(id)) return sol;
        }
        return null;
    }
}
