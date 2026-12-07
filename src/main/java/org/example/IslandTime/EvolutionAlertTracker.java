package org.example.islandtime;

import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sends a single Discord alert for every "EVOLUTION! Your &lt;item&gt; has evolved!" chat message
 * (e.g. "EVOLUTION! Your Rosewater Flask has evolved!"). There are no repeats: one chat message
 * produces exactly one alert.
 */
public class EvolutionAlertTracker {

    private static final Pattern FORMAT_CODES = Pattern.compile("§[0-9a-fk-orA-FK-OR]");
    // Anchored on both ends so a player chat line that merely contains the phrase (it would
    // always carry a "[RANK] Name:" prefix) can never trigger an alert.
    private static final Pattern EVOLVED = Pattern.compile("^EVOLUTION! Your (.{1,64}?) has evolved!$");

    /** The last message instance handled, so one delivery can never produce two alerts. */
    private static Component lastHandled;

    private EvolutionAlertTracker() {}

    public static void register() {
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!overlay) onChatMessage(message);
        });
    }

    static void onChatMessage(Component message) {
        if (message == null || message == lastHandled) return;

        String itemName = parseEvolvedItem(message.getString());
        if (itemName == null) return;
        lastHandled = message;

        IslandTimeConfig config = ConfigManager.getConfig();
        if (config == null || !config.chatAlerts.evolutionEnabled) return;

        DiscordWebhookManager.sendEvolutionAlert(itemName, itemColor(message, itemName));
    }

    /**
     * The color the item's name has in the chat message (its rarity color), as RGB, or null if the name is
     * uncolored or can't be found.
     */
    static Integer itemColor(Component message, String itemName) {
        StringBuilder text = new StringBuilder();
        List<Integer> colors = new ArrayList<>();
        message.visit((style, content) -> {
            TextColor color = style.getColor();
            for (int i = 0; i < content.length(); i++) {
                text.append(content.charAt(i));
                colors.add(color == null ? null : color.getValue());
            }
            return Optional.empty();
        }, Style.EMPTY);

        int start = text.indexOf("Your " + itemName);
        if (start < 0) return null;
        start += "Your ".length();
        for (int i = start; i < start + itemName.length(); i++) {
            if (!Character.isWhitespace(text.charAt(i))) return colors.get(i);
        }
        return null;
    }

    /** Returns the evolved item's name, or null when the text is not an evolution message. */
    static String parseEvolvedItem(String text) {
        if (text == null) return null;
        String plain = FORMAT_CODES.matcher(text).replaceAll("").trim();
        Matcher matcher = EVOLVED.matcher(plain);
        return matcher.matches() ? matcher.group(1).trim() : null;
    }
}
