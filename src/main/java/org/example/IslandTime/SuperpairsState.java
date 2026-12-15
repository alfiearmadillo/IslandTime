package org.example.islandtime;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Follows one Superpairs game: which cards have been turned over, which of those were collected,
 * which are known to match, and which have been seen once. Holds no game types so it can be checked
 * on its own; {@link SuperpairsTracker} turns the open screen into {@link Card}s.
 */
public final class SuperpairsState {

    /** Stakes. The slots are where cards can be: the rows of the board minus its side columns. */
    public enum Tier {
        BEGINNER("Beginner", 18, 35, 1),
        HIGH("High", 10, 43, 2),
        GRAND("Grand", 10, 43, 2),
        SUPREME("Supreme", 9, 44, 1),
        TRANSCENDENT("Transcendent", 9, 44, 1),
        METAPHYSICAL("Metaphysical", 9, 44, 1);

        private final String displayName;
        private final List<Integer> slots = new ArrayList<>();

        Tier(String displayName, int from, int to, int sideColumns) {
            this.displayName = displayName;
            for (int slot = from; slot <= to; slot++) {
                int column = slot % 9;
                if (column >= sideColumns && column <= 8 - sideColumns) slots.add(slot);
            }
        }

        public List<Integer> slots() {
            return slots;
        }

        public int gridSize() {
            return slots.size();
        }

        public static Tier byName(String name) {
            for (Tier tier : values()) {
                if (tier.displayName.equals(name.trim())) return tier;
            }
            return null;
        }
    }

    public enum FoundType { NORMAL, POWERUP, MATCH, PAIR }

    /** What one board slot currently shows. {@code variant} tells apart items that share a name. */
    public record Card(boolean hidden, boolean powerup, String reward, String variant) {}

    public record Item(int slot, String reward, String variant) {}

    /** A single card ({@code item}) or two ({@code first} and {@code second}). */
    public record Found(Item item, Item first, Item second) {}

    private final Map<Integer, Card> uncovered = new HashMap<>();
    private Map<FoundType, List<Found>> data = new EnumMap<>(FoundType.class);
    private int lastClickedSlot = -1;
    // True from the second reading in a row with no clicks left. That skips the reveal of every leftover
    // card when the game ends, while the genuine last click is still processed.
    private boolean frozen;

    public void reset() {
        uncovered.clear();
        data = new EnumMap<>(FoundType.class);
        lastClickedSlot = -1;
        frozen = false;
    }

    public void onSlotClicked(int slot) {
        lastClickedSlot = slot;
    }

    public List<Found> found(FoundType type) {
        return data.getOrDefault(type, List.of());
    }

    /** Every card seen face up so far, by slot, including ones that have since been turned back. */
    public Map<Integer, Card> uncovered() {
        return uncovered;
    }

    /**
     * Feeds one look at the board.
     *
     * @param remainingClicks the clicks the game says are left, or -1 when it can't be read
     * @param cards           every non-empty slot of the board
     * @return true if what is known changed
     */
    public boolean observe(int remainingClicks, Map<Integer, Card> cards) {
        boolean wasFrozen = frozen;
        frozen = remainingClicks == 0;
        if (frozen && wasFrozen) return false;

        Map<Integer, Card> revealed = new TreeMap<>();
        List<Integer> hiddenSlots = new ArrayList<>();
        for (Map.Entry<Integer, Card> entry : new TreeMap<>(cards).entrySet()) {
            if (entry.getValue().hidden()) {
                hiddenSlots.add(entry.getKey());
            } else {
                revealed.put(entry.getKey(), entry.getValue());
                uncovered.put(entry.getKey(), entry.getValue());
            }
        }

        List<Item> powerups = new ArrayList<>();
        List<Item> revealedCards = new ArrayList<>();
        for (Map.Entry<Integer, Card> entry : revealed.entrySet()) {
            Item item = toItem(entry.getKey(), entry.getValue());
            (entry.getValue().powerup() ? powerups : revealedCards).add(item);
        }

        // Collected pairs stay face up for good. A freshly clicked card is face up too, so when a reward
        // has an odd number of cards showing, the one just clicked is left out rather than being paired
        // with an identical card that was collected earlier.
        List<Found> pairs = new ArrayList<>();
        for (List<Item> group : groupByReward(revealedCards)) {
            List<Item> cardsOfGroup = new ArrayList<>(group);
            if (group.size() % 2 == 1) cardsOfGroup.removeIf(item -> item.slot() == lastClickedSlot);
            for (int i = 0; i + 1 < cardsOfGroup.size(); i += 2) {
                pairs.add(new Found(null, cardsOfGroup.get(i), cardsOfGroup.get(i + 1)));
            }
        }

        // Face-down cards that were seen earlier: two of a kind are a known match, a lone one is a
        // card whose partner hasn't turned up yet
        List<Item> rememberedHidden = new ArrayList<>();
        for (int slot : hiddenSlots) {
            Card card = uncovered.get(slot);
            if (card != null) rememberedHidden.add(toItem(slot, card));
        }
        List<Found> matches = new ArrayList<>();
        List<Found> normals = new ArrayList<>();
        for (List<Item> group : groupByReward(rememberedHidden)) {
            for (int i = 0; i < group.size(); i += 2) {
                if (i + 1 < group.size()) matches.add(new Found(null, group.get(i), group.get(i + 1)));
                else normals.add(new Found(group.get(i), null, null));
            }
        }

        Map<FoundType, List<Found>> newData = new EnumMap<>(FoundType.class);
        if (!pairs.isEmpty()) newData.put(FoundType.PAIR, pairs);
        if (!matches.isEmpty()) newData.put(FoundType.MATCH, matches);
        if (!normals.isEmpty()) newData.put(FoundType.NORMAL, normals);
        if (!powerups.isEmpty()) {
            List<Found> found = new ArrayList<>();
            for (Item powerup : powerups) found.add(new Found(powerup, null, null));
            newData.put(FoundType.POWERUP, found);
        }
        if (newData.equals(data)) return false;
        data = newData;
        return true;
    }

    private static Item toItem(int slot, Card card) {
        return new Item(slot, card.reward(), card.variant());
    }

    private static Collection<List<Item>> groupByReward(List<Item> items) {
        Map<String, List<Item>> groups = new LinkedHashMap<>();
        for (Item item : items) {
            groups.computeIfAbsent(item.reward() + "\u0000" + item.variant(), key -> new ArrayList<>()).add(item);
        }
        return groups.values();
    }

    // -------------------------------------------------------------------------
    // Summary
    // -------------------------------------------------------------------------

    /** The lines of the summary panel, with legacy color codes. */
    public List<String> displayLines(int gridSize) {
        List<String> lines = new ArrayList<>();
        lines.add("§6Superpair Experimentation Data");

        List<Found> pairs = found(FoundType.PAIR);
        List<Found> matches = found(FoundType.MATCH);
        List<Found> powerups = found(FoundType.POWERUP);
        List<Found> normals = found(FoundType.NORMAL);

        int found = 0;
        for (Map.Entry<FoundType, List<Found>> entry : data.entrySet()) {
            if (entry.getKey() != FoundType.POWERUP) found += entry.getValue().size();
        }
        int possiblePairs = (gridSize - 2) / 2 - found;
        List<String> notCollected = new ArrayList<>();
        if (possiblePairs >= 1) notCollected.add("§ePairs - " + possiblePairs);
        if (2 - powerups.size() >= 1) notCollected.add("§bPowerUps - " + (2 - powerups.size()));
        if (!normals.isEmpty()) notCollected.add("§7Normals - " + normals.size());

        addSection(lines, "§2Collected", rewardsOf(pairs, "§a"));
        addSection(lines, "§eMatched", rewardsOf(matches, "§e"));
        List<String> powerupRewards = new ArrayList<>();
        for (Found powerup : powerups) powerupRewards.add("§9" + powerup.item().reward());
        addSection(lines, "§bPowerUp", powerupRewards);
        addSection(lines, "§4Not Collected", notCollected);
        return lines;
    }

    private static List<String> rewardsOf(List<Found> founds, String color) {
        List<String> rewards = new ArrayList<>();
        for (Found found : founds) rewards.add(color + found.first().reward());
        return rewards;
    }

    private static void addSection(List<String> lines, String header, List<String> entries) {
        if (entries.isEmpty()) return;
        lines.add("");
        lines.add(header);
        for (int i = 0; i < entries.size(); i++) {
            lines.add(" " + (i == entries.size() - 1 ? "\u2514" : "\u251c") + " " + entries.get(i));
        }
    }
}
