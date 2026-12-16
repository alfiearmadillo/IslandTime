package org.example.islandtime;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Solver for the Experimentation Table: the Chronomatron and Ultrasequencer add-ons, plus the
 * Superpairs tracker ({@link SuperpairsTracker}).
 *
 * <p>Nothing here relies on events being seen in the right order or on timing. The board is read in
 * full after every container packet (and again every tick), and what it shows is turned into a
 * position in the game by {@link ChronomatronState} / {@link UltrasequencerState}. Clicks are taken
 * from the click the game is about to send to the server, so every click that counts is counted.
 *
 * <p>Layout of both add-on screens: the round is in slot 4 ("Round: N"), and the status is in slot 49,
 * a glowstone "Remember the pattern!" while the sequence is shown and a clock "Timer: Ns" while the
 * player has to repeat it.
 */
public final class ExperimentsSolver {

    private static final int ROUND_SLOT = 4;
    private static final int STATUS_SLOT = 49;
    private static final int PLAYER_INVENTORY_SLOTS = 36;

    private static final Pattern ROUND = Pattern.compile("Round:\\s*(\\d+)");
    private static final Pattern NUMBER = Pattern.compile("\\d{1,2}");
    private static final Pattern FORMATTING = Pattern.compile("§.");

    private static final Set<String> DYE_NAMES = Set.of(
            "white", "orange", "magenta", "light blue", "yellow", "lime", "pink", "gray", "light gray",
            "silver", "cyan", "purple", "blue", "brown", "green", "red", "black");
    private static final String[] PAD_ID_SUFFIXES = {
            "_stained_glass_pane", "_stained_glass", "_terracotta", "_concrete", "_wool"};

    private static final int[] HIGHLIGHT_COLORS = {
            0x55FF55, 0xFFFF55, 0xFF5555, 0x5555FF, 0xFF55FF, 0x55FFFF, 0xFFFFFF, 0xFFAA00};
    private static final int NEXT_ALPHA = 0xA0;
    private static final int SECOND_ALPHA = 0x70;
    private static final int COMPLETE_ALPHA = 0x60;
    private static final int LINE_ALPHA = 0xE0;
    private static final int CURSOR_LINE_ALPHA = 0x90;

    private enum Game { NONE, CHRONOMATRON, ULTRASEQUENCER, SUPERPAIRS }

    private static final ChronomatronState chronomatron = new ChronomatronState();
    private static final UltrasequencerState ultrasequencer = new UltrasequencerState();
    private static Game game = Game.NONE;
    private static AbstractContainerMenu trackedMenu;

    private ExperimentsSolver() {}

    // -------------------------------------------------------------------------
    // Reading the board
    // -------------------------------------------------------------------------

    public static void tick(Minecraft client) {
        observe(client);
    }

    /** Reads the open add-on screen, if there is one. Cheap enough to call after every container packet. */
    public static void observe(Minecraft client) {
        try {
            doObserve(client);
        } catch (RuntimeException e) {
            // A game that can't be read just goes unsolved; it must never take the client with it
            System.out.println("[ExperimentsSolver] " + e);
        }
    }

    private static void doObserve(Minecraft client) {
        // The swap in replacementFor is for drawing only; make sure a game state is never read through it
        drawingScreen = false;
        IslandTimeConfig config = ConfigManager.getConfig();
        IslandTimeConfig.Experiments settings = config == null ? null : config.experiments;
        Game current = Game.NONE;
        SuperpairsState.Tier tier = null;
        String title = null;
        if (client.player != null && client.gui.screen() instanceof AbstractContainerScreen<?> screen) {
            title = stripFormatting(screen.getTitle().getString()).trim();
        }
        ExperimentLog.update(client, title);

        if (settings != null && settings.enabled && title != null) {
            current = gameOf(title);
            tier = SuperpairsTracker.tierOf(title);
            if (current == Game.CHRONOMATRON && !settings.chronomatron) current = Game.NONE;
            if (current == Game.ULTRASEQUENCER && !settings.ultrasequencer) current = Game.NONE;
            if (current == Game.SUPERPAIRS && (!settings.superpairs || tier == null)) current = Game.NONE;
        }

        if (current == Game.NONE) {
            if (game != Game.NONE) clear();
            return;
        }

        AbstractContainerMenu menu = client.player.containerMenu;
        if (menu != trackedMenu || current != game) {
            clear();
            trackedMenu = menu;
            game = current;
        }

        int chestSlots = menu.slots.size() - PLAYER_INVENTORY_SLOTS;
        if (chestSlots <= STATUS_SLOT) return;

        if (game == Game.SUPERPAIRS) {
            SuperpairsTracker.observe(menu, chestSlots, tier, settings.ultraRareBookAlert);
            return;
        }

        AddonPhase phase = phaseOf(menu.getSlot(STATUS_SLOT).getItem());
        int round = roundOf(menu.getSlot(ROUND_SLOT).getItem());
        boolean logging = ExperimentLog.isRecording();
        String board = logging ? boardDescription(menu) : "";

        if (game == Game.CHRONOMATRON) {
            Set<String> lit = new LinkedHashSet<>();
            for (int i = 0; i < chestSlots; i++) {
                if (i == ROUND_SLOT || i == STATUS_SLOT) continue;
                ItemStack stack = menu.getSlot(i).getItem();
                if (isLitPad(stack)) lit.add(padColour(stack));
            }
            chronomatron.observe(phase, round, lit);
            if (logging) ExperimentLog.solver("CHRONOMATRON " + board + " lit=" + lit + " | " + chronomatron.debug());
        } else {
            Map<Integer, Integer> numbered = new TreeMap<>();
            for (int i = 0; i < chestSlots; i++) {
                if (i == ROUND_SLOT || i == STATUS_SLOT) continue;
                String name = plainName(menu.getSlot(i).getItem());
                if (NUMBER.matcher(name).matches()) numbered.put(i, Integer.parseInt(name));
            }
            ultrasequencer.observe(phase, round, numbered);
            if (logging) ExperimentLog.solver("ULTRASEQUENCER " + board + " numbered=" + numbered + " | " + ultrasequencer.debug());
        }
    }

    /** The raw status and round items as the solver reads them, since a misread there breaks everything else. */
    private static String boardDescription(AbstractContainerMenu menu) {
        ItemStack status = menu.getSlot(STATUS_SLOT).getItem();
        return "status=\"" + plainName(status) + "\"(" + itemPath(status) + ")"
                + " roundItem=\"" + plainName(menu.getSlot(ROUND_SLOT).getItem()) + "\"";
    }

    private static void clear() {
        chronomatron.reset();
        ultrasequencer.reset();
        SuperpairsTracker.reset();
        game = Game.NONE;
        trackedMenu = null;
    }

    /** The add-on screens are titled like "Chronomatron (High)"; their stakes and rewards screens are not games. */
    private static Game gameOf(String title) {
        String plain = title.toLowerCase(Locale.ROOT);
        if (plain.startsWith("chronomatron (")) return Game.CHRONOMATRON;
        if (plain.startsWith("ultrasequencer (")) return Game.ULTRASEQUENCER;
        if (plain.startsWith("superpairs (")) return Game.SUPERPAIRS;
        return Game.NONE;
    }

    private static AddonPhase phaseOf(ItemStack status) {
        String name = plainName(status);
        if (name.startsWith("Timer:")) return AddonPhase.REPLICATE;
        if (name.contains("Remember the pattern")) return AddonPhase.READ;
        // The name is the more precise signal, the item type only covers a rename
        if (status.is(Items.CLOCK)) return AddonPhase.REPLICATE;
        if (status.is(Items.GLOWSTONE)) return AddonPhase.READ;
        return AddonPhase.NONE;
    }

    private static int roundOf(ItemStack item) {
        Matcher matcher = ROUND.matcher(plainName(item));
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : -1;
    }

    static String plainName(ItemStack stack) {
        if (stack.isEmpty()) return "";
        return stripFormatting(stack.getHoverName().getString()).trim();
    }

    static String stripFormatting(String text) {
        return FORMATTING.matcher(text).replaceAll("");
    }

    static String itemPath(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
    }

    /** The lore lines of an item, without formatting. */
    static List<String> loreOf(ItemStack stack) {
        ItemLore lore = stack.get(DataComponents.LORE);
        List<String> lines = new ArrayList<>();
        if (lore == null) return lines;
        for (Component line : lore.lines()) lines.add(stripFormatting(line.getString()));
        return lines;
    }

    /** The colour of a Chronomatron pad (lit or not), or null for anything that isn't one. */
    static String padColour(ItemStack stack) {
        if (stack.isEmpty()) return null;
        String name = plainName(stack).toLowerCase(Locale.ROOT);
        if (DYE_NAMES.contains(name)) return name;
        String path = itemPath(stack);
        for (String suffix : PAD_ID_SUFFIXES) {
            if (path.endsWith(suffix)) return path.substring(0, path.length() - suffix.length()).replace('_', ' ');
        }
        return null;
    }

    /** A pad that is lit up shows as terracotta of its colour. */
    private static boolean isLitPad(ItemStack stack) {
        return !stack.isEmpty() && itemPath(stack).endsWith("_terracotta") && padColour(stack) != null;
    }

    // -------------------------------------------------------------------------
    // Clicks
    // -------------------------------------------------------------------------

    /**
     * Called with every container click the game is about to send. Counts the click towards the player's
     * progress and returns true if it should be dropped because it isn't the next one in the sequence.
     */
    public static boolean onClickSent(int containerId, int slotId) {
        drawingScreen = false;
        Minecraft client = Minecraft.getInstance();
        if (client.player == null) return false;
        observe(client);

        AbstractContainerMenu menu = client.player.containerMenu;
        if (game == Game.NONE || menu != trackedMenu || menu.containerId != containerId) return false;
        if (slotId < 0 || slotId >= menu.slots.size() - PLAYER_INVENTORY_SLOTS) return false;

        if (game == Game.SUPERPAIRS) {
            SuperpairsTracker.onSlotClicked(slotId);
            if (ExperimentLog.isRecording()) {
                ExperimentLog.event("click slot=" + slotId + " item=" + GuiDebugLog.describe(menu.getSlot(slotId).getItem()));
            }
            return false;
        }

        ItemStack clicked = menu.getSlot(slotId).getItem();
        boolean allowed = game == Game.CHRONOMATRON
                ? chronomatron.onPadClicked(padColour(clicked))
                : ultrasequencer.onSlotClicked(slotId);
        IslandTimeConfig config = ConfigManager.getConfig();
        boolean dropped = !allowed && config != null && config.experiments.preventMisclicks;
        if (ExperimentLog.isRecording()) {
            ExperimentLog.event("click slot=" + slotId + " item=" + GuiDebugLog.describe(clicked)
                    + " colour=" + padColour(clicked) + " matchesSequence=" + allowed + " dropped=" + dropped
                    + " | " + (game == Game.CHRONOMATRON ? chronomatron.debug() : ultrasequencer.debug()));
        }
        return dropped;
    }

    // Set while the click mixin re-sends a click as a middle click, so that the re-sent one isn't counted twice
    private static boolean resendingClick;

    public static boolean isResendingClick() {
        return resendingClick;
    }

    public static void setResendingClick(boolean resending) {
        resendingClick = resending;
    }

    /**
     * Whether a click on this slot should be sent as a middle click instead. A middle click has no effect on
     * the client's own copy of the screen, so no item is lifted onto the cursor and there is no predicted
     * state for the server to correct, which is what makes the games feel smoother.
     */
    public static boolean wantsMiddleClick(int containerId, int slotId) {
        Minecraft client = Minecraft.getInstance();
        IslandTimeConfig config = ConfigManager.getConfig();
        if (client.player == null || config == null || !config.experiments.enabled
                || !config.experiments.useMiddleClick) {
            return false;
        }
        AbstractContainerMenu menu = client.player.containerMenu;
        return game != Game.NONE && menu == trackedMenu && menu.containerId == containerId
                && slotId >= 0 && slotId < menu.slots.size() - PLAYER_INVENTORY_SLOTS;
    }

    // Set while a container screen is being drawn: the one time a slot may report something other than what it holds
    private static boolean drawingScreen;

    public static void setDrawingScreen(boolean drawing) {
        drawingScreen = drawing;
    }

    /**
     * Called by every {@code Slot.getItem()}. While a Superpairs screen is being drawn, a face-down card that
     * was seen before reports that card instead. Returns null for any other slot, or any other time.
     */
    public static ItemStack replacementFor(Slot slot, ItemStack shown) {
        if (!drawingScreen || game != Game.SUPERPAIRS || trackedMenu == null) return null;
        IslandTimeConfig config = ConfigManager.getConfig();
        if (config == null || !config.experiments.enabled || !config.experiments.showClickedItems) return null;
        if (slot.index < 0 || slot.index >= trackedMenu.slots.size() || trackedMenu.getSlot(slot.index) != slot) return null;
        return SuperpairsTracker.visibleStack(slot.index, shown);
    }

    // -------------------------------------------------------------------------
    // Drawing
    // -------------------------------------------------------------------------

    /** Draws the highlights and the status line over the open add-on screen. */
    public static void render(GuiGraphicsExtractor context, AbstractContainerScreen<?> screen, int leftPos, int topPos,
                              int mouseX, int mouseY) {
        AbstractContainerMenu menu = screen.getMenu();
        if (game == Game.NONE || menu == null || menu != trackedMenu) return;
        IslandTimeConfig config = ConfigManager.getConfig();
        if (config == null || !config.experiments.enabled) return;

        if (game == Game.SUPERPAIRS) {
            SuperpairsTracker.render(context, menu, leftPos, topPos, mouseX, mouseY, config.experiments);
            return;
        }

        int chestSlots = menu.slots.size() - PLAYER_INVENTORY_SLOTS;
        IslandTimeConfig.Experiments settings = config.experiments;
        int nextColor = argb(settings.nextColor, NEXT_ALPHA);
        int secondColor = argb(settings.secondColor, SECOND_ALPHA);

        boolean complete = isComplete(settings);
        if (complete) {
            int tint = argb(settings.completeColor, COMPLETE_ALPHA);
            for (int i = 0; i < chestSlots; i++) highlight(context, menu.getSlot(i), leftPos, topPos, tint);
        }

        List<Slot> nextSlots = new ArrayList<>();
        List<Slot> secondSlots = new ArrayList<>();
        if (game == Game.CHRONOMATRON) {
            String next = chronomatron.next();
            String second = chronomatron.afterNext();
            if (next != null) {
                for (int i = 0; i < chestSlots; i++) {
                    if (i == ROUND_SLOT || i == STATUS_SLOT) continue;
                    String colour = padColour(menu.getSlot(i).getItem());
                    if (colour == null) continue;
                    if (colour.equals(next)) nextSlots.add(menu.getSlot(i));
                    else if (colour.equals(second)) secondSlots.add(menu.getSlot(i));
                }
            }
        } else {
            int next = ultrasequencer.nextSlot();
            int second = ultrasequencer.afterNextSlot();
            if (second >= 0 && second < chestSlots) secondSlots.add(menu.getSlot(second));
            if (next >= 0 && next < chestSlots) nextSlots.add(menu.getSlot(next));
        }
        for (Slot slot : secondSlots) highlight(context, slot, leftPos, topPos, secondColor);
        for (Slot slot : nextSlots) highlight(context, slot, leftPos, topPos, nextColor);

        // Lines go on top of the highlights. A colour can cover several slots, so the closest pair is joined
        if (settings.pathLine && !nextSlots.isEmpty() && !secondSlots.isEmpty()) {
            float[] ends = closestPair(nextSlots, secondSlots, leftPos, topPos);
            ScreenLines.draw(context, ends[0], ends[1], ends[2], ends[3], argb(settings.nextColor, LINE_ALPHA), 2);
        }
        if (settings.cursorLine && !nextSlots.isEmpty()) {
            float[] target = closestTo(nextSlots, mouseX, mouseY, leftPos, topPos);
            ScreenLines.draw(context, mouseX, mouseY, target[0], target[1], argb(settings.nextColor, CURSOR_LINE_ALPHA), 1);
        }

        if (settings.showStatus) {
            Minecraft client = Minecraft.getInstance();
            context.text(client.font, statusLine() + (complete ? ", target reached" : ""), leftPos, topPos - 11, 0xFFFFFFFF, true);
        }
    }

    /** True once the player has finished as many rounds as they asked to stop at. */
    private static boolean isComplete(IslandTimeConfig.Experiments settings) {
        if (game == Game.CHRONOMATRON) {
            return settings.chronomatronCompleteRounds > 0
                    && chronomatron.completedRounds() >= settings.chronomatronCompleteRounds;
        }
        return settings.ultrasequencerCompleteRounds > 0
                && ultrasequencer.completedRounds() >= settings.ultrasequencerCompleteRounds;
    }

    /**
     * Whether the tooltips should be left out over the open screen, as the player chose for each game. Superpairs
     * has a switch each for XP cards, power-ups and everything else, decided by the slot being hovered. Called while
     * the screen is being drawn, so a face-down card seen earlier is classified as the card it is shown as.
     */
    public static boolean hidesTooltips(AbstractContainerScreen<?> screen, Slot hovered) {
        if (game == Game.NONE || screen.getMenu() != trackedMenu) return false;
        IslandTimeConfig config = ConfigManager.getConfig();
        if (config == null || !config.experiments.enabled) return false;
        IslandTimeConfig.Experiments settings = config.experiments;
        return switch (game) {
            case CHRONOMATRON -> settings.hideTooltipsChronomatron;
            case ULTRASEQUENCER -> settings.hideTooltipsUltrasequencer;
            case SUPERPAIRS -> hovered != null && switch (SuperpairsTracker.tooltipKindOf(hovered.index, hovered.getItem())) {
                case XP -> settings.hideTooltipsSuperpairsXp;
                case POWERUP -> settings.hideTooltipsSuperpairsPowerups;
                case UNREVEALED -> settings.hideTooltipsSuperpairsUnrevealed;
                case OTHER -> settings.hideTooltipsSuperpairsOther;
                case NOT_ON_BOARD -> false;
            };
            case NONE -> false;
        };
    }

    /** The centres, as {fromX, fromY, toX, toY}, of the closest pair of slots between the two lists. */
    private static float[] closestPair(List<Slot> firsts, List<Slot> seconds, int leftPos, int topPos) {
        float[] best = null;
        float bestDistance = Float.MAX_VALUE;
        for (Slot first : firsts) {
            float fx = leftPos + first.x + 8;
            float fy = topPos + first.y + 8;
            for (Slot second : seconds) {
                float sx = leftPos + second.x + 8;
                float sy = topPos + second.y + 8;
                float distance = (fx - sx) * (fx - sx) + (fy - sy) * (fy - sy);
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = new float[]{fx, fy, sx, sy};
                }
            }
        }
        return best;
    }

    /** The centre, as {x, y}, of the slot closest to the point. */
    private static float[] closestTo(List<Slot> slots, float px, float py, int leftPos, int topPos) {
        float[] best = null;
        float bestDistance = Float.MAX_VALUE;
        for (Slot slot : slots) {
            float cx = leftPos + slot.x + 8;
            float cy = topPos + slot.y + 8;
            float distance = (cx - px) * (cx - px) + (cy - py) * (cy - py);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = new float[]{cx, cy};
            }
        }
        return best;
    }

    private static void highlight(GuiGraphicsExtractor context, Slot slot, int leftPos, int topPos, int color) {
        int x = leftPos + slot.x;
        int y = topPos + slot.y;
        context.fill(x, y, x + 16, y + 16, color);
    }

    static int argb(int colorIndex, int alpha) {
        int index = Math.max(0, Math.min(HIGHLIGHT_COLORS.length - 1, colorIndex));
        return (alpha << 24) | HIGHLIGHT_COLORS[index];
    }

    private static String statusLine() {
        if (game == Game.CHRONOMATRON) {
            return switch (chronomatron.phase()) {
                case READ -> "Chronomatron: watching, " + chronomatron.notesRead()
                        + (chronomatron.round() > 0 ? "/" + chronomatron.round() : "") + " notes seen";
                case REPLICATE -> chronomatron.size() == 0
                        ? "Chronomatron: sequence unknown, wait for the next round"
                        : "Chronomatron: " + chronomatron.progress() + "/" + chronomatron.size()
                        + (chronomatron.next() != null ? ", next " + title(chronomatron.next()) : ", done");
                case NONE -> "Chronomatron: waiting";
            };
        }
        return switch (ultrasequencer.phase()) {
            case READ -> "Ultrasequencer: watching, " + ultrasequencer.numbersRead()
                    + (ultrasequencer.round() > 0 ? "/" + ultrasequencer.round() : "") + " numbers seen";
            case REPLICATE -> ultrasequencer.size() == 0
                    ? "Ultrasequencer: sequence unknown, wait for the next round"
                    : "Ultrasequencer: " + ultrasequencer.progress() + "/" + ultrasequencer.size()
                    + (ultrasequencer.isSolving() ? "" : ", done");
            case NONE -> "Ultrasequencer: waiting";
        };
    }

    private static String title(String colour) {
        return colour.substring(0, 1).toUpperCase(Locale.ROOT) + colour.substring(1);
    }
}
