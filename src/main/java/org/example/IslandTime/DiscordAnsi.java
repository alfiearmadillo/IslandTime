package org.example.islandtime;

/**
 * Builds Discord webhook alerts whose text is coloured with Minecraft's chat colors.
 *
 * <p>Discord only colors text inside a code block tagged {@code ansi}, and reads 24 bit colors
 * ({@code ESC[38;2;R;G;Bm}) with its newer code renderer. Older clients and the phone apps show the same
 * message uncolored, so the words always carry the meaning and color is only decoration. A mention inside a
 * code block does not ping, so the ping goes above the block, followed by a short plain-text summary so
 * notification popups (which show the raw message) start with something readable.
 */
final class DiscordAnsi {

    // Minecraft's chat colors (the §c, §6, ... codes)
    static final int RED = 0xFF5555;
    static final int GOLD = 0xFFAA00;
    static final int GREEN = 0x55FF55;
    static final int AQUA = 0x55FFFF;
    static final int DARK_GRAY = 0x555555;

    private static final String ESC = "\u001b";
    private static final String RESET = ESC + "[0m";

    /** Colors darker than this (perceived brightness out of 255) are hard to read on Discord's dark theme. */
    private static final double MIN_READABLE_BRIGHTNESS = 60;
    private static final double LIGHTEN = 0.35;

    private DiscordAnsi() {}

    static String color(int rgb, String text) {
        return start(rgb, false) + clean(text) + RESET;
    }

    static String bold(int rgb, String text) {
        return start(rgb, true) + clean(text) + RESET;
    }

    /** The part of a line that matters (a count, a duration, a name). */
    static String value(String text) {
        return bold(AQUA, text);
    }

    /** A duration as short as possible for a notification summary, e.g. "1d 2h", "1h 5m", "30m" or "45s". */
    static String shortDuration(long ms) {
        long seconds = Math.max(0, ms) / 1000;
        long minutes = seconds / 60;
        long hours = minutes / 60;
        long days = hours / 24;
        if (days > 0) return days + "d " + (hours % 24) + "h";
        if (hours > 0) return hours + "h " + (minutes % 60) + "m";
        if (minutes > 0) return minutes + "m";
        return seconds + "s";
    }

    static String timeLine(String time) {
        return color(DARK_GRAY, "Time: " + time);
    }

    /**
     * An alert: the ping (if there is a user ID) and a short plain-text summary such as "Composter 30m" on
     * one line, then a colored block
     * with a bold title in the given color followed by the lines. Anything dynamic in the lines has to go
     * through
     * {@link #color}, {@link #bold} or {@link #value} (or {@link #clean}) first.
     */
    static String message(String userId, int titleColor, String summary, String title, String... lines) {
        StringBuilder out = new StringBuilder();
        // Phone notifications show the raw start of the message, so a short plain-text summary goes before the block
        if (userId != null && !userId.isBlank()) out.append("<@").append(userId.trim()).append("> ");
        out.append(clean(summary)).append('\n');
        out.append("```ansi\n").append(bold(titleColor, title));
        for (String line : lines) out.append('\n').append(line);
        return out.append("\n```").toString();
    }

    /**
     * Makes text from the game safe to put in a block: control characters (which include the escape
     * character that would let it add colors, and line breaks) become spaces and backticks (which could
     * end the block) become apostrophes.
     */
    static String clean(String text) {
        if (text == null) return "";
        return text.replaceAll("\\p{Cntrl}+", " ").replace('`', '\'');
    }

    /**
     * Lightens the very dark Minecraft colors (dark red, dark purple, dark blue, black) so they can be read
     * on Discord's dark background. Other colors are left as they are.
     */
    static int readable(int rgb) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        double brightness = 0.2126 * r + 0.7152 * g + 0.0722 * b;
        if (brightness >= MIN_READABLE_BRIGHTNESS) return rgb;
        return (lighten(r) << 16) | (lighten(g) << 8) | lighten(b);
    }

    private static int lighten(int channel) {
        return (int) Math.round(channel + (255 - channel) * LIGHTEN);
    }

    private static String start(int rgb, boolean bold) {
        return ESC + "[" + (bold ? "1;" : "") + "38;2;"
                + ((rgb >> 16) & 0xFF) + ";" + ((rgb >> 8) & 0xFF) + ";" + (rgb & 0xFF) + "m";
    }
}
