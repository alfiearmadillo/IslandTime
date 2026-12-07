package org.example.islandtime;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Manages a persistent list of highlight entries stored as JSON.
 * Each entry has its own block or entity target, color, range, through-walls toggle, and enabled state.
 */
public class BlockHighlightManager {

    private static final Path CONFIG_FILE = Paths.get("config/IslandTime/block_highlights.json");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type LIST_TYPE = new TypeToken<List<HighlightEntry>>() {}.getType();

    private static List<HighlightEntry> entries = new ArrayList<>();

    /**
     * A single highlight entry. The target can be:
     * - A block ID like "diamond_ore" or "minecraft:diamond_ore"
     * - An entity ID prefixed with "entity:" like "entity:item_frame" or "entity:armor_stand"
     *   (any registered entity type is supported)
     * - An entity with a name filter like "entity:armor_stand[name=Sparkling Critter]", or just a
     *   name filter for any entity type like "entity:*[name=Sparkling Critter]". The name filter is a
     *   case-insensitive "contains" match against the entity's name (formatting codes ignored).
     * - Worn item filters after an entity target, like "entity:*[head=skull:HASH]" or
     *   "entity:zombie[chest=item:iron_chestplate]". The slot is head, chest, legs, feet, mainhand or
     *   offhand and the value is "skull:HASH", "sb:SKYBLOCK_ID" or "item:ITEM_ID"; every filter has to match.
     * - A skull texture hash prefixed with "skull:" like "skull:abc123..."
     * - A SkyBlock item ID prefixed with "sb:" like "sb:DITTO_SKULL"
     *
     * By default IDs and names must match exactly. With {@link #isPartialMatch() partial matching} the
     * target only has to be contained in the ID (block ID, entity type ID, SkyBlock ID or skull hash)
     * or entity name instead, e.g. "d" matches every block with a d in its ID and "entity:ca" matches
     * every entity type with "ca" in its ID.
     */
    public static class HighlightEntry {
        public String target;       // block/entity ID, "skull:TEXTURE_HASH", or "sb:SKYBLOCK_ID"
        public String color;        // hex "#rrggbb" or named color
        public int range = 48;      // scan range in blocks
        public boolean throughWalls = true;
        public boolean enabled = true;
        public int intensity = 50;  // 0-100
        public String area = "";    // SkyBlock area name (empty = show everywhere)
        /**
         * Match IDs and names by "contains" instead of exactly. Null in entries saved before this
         * option existed: those keep their old behaviour (entity name filters always matched by
         * "contains", everything else exactly), see {@link #isPartialMatch()}.
         */
        public Boolean partialMatch;
        /** Entities with no hitbox (zero size) get a 1 block box so they can be seen. */
        public boolean minSizeBox = false;
        /**
         * Outline the block or entity this entry matches while the player is aiming at it within hit range.
         * Has its own color and intensity, and works even when the highlight itself is switched off (intensity 0).
         */
        public boolean hitbox = false;
        /** Hitbox outline color; empty uses the highlight color. */
        public String hitboxColor = "";
        public int hitboxIntensity = 90; // 0-100
        /** Keep highlighting living entities that are at 0 HP (dying, in their death animation). */
        public boolean showAtZeroHp = false;

        public HighlightEntry() {}

        public HighlightEntry(String target, String color) {
            this.target = target;
            this.color = color;
            this.partialMatch = Boolean.FALSE;
        }

        /** Returns true if the hitbox outline is on and visible. */
        public boolean wantsHitbox() {
            return hitbox && hitboxIntensity > 0;
        }

        /** Returns true if the entry draws anything at all: the highlight or the hitbox outline. */
        public boolean isActive() {
            return enabled && (intensity > 0 || wantsHitbox());
        }

        /**
         * Returns true if the partial match toggle counts as on for this entry. For entries saved
         * before the option existed that is the case when they have an entity name filter.
         */
        public boolean isPartialMatch() {
            if (partialMatch != null) return partialMatch;
            return getEntityNameFilter() != null;
        }

        /**
         * Returns true if block, entity type, SkyBlock and skull IDs are matched by "contains".
         * Entries saved before the option existed always matched IDs exactly.
         */
        public boolean isPartialIds() {
            return partialMatch != null && partialMatch;
        }

        /**
         * Returns true if entity names are matched by "contains" instead of exactly. Entries saved
         * before the option existed always matched names by "contains".
         */
        public boolean isPartialNames() {
            return partialMatch == null || partialMatch;
        }

        /**
         * Returns true if this entry targets a skull by texture hash.
         */
        public boolean isSkullTarget() {
            return target != null && target.startsWith("skull:");
        }

        /**
         * Returns true if this entry targets a SkyBlock custom item ID.
         */
        public boolean isSkyBlockTarget() {
            return target != null && target.startsWith("sb:");
        }

        /**
         * Returns true if this entry explicitly targets an entity type.
         */
        public boolean isEntityTarget() {
            return target != null && target.startsWith("entity:");
        }

        /**
         * Returns the entity ID (without the "entity:" prefix), or null for other targets.
         */
        public String getEntityId() {
            if (!isEntityTarget()) return null;
            return target.substring(7);
        }

        /**
         * Returns the entity type ID of an entity target, ignoring any name filter.
         * Returns null for non-entity targets and for name-only targets ("entity:*[name=...]").
         */
        public String getEntityTypeId() {
            return isEntityTarget() ? parseEntityTypeId(getEntityId()) : null;
        }

        /**
         * Returns the entity name filter of an entity target ("entity:TYPE[name=TEXT]"),
         * or null if there is none.
         */
        public String getEntityNameFilter() {
            return isEntityTarget() ? parseEntityNameFilter(getEntityId()) : null;
        }

        /**
         * Returns the worn item filters of an entity target ("entity:TYPE[head=skull:HASH]"),
         * empty if there are none.
         */
        public List<WornFilter> getWornFilters() {
            return isEntityTarget() ? parseWornFilters(getEntityId()) : List.of();
        }

        /**
         * Returns the skull texture hash (without the "skull:" prefix).
         */
        public String getSkullHash() {
            if (!isSkullTarget()) return null;
            return target.substring(6);
        }

        /**
         * Returns the SkyBlock item ID (without the "sb:" prefix).
         */
        public String getSkyBlockId() {
            if (!isSkyBlockTarget()) return null;
            return target.substring(3);
        }

        /**
         * Returns the block ID (with minecraft: prefix if needed).
         * Returns null for entity, skull, and skyblock targets.
         */
        public String getBlockId() {
            if (isEntityTarget() || isSkullTarget() || isSkyBlockTarget()) return null;
            if (target == null) return null;
            String normalized = target.trim().toLowerCase();
            if (!normalized.contains(":")) {
                normalized = "minecraft:" + normalized;
            }
            return normalized;
        }

        /**
         * Returns a short display name for this entry.
         */
        public String getDisplayName() {
            if (isSkullTarget()) {
                String hash = getSkullHash();
                if (hash.length() > 24) {
                    return "skull:" + hash.substring(0, 24) + "...";
                }
                return target;
            }
            if (isSkyBlockTarget()) {
                return target;
            }
            return target != null ? target : "(empty)";
        }
    }

    /** The slots a worn item filter can name. */
    private static final Pattern WORN_GROUP = Pattern.compile(
            "\\[(head|chest|legs|feet|mainhand|offhand)=([^\\]]*)\\]\\s*$", Pattern.CASE_INSENSITIVE);

    /**
     * A filter on an item an entity wears or holds: "[head=skull:HASH]", "[chest=item:iron_chestplate]",
     * "[mainhand=sb:ASPECT_OF_THE_END]". An entity matches when the item in the slot does.
     *
     * @param slot head, chest, legs, feet, mainhand or offhand
     * @param kind what the text is: a skull texture hash, a SkyBlock item ID or a registry item ID
     * @param text the hash or ID
     */
    public record WornFilter(String slot, Kind kind, String text) {
        public enum Kind { SKULL, SKYBLOCK, ITEM }

        /** The filter as it is written in a target, like "[head=skull:HASH]". */
        public String toSpec() {
            String prefix = switch (kind) {
                case SKULL -> "skull:";
                case SKYBLOCK -> "sb:";
                case ITEM -> "item:";
            };
            return "[" + slot + "=" + prefix + text + "]";
        }
    }

    /** The parts of an entity spec once its worn item filters are taken off the end. */
    private record SplitSpec(String base, List<WornFilter> filters, boolean valid) {}

    /**
     * Parses one worn item filter, or returns null if the slot is unknown or the value is empty.
     * The value is "skull:HASH", "sb:ID" or "item:ID"; a bare ID counts as an item ID.
     */
    public static WornFilter parseWornFilter(String slot, String value) {
        if (slot == null || value == null) return null;
        String slotName = slot.trim().toLowerCase(Locale.ROOT);
        if (ItemIdentity.slotOf(slotName) == null) return null;
        String text = value.trim();
        String lower = text.toLowerCase(Locale.ROOT);
        WornFilter.Kind kind = WornFilter.Kind.ITEM;
        if (lower.startsWith("skull:")) {
            kind = WornFilter.Kind.SKULL;
            text = text.substring(6).trim();
        } else if (lower.startsWith("sb:")) {
            kind = WornFilter.Kind.SKYBLOCK;
            text = text.substring(3).trim();
        } else if (lower.startsWith("item:")) {
            text = text.substring(5).trim();
        }
        return text.isEmpty() ? null : new WornFilter(slotName, kind, text);
    }

    /** Splits the worn item filters ("[head=...]" groups) off the end of an entity spec. */
    private static SplitSpec splitWorn(String entitySpec) {
        String base = entitySpec == null ? "" : entitySpec.trim();
        LinkedList<WornFilter> filters = new LinkedList<>();
        boolean valid = true;
        Matcher matcher;
        while ((matcher = WORN_GROUP.matcher(base)).find()) {
            WornFilter filter = parseWornFilter(matcher.group(1), matcher.group(2));
            if (filter == null) valid = false; else filters.addFirst(filter);
            base = base.substring(0, matcher.start()).trim();
        }
        return new SplitSpec(base, List.copyOf(filters), valid);
    }

    /** Returns the worn item filters of an entity spec, in the order they were written. */
    public static List<WornFilter> parseWornFilters(String entitySpec) {
        return splitWorn(entitySpec).filters();
    }

    /**
     * Returns the entity type part of an entity spec ("TYPE", "TYPE[name=TEXT]", "*[name=TEXT]" or
     * "TYPE[head=skull:HASH]"), or null if the spec has no type (empty or "*").
     */
    public static String parseEntityTypeId(String entitySpec) {
        if (entitySpec == null) return null;
        String base = splitWorn(entitySpec).base();
        int bracket = base.indexOf('[');
        String type = (bracket >= 0 ? base.substring(0, bracket) : base).trim();
        return type.isEmpty() || type.equals("*") ? null : type;
    }

    /**
     * Returns the name filter of an entity spec ("TYPE[name=TEXT]"), or null if there is none
     * (or it is blank).
     */
    public static String parseEntityNameFilter(String entitySpec) {
        if (entitySpec == null) return null;
        String base = splitWorn(entitySpec).base();
        int bracket = base.indexOf('[');
        if (bracket < 0) return null;
        String filter = base.substring(bracket + 1).trim();
        if (filter.endsWith("]")) filter = filter.substring(0, filter.length() - 1);
        if (!filter.regionMatches(true, 0, "name=", 0, 5)) return null;
        String name = filter.substring(5).trim();
        return name.isEmpty() ? null : name;
    }

    /**
     * Returns true if the entity spec (the part after "entity:") is well formed: a plain entity type,
     * or an optional type followed by a non-empty "[name=TEXT]" filter, in either case optionally followed
     * by worn item filters. Worn item filters alone ("*[head=skull:HASH]") are fine too.
     */
    public static boolean isValidEntitySpec(String entitySpec) {
        if (entitySpec == null || entitySpec.isBlank()) return false;
        SplitSpec split = splitWorn(entitySpec);
        if (!split.valid()) return false;
        String base = split.base();
        boolean hasWorn = !split.filters().isEmpty();
        if (base.isEmpty() || base.equals("*")) return hasWorn;
        if (base.indexOf('[') < 0) return parseEntityTypeId(base) != null;
        return base.endsWith("]") && parseEntityNameFilter(base) != null;
    }

    /**
     * Builds an entity target from an optional entity type ID and an optional name filter.
     * Pass a null/blank type for a name-only filter that matches any entity type.
     */
    public static String buildEntityTarget(String entityTypeId, String nameFilter) {
        return buildEntityTarget(entityTypeId, nameFilter, List.of());
    }

    /**
     * Builds an entity target from an optional entity type ID, an optional name filter and worn item filters.
     */
    public static String buildEntityTarget(String entityTypeId, String nameFilter, List<WornFilter> worn) {
        String type = entityTypeId == null || entityTypeId.isBlank() ? "*" : entityTypeId.trim();
        StringBuilder target = new StringBuilder("entity:").append(type);
        if (nameFilter != null && !nameFilter.isBlank()) target.append("[name=").append(nameFilter.trim()).append(']');
        for (WornFilter filter : worn) target.append(filter.toSpec());
        return target.toString();
    }

    /**
     * Checks an ID against a highlight target text. Exact mode compares the whole ID (the text must
     * already include a namespace, like the ID does). Partial mode checks that the text is contained
     * in the ID, case-insensitively; a text without a namespace separator (':') is only checked
     * against the part after the namespace, so "d" doesn't match every ID through "minecraft".
     */
    public static boolean idMatches(String text, String id, boolean partial) {
        if (text == null || id == null) return false;
        if (!partial) return text.equals(id);
        String needle = text.trim().toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) return false;
        String haystack = id.toLowerCase(Locale.ROOT);
        if (needle.indexOf(':') < 0) {
            haystack = haystack.substring(haystack.indexOf(':') + 1);
        }
        return haystack.contains(needle);
    }

    /**
     * Checks an entity name against a name filter. Both must already be normalized (formatting
     * removed, lower case). Exact mode compares the whole name, partial mode checks "contains".
     */
    public static boolean nameMatches(String filter, String name, boolean partial) {
        if (filter == null || name == null) return false;
        return partial ? name.contains(filter) : name.equals(filter);
    }

    public static void load() {
        try {
            if (Files.exists(CONFIG_FILE)) {
                String json = Files.readString(CONFIG_FILE);
                List<HighlightEntry> loaded = GSON.fromJson(json, LIST_TYPE);
                if (loaded != null) {
                    entries = loaded;
                }
            }
        } catch (Exception e) {
            System.err.println("[IslandTime] Failed to load block highlights: " + e.getMessage());
        }
    }

    public static void save() {
        try {
            Files.createDirectories(CONFIG_FILE.getParent());
            Files.writeString(CONFIG_FILE, GSON.toJson(entries));
        } catch (IOException e) {
            System.err.println("[IslandTime] Failed to save block highlights: " + e.getMessage());
        }
    }

    public static List<HighlightEntry> getEntries() {
        return entries;
    }

    public static void addEntry(String target, String color) {
        entries.add(new HighlightEntry(target, color));
        save();
    }

    public static void removeEntry(int index) {
        if (index >= 0 && index < entries.size()) {
            entries.remove(index);
            save();
        }
    }

    public static void updateEntry(int index, HighlightEntry updated) {
        if (index >= 0 && index < entries.size()) {
            entries.set(index, updated);
            save();
        }
    }

    public static void setEnabled(int index, boolean enabled) {
        if (index >= 0 && index < entries.size()) {
            entries.get(index).enabled = enabled;
            save();
        }
    }

    public static void setColor(int index, String color) {
        if (index >= 0 && index < entries.size()) {
            entries.get(index).color = color;
            save();
        }
    }

    public static void setRange(int index, int range) {
        if (index >= 0 && index < entries.size()) {
            entries.get(index).range = Math.max(1, Math.min(320, range));
            save();
        }
    }

    public static void setThroughWalls(int index, boolean throughWalls) {
        if (index >= 0 && index < entries.size()) {
            entries.get(index).throughWalls = throughWalls;
            save();
        }
    }

    public static void setIntensity(int index, int intensity) {
        if (index >= 0 && index < entries.size()) {
            entries.get(index).intensity = Math.max(0, Math.min(100, intensity));
            save();
        }
    }

    /**
     * Find an entry by target string.
     */
    public static int findByTarget(String target) {
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).target != null && entries.get(i).target.equalsIgnoreCase(target)) {
                return i;
            }
        }
        return -1;
    }
}
