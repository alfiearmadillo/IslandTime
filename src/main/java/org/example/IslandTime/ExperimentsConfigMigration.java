package org.example.islandtime;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * The Superpairs "hide tooltips" setting has been split up twice. It started as one switch
 * ({@code hideTooltipsSuperpairs}), became XP / power-up / other, and then gained a switch for tiles that are
 * not revealed yet, which used to count as "other". Each step carries the old choice over so that exactly the
 * same tooltips stay hidden.
 */
final class ExperimentsConfigMigration {
    private static final String LEGACY = "hideTooltipsSuperpairs";
    private static final String XP = "hideTooltipsSuperpairsXp";
    private static final String POWERUPS = "hideTooltipsSuperpairsPowerups";
    private static final String UNREVEALED = "hideTooltipsSuperpairsUnrevealed";
    private static final String OTHER = "hideTooltipsSuperpairsOther";

    private ExperimentsConfigMigration() {
    }

    /**
     * Carries the old switches over to the current ones, leaving alone anything the config already has.
     *
     * @return whether anything was changed
     */
    static boolean apply(JsonObject root) {
        if (root == null) return false;
        JsonElement experiments = root.get("experiments");
        if (experiments == null || !experiments.isJsonObject()) return false;
        JsonObject settings = experiments.getAsJsonObject();

        boolean changed = false;
        JsonElement legacy = settings.get(LEGACY);
        if (legacy != null) {
            if (!settings.has(XP) && !settings.has(POWERUPS) && !settings.has(OTHER) && !settings.has(UNREVEALED)
                    && legacy.isJsonPrimitive() && legacy.getAsJsonPrimitive().isBoolean() && legacy.getAsBoolean()) {
                for (String name : new String[]{XP, POWERUPS, UNREVEALED, OTHER}) settings.addProperty(name, true);
            }
            settings.remove(LEGACY);
            changed = true;
        }

        // Tiles that are not revealed yet used to be hidden by "other"
        JsonElement other = settings.get(OTHER);
        if (other != null && !settings.has(UNREVEALED) && other.isJsonPrimitive()
                && other.getAsJsonPrimitive().isBoolean() && other.getAsBoolean()) {
            settings.addProperty(UNREVEALED, true);
            changed = true;
        }
        return changed;
    }
}
