package org.example.islandtime;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Superpairs: reads the open board into {@link SuperpairsState}, and draws what it knows. Cards are
 * outlined by what they are (collected pair, known match, seen once, power-up), a card that was turned
 * over earlier can be shown again over its face-down card, and a summary panel sits beside the screen.
 */
final class SuperpairsTracker {

    private static final int CLICKS_SLOT = 4;
    private static final int SUMMARY_GAP = 6;
    private static final int CHEST_WIDTH = 176;
    private static final int HIGHLIGHT_ALPHA = 0x90;

    private static final Pattern TITLE = Pattern.compile("Superpairs \\((.+)\\)");
    private static final Pattern REMAINING_CLICKS = Pattern.compile("Remaining Clicks:\\s*(\\d+)");
    // A card that is face down is "?" or one of the three hints Hypixel puts on a power-up's neighbours
    private static final Pattern FACE_DOWN = Pattern.compile(
            "\\?|(?:Click a(?: seco)?n[dy]|Next) button(?: is instantly rewarded)?!?");
    private static final Pattern POWERUP_LORE = Pattern.compile("(?i).*powerup.*");
    private static final Pattern ULTRA_RARE = Pattern.compile("XX ULTRA-RARE BOOK! XX");

    private static final SuperpairsState state = new SuperpairsState();
    private static final Map<Integer, ItemStack> uncoveredStacks = new HashMap<>();
    private static SuperpairsState.Tier tier;
    private static boolean ultraRareAnnounced;

    private SuperpairsTracker() {}

    /** The stakes if {@code title} is that of a Superpairs board, otherwise null. */
    static SuperpairsState.Tier tierOf(String title) {
        Matcher matcher = TITLE.matcher(title);
        return matcher.matches() ? SuperpairsState.Tier.byName(matcher.group(1)) : null;
    }

    static void reset() {
        state.reset();
        uncoveredStacks.clear();
        tier = null;
        ultraRareAnnounced = false;
    }

    static void onSlotClicked(int slot) {
        if (tier != null && tier.slots().contains(slot)) state.onSlotClicked(slot);
    }

    // -------------------------------------------------------------------------
    // Reading the board
    // -------------------------------------------------------------------------

    static void observe(AbstractContainerMenu menu, int chestSlots, SuperpairsState.Tier currentTier, boolean announceUltraRare) {
        if (currentTier != tier) {
            reset();
            tier = currentTier;
        }

        Map<Integer, SuperpairsState.Card> cards = new TreeMap<>();
        Map<Integer, ItemStack> stacks = new HashMap<>();
        for (int slot : tier.slots()) {
            if (slot >= chestSlots) continue;
            ItemStack stack = menu.getSlot(slot).getItem();
            if (stack.isEmpty()) continue;
            String name = ExperimentsSolver.plainName(stack);
            boolean hidden = isFaceDown(name);
            cards.put(slot, new SuperpairsState.Card(hidden, !hidden && isPowerup(stack),
                    hidden ? "" : rewardOf(stack, name), ExperimentsSolver.itemPath(stack)));
            if (!hidden) stacks.put(slot, stack);
        }

        Matcher clicks = REMAINING_CLICKS.matcher(ExperimentsSolver.plainName(menu.getSlot(CLICKS_SLOT).getItem()));
        state.observe(clicks.find() ? Integer.parseInt(clicks.group(1)) : -1, cards);

        for (Map.Entry<Integer, ItemStack> entry : stacks.entrySet()) {
            if (state.uncovered().containsKey(entry.getKey())) uncoveredStacks.put(entry.getKey(), entry.getValue().copy());
        }

        if (announceUltraRare && !ultraRareAnnounced) checkUltraRare(menu, chestSlots);
    }

    private static boolean isFaceDown(String name) {
        return FACE_DOWN.matcher(name).matches();
    }

    private static List<String> loreOf(ItemStack stack) {
        return ExperimentsSolver.loreOf(stack);
    }

    private static boolean isPowerup(ItemStack stack) {
        for (String line : loreOf(stack)) {
            if (POWERUP_LORE.matcher(line).matches()) return true;
        }
        return false;
    }

    private static String rewardOf(ItemStack stack, String name) {
        if (name.contains("] ") && name.contains("Guardian")) return name.substring(name.indexOf("] ") + 2);
        if (name.equals("Enchanted Book")) {
            List<String> lore = loreOf(stack);
            return lore.size() > 2 ? lore.get(2) : name;
        }
        return name;
    }

    // -------------------------------------------------------------------------
    // Ultra-rare alert
    // -------------------------------------------------------------------------

    private static void checkUltraRare(AbstractContainerMenu menu, int chestSlots) {
        for (int slot = 0; slot < chestSlots; slot++) {
            List<String> lore = loreOf(menu.getSlot(slot).getItem());
            if (lore.size() < 3 || !ULTRA_RARE.matcher(lore.get(0)).matches()) continue;

            ultraRareAnnounced = true;
            Minecraft client = Minecraft.getInstance();
            if (client.player == null) return;
            Component obfuscated = Component.literal("XX").withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.OBFUSCATED);
            client.player.sendSystemMessage(Component.literal("You have uncovered an ")
                    .append(obfuscated)
                    .append(Component.literal(" ULTRA-RARE BOOK! ").withStyle(ChatFormatting.DARK_PURPLE))
                    .append(obfuscated)
                    .append("! You found: ")
                    .append(Component.literal(lore.get(2)).withStyle(ChatFormatting.BLUE)));
            client.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.ENDER_DRAGON_GROWL, 1f));
            return;
        }
    }

    // -------------------------------------------------------------------------
    // Drawing
    // -------------------------------------------------------------------------

    static void render(GuiGraphicsExtractor context, AbstractContainerMenu menu, int leftPos, int topPos,
                       IslandTimeConfig.Experiments config) {
        if (tier == null) return;
        int chestSlots = menu.slots.size() - 36;

        if (config.highlightPairs) highlightCards(context, menu, chestSlots, leftPos, topPos, config);
        if (config.showClickedItems) drawRememberedCards(context, menu, chestSlots, leftPos, topPos);
        if (config.superpairsDisplay) drawSummary(context, leftPos, topPos);
    }

    private static void highlightCards(GuiGraphicsExtractor context, AbstractContainerMenu menu, int chestSlots,
                                       int leftPos, int topPos, IslandTimeConfig.Experiments config) {
        Set<Integer> collected = slotsOf(SuperpairsState.FoundType.PAIR);
        Set<Integer> matched = slotsOf(SuperpairsState.FoundType.MATCH);
        Set<Integer> seen = slotsOf(SuperpairsState.FoundType.NORMAL);
        Set<Integer> powerups = slotsOf(SuperpairsState.FoundType.POWERUP);

        for (int slot = 0; slot < chestSlots; slot++) {
            int color;
            if (collected.contains(slot)) color = config.collectedColor;
            else if (matched.contains(slot)) color = config.matchedColor;
            else if (seen.contains(slot)) color = config.seenColor;
            else if (powerups.contains(slot)) color = config.powerupColor;
            else continue;
            Slot target = menu.getSlot(slot);
            int x = leftPos + target.x;
            int y = topPos + target.y;
            context.fill(x, y, x + 16, y + 16, ExperimentsSolver.argb(color, HIGHLIGHT_ALPHA));
        }
    }

    private static Set<Integer> slotsOf(SuperpairsState.FoundType type) {
        Set<Integer> slots = new HashSet<>();
        for (SuperpairsState.Found found : state.found(type)) {
            if (found.item() != null) slots.add(found.item().slot());
            if (found.first() != null) slots.add(found.first().slot());
            if (found.second() != null) slots.add(found.second().slot());
        }
        return slots;
    }

    /** Draws what a face-down card was the last time it was turned over, on top of the card. */
    private static void drawRememberedCards(GuiGraphicsExtractor context, AbstractContainerMenu menu, int chestSlots,
                                            int leftPos, int topPos) {
        for (Map.Entry<Integer, ItemStack> entry : uncoveredStacks.entrySet()) {
            int slot = entry.getKey();
            if (slot >= chestSlots || !isFaceDown(ExperimentsSolver.plainName(menu.getSlot(slot).getItem()))) continue;
            Slot target = menu.getSlot(slot);
            context.item(entry.getValue(), leftPos + target.x, topPos + target.y);
        }
    }

    private static void drawSummary(GuiGraphicsExtractor context, int leftPos, int topPos) {
        List<String> lines = state.displayLines(tier.gridSize());
        Font font = Minecraft.getInstance().font;
        int width = 0;
        for (String line : lines) width = Math.max(width, font.width(line));

        int x = leftPos + CHEST_WIDTH + SUMMARY_GAP;
        int lineHeight = font.lineHeight + 1;
        context.fill(x - 3, topPos - 3, x + width + 3, topPos + lines.size() * lineHeight + 2, 0xC0000000);
        for (int i = 0; i < lines.size(); i++) {
            context.text(font, lines.get(i), x, topPos + i * lineHeight, 0xFFFFFFFF, true);
        }
    }
}
