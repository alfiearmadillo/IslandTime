package org.example.islandtime;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tells you when an add-on round has reached the longest chain or series that still earns extra
 * Superpairs clicks. How many that takes is read from the add-on's stakes screen, since a Metaphysical
 * Serum lowers it.
 */
final class ExperimentAlerts {

    private static final Pattern ROUNDS_NEEDED = Pattern.compile("(?:Chain|Series) of (\\d+):");
    private static final int FIRST_STAKES_SLOT = 20;
    private static final int LAST_STAKES_SLOT = 24;

    private static int roundsNeeded = -1;

    private ExperimentAlerts() {}

    /** Reads the stakes screen: the best stakes the player can afford sets how many rounds count. */
    static void readStakes(AbstractContainerMenu menu) {
        if (menu.slots.size() - 36 <= LAST_STAKES_SLOT) return;
        for (int slot = LAST_STAKES_SLOT; slot >= FIRST_STAKES_SLOT; slot--) {
            List<String> lore = loreOf(menu.getSlot(slot).getItem());
            if (anyContains(lore, "Practice mode has no rewards")) {
                roundsNeeded = -1;
                return;
            }
            if (anyContains(lore, "Enchanting level too low!") || anyContains(lore, "Not enough experience!")) continue;
            for (int i = lore.size() - 1; i >= 0; i--) {
                Matcher matcher = ROUNDS_NEEDED.matcher(lore.get(i));
                if (matcher.find()) {
                    roundsNeeded = Integer.parseInt(matcher.group(1));
                    return;
                }
            }
        }
    }

    /**
     * Called as an add-on game goes on, with the round it is on. Ultrasequencer is one round short of
     * what its stakes screen says because of a Hypixel quirk that asks for one round less.
     */
    static void onAddonRound(boolean ultrasequencer, int round) {
        if (roundsNeeded == -1 || round <= 0) return;
        if (round <= (ultrasequencer ? roundsNeeded - 1 : roundsNeeded)) return;

        Minecraft client = Minecraft.getInstance();
        client.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.EXPERIENCE_ORB_PICKUP, 1f));
        if (client.player != null) {
            client.player.sendSystemMessage(Component.literal(
                    "You have reached the maximum extra Superpairs clicks from this add-on!"));
        }
        roundsNeeded = -1;
    }

    private static boolean anyContains(List<String> lines, String text) {
        for (String line : lines) {
            if (line.contains(text)) return true;
        }
        return false;
    }

    private static List<String> loreOf(ItemStack stack) {
        return ExperimentsSolver.loreOf(stack);
    }
}
