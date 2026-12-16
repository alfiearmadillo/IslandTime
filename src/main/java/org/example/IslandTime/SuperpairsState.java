package org.example.islandtime;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

    /**
     * What one board slot currently shows. {@code variant} tells apart items that share a name, and
     * {@code xp} is the Enchanting XP in thousands of an XP card, or {@link #NO_XP}.
     */
    public record Card(boolean hidden, boolean powerup, String reward, String variant, double xp) {}

    public record Item(int slot, String reward, String variant, double xp) {}

    /** A single card ({@code item}) or two ({@code first} and {@code second}). */
    public record Found(Item item, Item first, Item second) {}

    /** How the tiles that have never been seen are accounted for. */
    public record Unseen(int tiles, int partners, int powerups, int unknownPairs) {}

    public static final double NO_XP = -1;
    private static final String INSTANT_FIND = "Instant Find";
    // The power-ups of a board (extra clicks, instant find, ...) are single tiles with no partner
    private static final int POWERUPS_PER_BOARD = 2;

    private final Map<Integer, Card> uncovered = new HashMap<>();
    private Map<FoundType, List<Found>> data = new EnumMap<>(FoundType.class);
    private int lastClickedSlot = -1;
    private int unseenTiles;
    // Face-up cards that are not in a collected pair: the one or two turned over in the current attempt
    private final List<Integer> pendingSlots = new ArrayList<>();
    private boolean selectionActive;
    private boolean instantFindHint;
    // Rewards with a card known but its twin not: that twin is among the unseen tiles
    private int unmatchedSingles;
    // True while the game says no clicks are left. See observe for what that changes.
    private boolean frozen;
    // The slots that were face up when the clicks were last above 0
    private final Set<Integer> faceUpBeforeEnd = new HashSet<>();

    public void reset() {
        uncovered.clear();
        data = new EnumMap<>(FoundType.class);
        lastClickedSlot = -1;
        unseenTiles = 0;
        pendingSlots.clear();
        selectionActive = false;
        instantFindHint = false;
        unmatchedSingles = 0;
        faceUpBeforeEnd.clear();
        frozen = false;
    }

    /**
     * The slot of the card that has been turned over and is waiting for a second one to be matched with, or -1
     * when there isn't one. Once a card is selected it stays selected for as long as it is the only card turned
     * over, whatever else is clicked in between: a power-up is no card to match with, so clicking one leaves the
     * selection as it was.
     */
    public int selectionLineSlot() {
        return selectionActive && !instantFindHint && pendingSlots.size() == 1 ? pendingSlots.get(0) : -1;
    }

    /**
     * The slot of the Instant Find power-up while it is waiting for the tile it is to reveal, or -1. That is
     * the state the board's hints say (the tiles read "Next button is instantly rewarded!"), and the power-up
     * is the one clicked last, if there are more than one turned over.
     */
    public int instantFindLineSlot() {
        if (!instantFindHint) return -1;
        int found = -1;
        for (Found powerup : found(FoundType.POWERUP)) {
            if (!INSTANT_FIND.equalsIgnoreCase(powerup.item().reward())) continue;
            if (powerup.item().slot() == lastClickedSlot) return lastClickedSlot;
            if (found < 0) found = powerup.item().slot();
        }
        return found;
    }

    /**
     * Feeds what the face-down tiles say. Turning a first card over renames them "Click a second button!", which
     * is what starts a selection; that is only trusted together with exactly one card turned over, because the
     * board is rewritten one slot at a time and the tiles are in between names for a moment after every click.
     */
    public void updateHints(boolean secondClickHint, boolean instantFindHint) {
        this.instantFindHint = instantFindHint;
        if (pendingSlots.size() != 1 || instantFindHint) {
            // Instant Find waiting for a tile means a card turned over before it is no longer waiting for a match
            selectionActive = false;
        } else if (secondClickHint) {
            selectionActive = true;
        }
    }

    public void onSlotClicked(int slot) {
        // Once the clicks have run out, clicking on only dismisses the finished game
        if (!frozen) lastClickedSlot = slot;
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
        frozen = remainingClicks == 0;
        if (frozen) {
            // The clicks counter reaches 0 a moment before the card of the last click flips, and when the game is
            // over the board then turns every remaining tile face up. So from here on only the cards that were
            // already face up, and the one clicked last, are real; anything else is that reveal.
            Map<Integer, Card> genuine = new TreeMap<>();
            for (Map.Entry<Integer, Card> entry : cards.entrySet()) {
                boolean real = entry.getValue().hidden() || faceUpBeforeEnd.contains(entry.getKey())
                        || entry.getKey() == lastClickedSlot;
                genuine.put(entry.getKey(), real ? entry.getValue() : new Card(true, false, "", "", NO_XP));
            }
            cards = genuine;
        } else {
            faceUpBeforeEnd.clear();
            for (Map.Entry<Integer, Card> entry : cards.entrySet()) {
                if (!entry.getValue().hidden()) faceUpBeforeEnd.add(entry.getKey());
            }
        }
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

        unseenTiles = 0;
        for (int slot : hiddenSlots) {
            if (!uncovered.containsKey(slot)) unseenTiles++;
        }
        Set<Integer> pairedSlots = new HashSet<>();
        for (Found pair : pairs) {
            pairedSlots.add(pair.first().slot());
            pairedSlots.add(pair.second().slot());
        }
        // Every known card that is not in a collected pair, face up (just clicked) or face down (seen before),
        // is paired off with its twin by reward. A reward left with an odd card out has its partner among the
        // tiles never seen. Counting the face-up ones too keeps this steady while a card is being turned over:
        // revealing the partner of a card seen earlier doesn't change what is still missing.
        List<Item> knownUncollected = new ArrayList<>(rememberedHidden);
        pendingSlots.clear();
        for (Item card : revealedCards) {
            if (pairedSlots.contains(card.slot())) continue;
            knownUncollected.add(card);
            pendingSlots.add(card.slot());
        }
        unmatchedSingles = 0;
        for (List<Item> group : groupByReward(knownUncollected)) {
            if (group.size() % 2 == 1) unmatchedSingles++;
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
        return new Item(slot, card.reward(), card.variant(), card.xp());
    }

    private static String keyOf(Item item) {
        return item.reward() + "\u0000" + item.variant();
    }

    private static Collection<List<Item>> groupByReward(List<Item> items) {
        Map<String, List<Item>> groups = new LinkedHashMap<>();
        for (Item item : items) {
            groups.computeIfAbsent(keyOf(item), key -> new ArrayList<>()).add(item);
        }
        return groups.values();
    }

    // -------------------------------------------------------------------------
    // What is still to be found
    // -------------------------------------------------------------------------

    /**
     * How the tiles never seen are accounted for. Each single card has its partner among them, and the
     * power-ups that haven't shown up are too; whatever is left over is made of pairs nothing is known
     * about. With no such pairs left there is nothing new to find by turning more tiles over.
     */
    public Unseen unseen() {
        int singles = unmatchedSingles;
        int partners = Math.min(singles, unseenTiles);
        int free = unseenTiles - partners;
        int powerups = Math.min(Math.max(0, POWERUPS_PER_BOARD - found(FoundType.POWERUP).size()), free);
        return new Unseen(unseenTiles, partners, powerups, (free - powerups) / 2);
    }

    /** One line describing what is known, for the experiment log. */
    public String debug() {
        Map<FoundType, Integer> counts = new EnumMap<>(FoundType.class);
        for (Map.Entry<FoundType, List<Found>> entry : data.entrySet()) counts.put(entry.getKey(), entry.getValue().size());
        return "found=" + counts + " unseen=" + unseen() + " unmatchedSingles=" + unmatchedSingles
                + " remembered=" + uncovered.size() + " frozen=" + frozen + " lastClicked=" + lastClickedSlot;
    }

    /**
     * The slots of the XP cards worth going for, once no unknown pairs are left: the known matching pair
     * worth the most XP, and any single card worth more than it, since its partner could be a better pair.
     * Without a known pair, the single cards worth the most. Null while unknown pairs remain, since a
     * better pair could still turn up.
     */
    public Set<Integer> bestXpSlots() {
        if (unseen().unknownPairs() > 0) return null;

        double bestMatch = NO_XP;
        for (Found match : found(FoundType.MATCH)) bestMatch = Math.max(bestMatch, match.first().xp());
        double bestSingle = NO_XP;
        for (Found single : found(FoundType.NORMAL)) bestSingle = Math.max(bestSingle, single.item().xp());

        Set<Integer> slots = new HashSet<>();
        if (bestMatch > NO_XP) {
            for (Found match : found(FoundType.MATCH)) {
                if (match.first().xp() == bestMatch) {
                    slots.add(match.first().slot());
                    slots.add(match.second().slot());
                }
            }
        }
        for (Found single : found(FoundType.NORMAL)) {
            double xp = single.item().xp();
            boolean worthIt = bestMatch > NO_XP ? xp > bestMatch : xp > NO_XP && xp == bestSingle;
            if (worthIt) slots.add(single.item().slot());
        }
        return slots;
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

        Unseen unseen = unseen();
        if (unseen.tiles() > 0) {
            List<String> accounted = new ArrayList<>();
            if (unseen.partners() > 0) accounted.add("§ePartners of seen cards - " + unseen.partners());
            if (unseen.powerups() > 0) accounted.add("§9Power-ups - " + unseen.powerups());
            accounted.add(unseen.unknownPairs() > 0
                    ? "§cUnknown pairs - " + unseen.unknownPairs()
                    : "§aNo unknown pairs left");
            addSection(lines, "§7Unseen Tiles - " + unseen.tiles(), accounted);
        }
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
