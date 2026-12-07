package org.example.islandtime.mixin;

import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import org.example.islandtime.ChatMessageStore;
import org.example.islandtime.SackIncomeTracker;
import org.example.islandtime.ServerRestartAlertTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Reads all non-overlay system chat packets directly from the network handler, bypassing Fabric
 * API's cancelable {@code ClientReceiveMessageEvents.ALLOW_GAME}/{@code GAME} event chain
 * entirely for sack messages, and feeds sack-income tracking plus the Player List screen's chat
 * mirror for those messages. It also feeds {@link org.example.islandtime.ServerRestartAlertTracker},
 * since a restart warning must not be lost to another mod hiding the message. Ordinary chat is
 * captured by {@link
 * org.example.islandtime.ChatMessageStore} through Fabric's normal game-message event so it is
 * not recorded twice.
 *
 * <p>This exists because other client-side mods (e.g. SkyHanni's "Sack Change Hider" setting)
 * can cancel a game message in {@code ALLOW_GAME} to hide it from the chat HUD. When that
 * happens, Fabric API's {@code GAME} event never fires for that message at all, so both gabagool
 * income tracking and the sack entry in {@link ChatMessageStore}'s mirror (used for the diagnostic
 * shift+right-click component dump in {@code PlayerListScreen}) would silently miss it — even
 * though the underlying packet was still fully received. Hooking {@code handleSystemChat} at
 * {@code HEAD} reads the packet's content before any mod has a chance to react to or cancel it.
 *
 * <p><b>Duplicate-invocation guard:</b> {@code handleSystemChat} starts with
 * {@code PacketUtils.ensureRunningOnSameThread}, so every packet reaches this hook twice: first on
 * the network thread, then again on the main thread once it has been queued there. Guarding by
 * object identity (not content) skips the repeat without any risk of suppressing two separate,
 * genuinely repeated real messages (which would always be different packet instances even if their
 * text happens to match). Remembering only the last packet is not enough: two packets that arrive
 * back to back (the two lines of a restart notice) interleave as A, B, A, B, so each of them
 * would be processed twice. The last few packets are remembered instead.
 */
@Mixin(ClientPacketListener.class)
public class SackChatPacketMixin {

    /** The most recent packet instances this hook processed, compared by identity. */
    @Unique
    private static final ClientboundSystemChatPacket[] islandtime$recentPackets = new ClientboundSystemChatPacket[16];
    @Unique
    private static int islandtime$nextSlot;

    /** True the first time a packet instance is seen; false for the repeat invocation of the same packet. */
    @Unique
    private static boolean islandtime$firstSight(ClientboundSystemChatPacket packet) {
        synchronized (islandtime$recentPackets) {
            for (ClientboundSystemChatPacket seen : islandtime$recentPackets) {
                if (seen == packet) return false;
            }
            islandtime$recentPackets[islandtime$nextSlot] = packet;
            islandtime$nextSlot = (islandtime$nextSlot + 1) % islandtime$recentPackets.length;
            return true;
        }
    }

    @Inject(method = "handleSystemChat", at = @At("HEAD"))
    private void islandtime$onSystemChat(ClientboundSystemChatPacket packet, CallbackInfo ci) {
        if (packet.overlay()) return;
        if (!islandtime$firstSight(packet)) return;
        SackIncomeTracker.onSackChatMessage(packet.content());
        ServerRestartAlertTracker.onChatMessage(packet.content());
        if (SackIncomeTracker.isSackChatMessage(packet.content())) {
            ChatMessageStore.addRawMessage(packet.content());
        }
    }
}
