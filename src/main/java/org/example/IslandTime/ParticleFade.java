package org.example.islandtime;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

/**
 * The "Fade Near Particles" settings. {@code SingleQuadParticleMixin} multiplies the alpha of each particle by
 * {@link #factor} when it is drawn: 0 (invisible) within the configured distance of the player, rising linearly to
 * 1 over the configured fade width beyond it.
 */
public final class ParticleFade {

    private static String parsedDistanceText = null;
    private static String parsedWidthText = null;
    private static double distance = 0;
    private static double width = 0;

    private ParticleFade() {
    }

    /** The multiplier (0 to 1) for a particle at the given position, or 1 when it should not be faded. */
    public static float factor(double x, double y, double z) {
        IslandTimeConfig config = ConfigManager.getConfig();
        if (config == null) return 1f;

        Minecraft client = Minecraft.getInstance();
        LocalPlayer player = client.player;
        if (player == null) return 1f;

        boolean firstPerson = client.options.getCameraType().isFirstPerson();
        if (!(firstPerson ? config.misc.particleFadeFirstPerson : config.misc.particleFadeThirdPerson)) return 1f;

        parse(config.misc.particleFadeDistanceString, config.misc.particleFadeWidthString);
        if (distance <= 0) return 1f;

        double dx = x - player.getX();
        double dy = y - (player.getY() + player.getBbHeight() / 2.0);
        double dz = z - player.getZ();
        double distSq = dx * dx + dy * dy + dz * dz;
        double outer = distance + width;
        if (distSq >= outer * outer) return 1f;
        if (distSq <= distance * distance) return 0f;
        return (float) ((Math.sqrt(distSq) - distance) / width);
    }

    private static void parse(String distanceText, String widthText) {
        if (distanceText == null || !distanceText.equals(parsedDistanceText)) {
            distance = number(distanceText);
            parsedDistanceText = distanceText;
        }
        if (widthText == null || !widthText.equals(parsedWidthText)) {
            width = number(widthText);
            parsedWidthText = widthText;
        }
    }

    private static double number(String text) {
        if (text == null) return 0;
        try {
            double value = Double.parseDouble(text.trim().replace(',', '.'));
            return Double.isFinite(value) && value > 0 ? value : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
