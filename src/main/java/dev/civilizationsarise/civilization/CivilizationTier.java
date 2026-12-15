package dev.civilizationsarise.civilization;

public enum CivilizationTier {
    I(1, "I"),
    II(2, "II"),
    III(3, "III"),
    IV(4, "IV"),
    V(5, "V"),
    VI(6, "VI"),
    VII(7, "VII");

    private final int level;
    private final String numeral;

    CivilizationTier(int level, String numeral) {
        this.level = level;
        this.numeral = numeral;
    }

    public int level() {
        return level;
    }

    public String numeral() {
        return numeral;
    }

    public static CivilizationTier fromLevel(int level) {
        int boundedLevel = Math.max(1, Math.min(level, values().length));
        return values()[boundedLevel - 1];
    }
}
