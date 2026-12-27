package org.example.islandtime;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/**
 * Screen for repositioning the Connection Warning widget. Drag it anywhere, scroll to resize it; the position
 * is stored as a screen percentage in the config and saved on close.
 */
public class ConnectionWarningHudScreen extends Screen {

    private static final int SCALE_STEP = 5;
    private static final long PREVIEW_SILENCE_MS = 3200;

    private boolean dragging;
    private int dragOffsetX;
    private int dragOffsetY;
    private int widgetX;
    private int widgetY;

    public ConnectionWarningHudScreen() {
        super(Component.literal("Connection Warning Widget"));
    }

    @Override
    protected void init() {
        super.init();
        widgetX = ConnectionWarningHud.getX();
        widgetY = ConnectionWarningHud.getY();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor context, int mouseX, int mouseY, float delta) {
        context.fill(0, 0, width, height, 0xC0101010);

        Component hint = Component.literal("Drag the widget to move it, scroll to resize it ("
                        + ConnectionWarningHud.getScalePercent() + "%) — press ESC to save")
                .withStyle(ChatFormatting.GOLD);
        context.text(font, hint, width / 2 - font.width(hint) / 2, 6, -1, true);

        ConnectionWarningHud.render(context, widgetX, widgetY, PREVIEW_SILENCE_MS);
        super.extractRenderState(context, mouseX, mouseY, delta);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) return true;

        double mouseX = scaledMouseX();
        double mouseY = scaledMouseY();
        if (mouseX >= widgetX && mouseX <= widgetX + ConnectionWarningHud.getWidth()
                && mouseY >= widgetY && mouseY <= widgetY + ConnectionWarningHud.getHeight()) {
            dragging = true;
            dragOffsetX = (int) (mouseX - widgetX);
            dragOffsetY = (int) (mouseY - widgetY);
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double deltaX, double deltaY) {
        if (!dragging) return super.mouseDragged(event, deltaX, deltaY);
        widgetX = (int) scaledMouseX() - dragOffsetX;
        widgetY = (int) scaledMouseY() - dragOffsetY;
        clampWidgetToScreen();
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (verticalAmount == 0) return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
        ConnectionWarningHud.setScalePercent(
                ConnectionWarningHud.getScalePercent() + (int) Math.signum(verticalAmount) * SCALE_STEP);
        clampWidgetToScreen();
        return true;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        dragging = false;
        return super.mouseReleased(event);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.key() == InputConstants.KEY_ESCAPE || event.key() == InputConstants.KEY_E) {
            this.onClose();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void removed() {
        ConnectionWarningHud.setPosition(widgetX, widgetY);
        ConfigManager.saveToFile();
        super.removed();
    }

    private void clampWidgetToScreen() {
        widgetX = Math.max(0, Math.min(Math.max(0, width - ConnectionWarningHud.getWidth()), widgetX));
        widgetY = Math.max(0, Math.min(Math.max(0, height - ConnectionWarningHud.getHeight()), widgetY));
        ConnectionWarningHud.setPosition(widgetX, widgetY);
    }

    private static double scaledMouseX() {
        Minecraft client = Minecraft.getInstance();
        return client.mouseHandler.xpos() * (double) client.getWindow().getGuiScaledWidth()
                / (double) client.getWindow().getScreenWidth();
    }

    private static double scaledMouseY() {
        Minecraft client = Minecraft.getInstance();
        return client.mouseHandler.ypos() * (double) client.getWindow().getGuiScaledHeight()
                / (double) client.getWindow().getScreenHeight();
    }
}
