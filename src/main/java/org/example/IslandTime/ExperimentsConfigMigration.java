package org.example.islandtime;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * "Hide Tooltips In Superpairs" used to be one switch. It is now three (XP cards, power-ups, everything else), so a
 * saved config that had it on is carried over as all three on, which hides exactly what it hid before.
 */
final class ExperimentsConfigMigration {
    private static final String LEGACY = "hideTooltipsSuperpairs";
    private static final String[] NEW = {
            "hideTooltipsSuperpairsXp", "hideTooltipsSuperpairsPowerups", "hideTooltipsSuperpairsOther"};

    private ExperimentsConfigMigration() {
    }

    /**
     * Turns the old switch into the new ones, unless the config already has any of them.
     *
     * @return whether anything was changed
     */
    static boolean apply(JsonObject root) {
        if (root == null) return false;
        JsonElement experiments = root.get("experiments");
        if (experiments == null || !experiments.isJsonObject()) return false;

        JsonObject settings = experiments.getAsJsonObject();
        JsonElement legacy = settings.get(LEGACY);
        if (legacy == null || !legacy.isJsonPrimitive() || !legacy.getAsJsonPrimitive().isBoolean()) return false;
        for (String name : NEW) {
            if (settings.has(name)) return false;
        }

        if (legacy.getAsBoolean()) {
            for (String name : NEW) settings.addProperty(name, true);
        }
        settings.remove(LEGACY);
        return true;
    }
}
