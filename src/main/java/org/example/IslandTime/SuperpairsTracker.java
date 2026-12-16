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
import org.joml.Matrix3x2fStack;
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
    private static final int SELECTION_LINE_ALPHA = 0xE0;
    private static final float XP_TEXT_SCALE = 0.6f;

    private static final Pattern TITLE = Pattern.compile("Superpairs \\((.+)\\)");
    private static final Pattern REMAINING_CLICKS = Pattern.compile("Remaining Clicks:\\s*(\\d+)");
    // A card that is face down is "?" or one of the three hints Hypixel puts on a power-up's neighbours
    private static final Pattern FACE_DOWN = Pattern.compile(
            "\\?|(?:Click a(?: seco)?n[dy]|Next) button(?: is instantly rewarded)?!?");
    private static final Pattern POWERUP_LORE = Pattern.compile("(?i).*powerup.*");
    private static final Pattern ULTRA_RARE = Pattern.compile("XX ULTRA-RARE BOOK! XX");
    private static final Pattern XP_NAME = Pattern.compile("(\\d+(?:\\.\\d+)?)k Enchanting Exp");
    private static final String SECOND_CLICK_HINT = "Click a second button";
    private static final String INSTANT_FIND_HINT = "instantly rewarded";

    private static final SuperpairsState state = new SuperpairsState();
    private static final Map<Integer, ItemStack> uncoveredStacks = new HashMap<>();
    private static SuperpairsState.Tier tier;
    private static boolean ultraRareAnnounced;
    private static int remainingClicks = -1;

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
        remainingClicks = -1;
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
        boolean logging = ExperimentLog.isRecording();
        StringBuilder faceUp = new StringBuilder();
        Map<String, Integer> faceDownNames = new TreeMap<>();
        for (int slot : tier.slots()) {
            if (slot >= chestSlots) continue;
            ItemStack stack = menu.getSlot(slot).getItem();
            if (stack.isEmpty()) continue;
            String name = ExperimentsSolver.plainName(stack);
            boolean hidden = isFaceDown(name);
            cards.put(slot, new SuperpairsState.Card(hidden, !hidden && isPowerup(stack),
                    hidden ? "" : rewardOf(stack, name), ExperimentsSolver.itemPath(stack), hidden ? SuperpairsState.NO_XP : xpOf(stack)));
            if (!hidden) stacks.put(slot, stack);
            if (logging) {
                if (hidden) faceDownNames.merge(name, 1, Integer::sum);
                else faceUp.append(faceUp.length() == 0 ? "" : ", ").append(slot).append('=').append(name)
                        .append('(').append(ExperimentsSolver.itemPath(stack)).append(')');
            }
        }

        String clicksName = ExperimentsSolver.plainName(menu.getSlot(CLICKS_SLOT).getItem());
        Matcher clicks = REMAINING_CLICKS.matcher(clicksName);
        remainingClicks = clicks.find() ? Integer.parseInt(clicks.group(1)) : -1;
        // The face-down tiles are renamed while a first card is turned over, and again while Instant Find is waiting
        boolean secondClickHint = false;
        boolean instantFindHint = false;
        for (int slot : tier.slots()) {
            if (slot >= chestSlots) continue;
            String name = ExperimentsSolver.plainName(menu.getSlot(slot).getItem());
            if (name.contains(SECOND_CLICK_HINT)) secondClickHint = true;
            if (name.contains(INSTANT_FIND_HINT)) instantFindHint = true;
        }
        state.observe(remainingClicks, cards);
        state.updateHints(secondClickHint, instantFindHint);
        if (logging) {
            ExperimentLog.solver("SUPERPAIRS clicksItem=\"" + clicksName + "\" faceUp={" + faceUp + "} faceDown=" + faceDownNames
                    + " | " + state.debug());
        }

        for (Map.Entry<Integer, ItemStack> entry : stacks.entrySet()) {
            if (state.uncovered().containsKey(entry.getKey())) uncoveredStacks.put(entry.getKey(), entry.getValue().copy());
        }

        if (announceUltraRare && !ultraRareAnnounced) checkUltraRare(menu, chestSlots);
    }

    private static boolean isFaceDown(String name) {
        return FACE_DOWN.matcher(name).matches();
    }

    /**
     * The Enchanting XP, in thousands, of an XP card, or NO_XP. The card is named like "134k Enchanting Exp", and
     * its item is whichever stands in for a dye colour (dyes, lapis lazuli, bone meal, cocoa beans...), so the
     * name is what says it is one.
     */
    private static double xpOf(ItemStack stack) {
        Matcher matcher = XP_NAME.matcher(ExperimentsSolver.plainName(stack));
        return matcher.matches() ? Double.parseDouble(matcher.group(1)) : SuperpairsState.NO_XP;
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
                       int mouseX, int mouseY, IslandTimeConfig.Experiments config) {
        if (tier == null) return;
        int chestSlots = menu.slots.size() - 36;

        // Cards turned face down again are shown as what they are, by the slot itself (see visibleStack), so
        // there is nothing to draw for them here
        if (config.highlightPairs) highlightCards(context, menu, chestSlots, leftPos, topPos, config);
        if (config.xpOverlay) drawXpNumbers(context, menu, chestSlots, leftPos, topPos);
        if (config.clicksAsStackSize) drawClicksCount(context, menu, leftPos, topPos);
        if (config.selectionLine) drawSelectionLine(context, menu, chestSlots, leftPos, topPos, mouseX, mouseY, config);
        if (config.superpairsDisplay) drawSummary(context, leftPos, topPos);
    }

    /** Writes the clicks left on the cauldron as its stack size, so it can be read without hovering it. */
    private static void drawClicksCount(GuiGraphicsExtractor context, AbstractContainerMenu menu, int leftPos, int topPos) {
        if (remainingClicks < 0) return;
        Slot slot = menu.getSlot(CLICKS_SLOT);
        ItemStack stack = slot.getItem();
        if (stack.isEmpty()) return;
        context.itemDecorations(Minecraft.getInstance().font, stack, leftPos + slot.x, topPos + slot.y,
                String.valueOf(remainingClicks));
    }

    /**
     * Draws a line to the mouse from whatever is waiting for the next click to go with it: a card that has been
     * turned over and is to be matched, and the Instant Find power-up that is to reveal the next tile. So it is
     * plain whether the next click is a first card, or the one to go with what is already selected. Only drawn
     * when the board says so as well as the cards: the tiles are renamed while something is selected, and the
     * board is rewritten one slot at a time, so a half-updated board draws nothing.
     */
    private static void drawSelectionLine(GuiGraphicsExtractor context, AbstractContainerMenu menu, int chestSlots,
                                          int leftPos, int topPos, int mouseX, int mouseY,
                                          IslandTimeConfig.Experiments config) {
        if (remainingClicks == 0) return;
        int color = ExperimentsSolver.argb(config.selectionLineColor, SELECTION_LINE_ALPHA);
        for (int selected : new int[]{state.selectionLineSlot(), state.instantFindLineSlot()}) {
            if (selected < 0 || selected >= chestSlots) continue;
            Slot slot = menu.getSlot(selected);
            ScreenLines.draw(context, leftPos + slot.x + 8, topPos + slot.y + 8, mouseX, mouseY, color, 2);
        }
    }

    private static void highlightCards(GuiGraphicsExtractor context, AbstractContainerMenu menu, int chestSlots,
                                       int leftPos, int topPos, IslandTimeConfig.Experiments config) {
        Set<Integer> collected = slotsOf(SuperpairsState.FoundType.PAIR);
        Set<Integer> matched = slotsOf(SuperpairsState.FoundType.MATCH);
        Set<Integer> seen = slotsOf(SuperpairsState.FoundType.NORMAL);
        Set<Integer> powerups = slotsOf(SuperpairsState.FoundType.POWERUP);
        // Once nothing unknown is left, only the XP cards worth going for stay highlighted; other rewards
        // aren't ranked, so those keep their highlight
        Set<Integer> bestXp = config.highlightBestOnly ? state.bestXpSlots() : null;

        for (int slot = 0; slot < chestSlots; slot++) {
            int color;
            if (collected.contains(slot)) color = config.collectedColor;
            else if (matched.contains(slot)) color = config.matchedColor;
            else if (seen.contains(slot)) color = config.seenColor;
            else if (powerups.contains(slot)) color = config.powerupColor;
            else continue;

            SuperpairsState.Card card = state.uncovered().get(slot);
            boolean notWorthIt = bestXp != null && !collected.contains(slot) && card != null
                    && card.xp() > SuperpairsState.NO_XP && !bestXp.contains(slot);
            if (notWorthIt) continue;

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

    /**
     * What a hovered slot's tooltip is, for the four Hide Tooltips switches. Only the tiles of the board are ever
     * hidden: the clicks cauldron, the rest of the menu and your inventory are NOT_ON_BOARD, and always show theirs.
     */
    enum TooltipKind { XP, POWERUP, UNREVEALED, OTHER, NOT_ON_BOARD }

    static TooltipKind tooltipKindOf(int slot, ItemStack stack) {
        if (tier == null || !tier.slots().contains(slot) || stack.isEmpty()) return TooltipKind.NOT_ON_BOARD;
        if (isFaceDown(ExperimentsSolver.plainName(stack))) return TooltipKind.UNREVEALED;
        if (xpOf(stack) > SuperpairsState.NO_XP) return TooltipKind.XP;
        if (isPowerup(stack)) return TooltipKind.POWERUP;
        return TooltipKind.OTHER;
    }

    /**
     * What a face-down slot should look like and be, for the screen being drawn: the card it held when it
     * was last turned over, or null if it isn't a card seen before. Used for the item and its tooltip alike,
     * so the game's own glass pane never shows through.
     */
    static ItemStack visibleStack(int slot, ItemStack shown) {
        if (tier == null || !tier.slots().contains(slot)) return null;
        ItemStack remembered = uncoveredStacks.get(slot);
        if (remembered == null || !isFaceDown(ExperimentsSolver.plainName(shown))) return null;
        return remembered;
    }

    /** Writes the XP of every XP card on the card, small, in its bottom right corner. */
    private static void drawXpNumbers(GuiGraphicsExtractor context, AbstractContainerMenu menu, int chestSlots,
                                      int leftPos, int topPos) {
        Font font = Minecraft.getInstance().font;
        for (int slot : tier.slots()) {
            if (slot >= chestSlots) continue;
            ItemStack stack = menu.getSlot(slot).getItem();
            double xp;
            if (isFaceDown(ExperimentsSolver.plainName(stack))) {
                SuperpairsState.Card remembered = state.uncovered().get(slot);
                xp = remembered == null ? SuperpairsState.NO_XP : remembered.xp();
            } else {
                xp = xpOf(stack);
            }
            if (xp <= SuperpairsState.NO_XP) continue;

            String text = (xp == Math.rint(xp) ? String.valueOf((long) xp) : String.valueOf(xp)) + "k";
            Slot target = menu.getSlot(slot);
            Matrix3x2fStack pose = context.pose();
            pose.pushMatrix();
            pose.translate(leftPos + target.x + 16 - font.width(text) * XP_TEXT_SCALE, topPos + target.y + 10.5f);
            pose.scale(XP_TEXT_SCALE, XP_TEXT_SCALE);
            context.text(font, text, 0, 0, 0xFFFFFFFF, true);
            pose.popMatrix();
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
