package org.example.islandtime.mixin;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import org.example.islandtime.ConfigManager;
import org.example.islandtime.IslandTimeConfig;
import org.example.islandtime.SignTextWidth;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.Predicate;

@Mixin(AbstractSignEditScreen.class)
public abstract class AbstractSignEditScreenMixin extends Screen {

    protected AbstractSignEditScreenMixin() {
        super(Component.empty());
    }

    // The server rejects (and disconnects on) sign lines longer than this
    private static final int MAX_LINE_LENGTH = 384;
    private static final int WARNING_COLOR = 0xFFFF5555;

    @Shadow private String[] messages;
    @Shadow private int line;
    @Shadow @Final protected SignBlockEntity sign;

    @Shadow protected abstract float getSignYOffset();
    @Shadow protected abstract Vector3fc getSignTextScale();

    /** Replaces the "must fit on the sign" check that the text field runs on every typed or pasted change. */
    @ModifyArg(
            method = "<init>(Lnet/minecraft/world/level/block/entity/SignBlockEntity;Lnet/minecraft/world/level/block/entity/SignTextSlot;ZLnet/minecraft/network/chat/Component;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/font/TextFieldHelper;<init>(Ljava/util/function/Supplier;Ljava/util/function/Consumer;Ljava/util/function/Supplier;Ljava/util/function/Consumer;Ljava/util/function/Predicate;)V"
            ),
            index = 4
    )
    private Predicate<String> islandtime$allowOverflow(Predicate<String> fitsOnSign) {
        return text -> {
            IslandTimeConfig config = ConfigManager.getConfig();
            if (config != null && config.signs.enabled && config.signs.allowOverflow) {
                return text.length() <= MAX_LINE_LENGTH;
            }
            return fitsOnSign.test(text);
        };
    }

    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void islandtime$drawLineWarnings(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick,
                                             CallbackInfo ci) {
        IslandTimeConfig config = ConfigManager.getConfig();
        if (config == null || !config.signs.enabled || !config.signs.lineWarnings) {
            return;
        }

        int maxWidth = sign.getMaxTextLineWidth();
        int lineHeight = sign.getTextLineHeight();
        Vector3fc scale = getSignTextScale();
        float signY = getSignYOffset();
        int x = Math.round(width / 2f + maxWidth / 2f * scale.x()) + 12;

        for (int i = 0; i < messages.length; i++) {
            int over = SignTextWidth.width(font, messages[i], config.signs.ampersandCodes) - maxWidth;
            if (over > 0) {
                int y = Math.round(signY + (i * lineHeight - messages.length * lineHeight / 2f) * scale.y());
                graphics.text(font, "! +" + over + "px", x, y, WARNING_COLOR, true);
            }
        }
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void addSignButtons(CallbackInfo ci) {
        IslandTimeConfig config = ConfigManager.getConfig();
        if (config == null || !config.signs.enabled) {
            return;
        }

        // "Paste from Clipboard" — pastes clipboard text into the first row only
        addRenderableWidget(
                Button.builder(
                        Component.literal("Paste from Clipboard"),
                        btn -> {
                            String clip = minecraft.keyboardHandler.getClipboard();
                            if (clip != null && !clip.isEmpty()) {
                                // Only paste into the first line
                                String firstLine = clip.split("\n", 2)[0];
                                messages[0] = firstLine;
                                line = 0;
                            }
                        }
                ).bounds(width / 2 - 100, height / 4 + 168, 200, 20).build()
        );

        // "Paste from Config" — pastes all 4 pre-set lines from moulconfig
        addRenderableWidget(
                Button.builder(
                        Component.literal("Paste from Config"),
                        btn -> {
                            IslandTimeConfig cfg = ConfigManager.getConfig();
                            if (cfg != null) {
                                if (!cfg.signs.line1.isEmpty()) messages[0] = cfg.signs.line1;
                                if (!cfg.signs.line2.isEmpty()) messages[1] = cfg.signs.line2;
                                if (!cfg.signs.line3.isEmpty()) messages[2] = cfg.signs.line3;
                                if (!cfg.signs.line4.isEmpty()) messages[3] = cfg.signs.line4;
                                line = messages.length - 1;
                            }
                        }
                ).bounds(width / 2 - 100, height / 4 + 192, 200, 20).build()
        );
    }
}
