package org.example.islandtime;

import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.util.Locale;

/**
 * The "No packets received for 3.2s" widget, in the style of the Source engine's connection problem notice: it
 * appears once nothing has arrived from the server for the configured time, with a running timer, and goes
 * away as soon as data arrives again. See {@link PacketSilence}.
 *
 * <p>The position is stored as a screen percentage in the config, like the Critter Safari widget, and is
 * moved in {@link ConnectionWarningHudScreen}.
 */
public final class ConnectionWarningHud {

    private static final int PADDING = 4;
    private static final int BG_COLOR = 0xC0000000;
    private static final int BORDER_COLOR = 0xFFAA0000;
    private static final int TEXT_COLOR = 0xFFFF5555;

    private static final int MIN_SCALE = 50;
    private static final int MAX_SCALE = 300;

    /** Fixes the widget's width, so it does not jitter as the digits of the timer change. */
    private static final String WIDEST_TEXT = "No packets received for 88.8s";

    private ConnectionWarningHud() {}

    public static void register() {
        HudElementRegistry.attachElementBefore(
                VanillaHudElements.CHAT,
                Identifier.fromNamespaceAndPath("islandtime", "connection_warning"),
                (graphics, deltaTracker) -> renderHud(graphics));
    }

    private static void renderHud(GuiGraphicsExtractor context) {
        Minecraft client = Minecraft.getInstance();
        IslandTimeConfig config = ConfigManager.getConfig();
        if (client == null || client.player == null || config == null) return;
        if (!config.connectionWarning.enabled || client.gui.hud.isHidden() || client.isLocalServer()) return;
        // The move screen draws its own preview
        if (client.gui.screen() instanceof ConnectionWarningHudScreen) return;

        long silence = PacketSilence.silenceMs();
        if (silence < 0 || silence < config.connectionWarning.minMs) return;
        render(context, getX(), getY(), silence);
    }

    /** Draws the widget with its top-left corner at the given position, honouring the widget scale. */
    public static void render(GuiGraphicsExtractor context, int x, int y, long silenceMs) {
        Font font = Minecraft.getInstance().font;
        int width = getBaseWidth();
        int height = getBaseHeight();
        String text = String.format(Locale.ROOT, "No packets received for %.1fs", silenceMs / 1000.0);

        context.pose().pushMatrix();
        context.pose().translate((float) x, (float) y);
        context.pose().scale(getScale(), getScale());
        context.fill(0, 0, width, height, BG_COLOR);
        context.fill(0, 0, width, 1, BORDER_COLOR);
        context.fill(0, height - 1, width, height, BORDER_COLOR);
        context.fill(0, 0, 1, height, BORDER_COLOR);
        context.fill(width - 1, 0, width, height, BORDER_COLOR);
        Component line = Component.literal(text);
        context.text(font, line, (width - font.width(line)) / 2, PADDING + 1, TEXT_COLOR, true);
        context.pose().popMatrix();
    }

    private static int getBaseWidth() {
        return Minecraft.getInstance().font.width(WIDEST_TEXT) + PADDING * 2;
    }

    private static int getBaseHeight() {
        return Minecraft.getInstance().font.lineHeight + PADDING * 2 + 1;
    }

    public static int getWidth() {
        return Math.round(getBaseWidth() * getScale());
    }

    public static int getHeight() {
        return Math.round(getBaseHeight() * getScale());
    }

    // -------------------------------------------------------------------------
    // Scale and position (stored as a percentage of the free screen space)
    // -------------------------------------------------------------------------

    public static float getScale() {
        return getScalePercent() / 100.0f;
    }

    public static int getScalePercent() {
        IslandTimeConfig config = ConfigManager.getConfig();
        return config == null ? 100 : clampScale(config.connectionWarning.hudScale);
    }

    public static void setScalePercent(int percent) {
        IslandTimeConfig config = ConfigManager.getConfig();
        if (config != null) config.connectionWarning.hudScale = clampScale(percent);
    }

    public static int getX() {
        int free = Math.max(0, Minecraft.getInstance().getWindow().getGuiScaledWidth() - getWidth());
        return Math.round(free * getXPercent() / 100.0f);
    }

    public static int getY() {
        int free = Math.max(0, Minecraft.getInstance().getWindow().getGuiScaledHeight() - getHeight());
        return Math.round(free * getYPercent() / 100.0f);
    }

    private static int getXPercent() {
        IslandTimeConfig config = ConfigManager.getConfig();
        return config == null ? 50 : clampPercent(config.connectionWarning.hudX);
    }

    private static int getYPercent() {
        IslandTimeConfig config = ConfigManager.getConfig();
        return config == null ? 10 : clampPercent(config.connectionWarning.hudY);
    }

    /** Stores a new widget position, converting screen pixels back into percentages. */
    public static void setPosition(int x, int y) {
        IslandTimeConfig config = ConfigManager.getConfig();
        if (config == null) return;
        Minecraft client = Minecraft.getInstance();
        int freeX = Math.max(1, client.getWindow().getGuiScaledWidth() - getWidth());
        int freeY = Math.max(1, client.getWindow().getGuiScaledHeight() - getHeight());
        config.connectionWarning.hudX = clampPercent(Math.round(x * 100.0f / freeX));
        config.connectionWarning.hudY = clampPercent(Math.round(y * 100.0f / freeY));
    }

    private static int clampScale(int percent) {
        return Math.max(MIN_SCALE, Math.min(MAX_SCALE, percent));
    }

    private static int clampPercent(int value) {
        return Math.max(0, Math.min(100, value));
    }
}
