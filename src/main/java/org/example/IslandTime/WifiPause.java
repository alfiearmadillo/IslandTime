package org.example.islandtime;

import com.mojang.blaze3d.platform.InputConstants;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.util.ReferenceCountUtil;
import io.netty.buffer.ByteBuf;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;
import net.minecraft.network.protocol.game.ServerboundChatCommandSignedPacket;
import org.example.islandtime.mixin.ConnectionAccessor;

import java.nio.channels.ClosedChannelException;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Freezes the connection to the server the way a short wifi drop does, and releases it again.
 *
 * <p>This works on the bytes, not on the game's packets. When wifi drops, the TCP connection is still
 * open: the game keeps writing into the operating system's send buffer, the bytes simply do not leave,
 * and what the server sends does not arrive until the link is back, when it all comes through in order.
 * So while frozen:
 * <ul>
 *   <li>Outgoing: a handler at the very end of the netty pipeline (after encoding, compression and
 *       encryption) holds every write and flush, and writes them out unchanged, in order, on release.</li>
 *   <li>Incoming: the channel stops reading, so the server's bytes wait in the operating system's
 *       receive buffer and are read, in order, on release.</li>
 * </ul>
 * Nothing is dropped, copied or edited, and the game's own keep-alive and 30 second read timeout behave
 * exactly as they do on a real outage.
 */
public final class WifiPause {

    static final String HANDLER = "islandtime_wifi_pause";
    private static final String COMMAND_WATCH = "islandtime_command_watch";
    private static final String PREFIX = "[IslandTime] ";
    private static final int MODE_CONTAINS = 0;
    private static final int MODE_STARTS_WITH = 1;
    private static final int MODE_REGEX = 2;

    /** SDL_SCANCODE_COUNT: the size of the keyboard state InputConstants.isKeyDown reads. */
    private static final int SDL_SCANCODE_COUNT = 512;

    private static volatile boolean paused;
    private static long pausedAtNanos;
    private static Channel heldChannel;
    private static Hold hold;
    private static boolean keyWasDown;

    private static String patternKey;
    private static Pattern pattern;

    private WifiPause() {}

    public static boolean isPaused() { return paused; }

    public static long pausedForMs() {
        return paused ? (System.nanoTime() - pausedAtNanos) / 1_000_000L : 0;
    }

    public static void register() {
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!overlay) onChat(message);
        });
        ClientReceiveMessageEvents.CHAT.register((message, signed, sender, type, timestamp) -> onChat(message));
    }

    public static void toggle(Minecraft client) {
        if (paused) resume(client, "command");
        else pause(client, "command");
    }

    /** Freezes the connection. Returns false (and says why in chat) if it could not be. */
    public static boolean pause(Minecraft client, String reason) {
        if (paused) {
            send(client, "The connection is already frozen.", ChatFormatting.YELLOW);
            return false;
        }
        if (client.hasSingleplayerServer() || client.isLocalServer()) {
            send(client, "There is no wifi between you and a singleplayer world. Join a server first.", ChatFormatting.YELLOW);
            return false;
        }
        Channel channel = currentChannel(client);
        if (channel == null || !channel.isActive()) {
            send(client, "You are not connected to a server.", ChatFormatting.YELLOW);
            return false;
        }

        Hold h = new Hold();
        if (channel.pipeline().get(HANDLER) != null) channel.pipeline().remove(HANDLER);
        channel.pipeline().addFirst(HANDLER, h);
        hold = h;
        heldChannel = channel;
        pausedAtNanos = System.nanoTime();
        paused = true;
        channel.eventLoop().execute(h::startHolding);

        DisconnectDebug.event("wifi", "FROZEN (" + reason + ")");
        send(client, "Wifi OFF: connection frozen (" + reason + "). /it wifi again to bring it back.", ChatFormatting.RED);
        return true;
    }

    /** Releases the connection. Returns false if it was not frozen. */
    public static boolean resume(Minecraft client, String reason) {
        if (!paused) {
            send(client, "The connection is not frozen.", ChatFormatting.YELLOW);
            return false;
        }
        long heldMs = pausedForMs();
        Channel channel = heldChannel;
        Hold h = hold;
        clear();

        DisconnectDebug.event("wifi", "RELEASED (" + reason + ") after " + heldMs + " ms");
        send(client, "Wifi ON: connection released (" + reason + ") after " + formatMs(heldMs) + ".", ChatFormatting.GREEN);
        if (channel != null && h != null) {
            channel.eventLoop().execute(() -> {
                try {
                    int[] released = h.release();
                    DisconnectDebug.event("wifi", "wrote out " + released[0] + " held writes, " + released[1] + " bytes");
                } catch (Throwable t) {
                    DisconnectDebug.event("wifi", "release task failed: " + t);
                }
                // Nothing is held any more, and a later freeze adds a fresh handler under the same name
                if (channel.pipeline().get(HANDLER) == h) channel.pipeline().remove(h);
            });
        }
        return true;
    }

    /** Forgets the frozen state without writing anything, for when the connection it belonged to is gone. */
    public static void reset() {
        if (paused) DisconnectDebug.event("wifi", "connection ended while frozen, state cleared");
        clear();
    }

    public static String status() {
        if (!paused) return "Wifi is on: the connection is not frozen.";
        return "Wifi is off: the connection has been frozen for " + formatMs(pausedForMs()) + ".";
    }

    /** Client tick: auto unpause, keybind, and dropping the state if the connection went away. */
    public static void tick(Minecraft client) {
        IslandTimeConfig config = ConfigManager.getConfig();
        if (paused) {
            if (heldChannel == null || !heldChannel.isActive()) {
                reset();
            } else if (config != null && config.wifiPause.autoUnpause
                    && pausedForMs() >= config.wifiPause.autoUnpauseMs) {
                resume(client, "auto unpause");
            }
        }
        if (config != null && config.wifiPause.afterCommand) watchCommands(client);

        int key = config != null ? config.wifiPause.keybind : -1;
        // Unbound is stored as 0 or -1; the keyboard state only covers the key codes SDL knows
        boolean down = key > 0 && key < SDL_SCANCODE_COUNT && InputConstants.isKeyDown(key);
        boolean pressed = down && !keyWasDown;
        keyWasDown = down;
        if (pressed && client.gui.screen() == null && client.player != null && client.level != null) {
            toggle(client);
        }
    }

    /** Puts the command watcher on the current connection if it is not there yet. */
    private static void watchCommands(Minecraft client) {
        Channel channel = currentChannel(client);
        if (channel == null || !channel.isActive() || channel.pipeline().get(COMMAND_WATCH) != null) return;
        // Next to the game's own handler, where outgoing packets are still packets (not yet bytes)
        if (channel.pipeline().get("packet_handler") != null) {
            channel.pipeline().addBefore("packet_handler", COMMAND_WATCH, new CommandWatch());
        }
    }

    /** Runs on the client thread once a command has been written out to the connection. */
    private static void onCommandSent(String command) {
        if (paused) return;
        IslandTimeConfig config = ConfigManager.getConfig();
        if (config == null || !config.wifiPause.afterCommand) return;
        String needle = config.wifiPause.afterCommandText == null ? "" : config.wifiPause.afterCommandText.strip();
        if (needle.startsWith("/")) needle = needle.substring(1);
        if (needle.isEmpty()) return;

        Minecraft client = Minecraft.getInstance();
        if (matches(client, command, needle, config.wifiPause.afterCommandMode, config.wifiPause.afterCommandIgnoreCase)) {
            pause(client, "after /" + command);
        }
    }

    static void onChat(Component message) {
        if (paused || message == null) return;
        IslandTimeConfig config = ConfigManager.getConfig();
        if (config == null || !config.wifiPause.chatTrigger) return;
        String needle = config.wifiPause.chatTriggerText;
        if (needle == null || needle.isEmpty()) return;

        Minecraft client = Minecraft.getInstance();
        if (matches(client, message.getString(), needle, config.wifiPause.chatTriggerMode, config.wifiPause.chatTriggerIgnoreCase)) {
            pause(client, "chat trigger");
        }
    }

    private static boolean matches(Minecraft client, String text, String needle, int mode, boolean ignoreCase) {
        switch (mode) {
            case MODE_STARTS_WITH:
                return text.regionMatches(ignoreCase, 0, needle, 0, needle.length());
            case MODE_REGEX: {
                Pattern p = regex(client, needle, ignoreCase);
                return p != null && p.matcher(text).find();
            }
            case MODE_CONTAINS:
            default:
                return ignoreCase
                        ? text.toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT))
                        : text.contains(needle);
        }
    }

    private static Pattern regex(Minecraft client, String source, boolean ignoreCase) {
        String key = ignoreCase + ":" + source;
        if (!key.equals(patternKey)) {
            patternKey = key;
            try {
                pattern = Pattern.compile(source, ignoreCase ? Pattern.CASE_INSENSITIVE : 0);
            } catch (PatternSyntaxException e) {
                pattern = null;
                send(client, "The Wifi Pause chat trigger is not a valid regular expression: " + e.getDescription(), ChatFormatting.RED);
            }
        }
        return pattern;
    }

    private static void clear() {
        paused = false;
        heldChannel = null;
        hold = null;
    }

    private static Channel currentChannel(Minecraft client) {
        if (client.getConnection() == null) return null;
        Connection connection = client.getConnection().getConnection();
        return connection == null ? null : ((ConnectionAccessor) connection).islandtime$getChannel();
    }

    private static String formatMs(long ms) {
        return ms < 1000 ? ms + " ms" : String.format(Locale.ROOT, "%.1f s", ms / 1000.0);
    }

    private static void send(Minecraft client, String message, ChatFormatting colour) {
        if (client.player == null) return;
        client.player.sendSystemMessage(Component.literal(PREFIX + message).withStyle(colour));
    }

    /**
     * Notes the commands the game sends and, once one has been written to the connection, hands it to
     * {@link #onCommandSent}. Never holds, changes or delays the packet itself.
     */
    private static final class CommandWatch extends ChannelDuplexHandler {
        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
            String command = null;
            if (!paused) {
                if (msg instanceof ServerboundChatCommandPacket packet) command = packet.command();
                else if (msg instanceof ServerboundChatCommandSignedPacket packet) command = packet.command();
            }
            if (command == null) {
                ctx.write(msg, promise);
                return;
            }
            String sent = command;
            ChannelPromise target = promise.isVoid() ? ctx.newPromise() : promise;
            target.addListener(future -> {
                if (future.isSuccess()) Minecraft.getInstance().execute(() -> onCommandSent(sent));
            });
            ctx.write(msg, target);
        }
    }

    /**
     * Sits first in the pipeline, so it sees the finished bytes just before they reach the socket. Only
     * ever touched from the channel's event loop, apart from being added to the pipeline.
     */
    private static final class Hold extends ChannelDuplexHandler {
        private record Held(Object message, ChannelPromise promise) {}

        private final ArrayDeque<Held> queue = new ArrayDeque<>();
        private ChannelHandlerContext context;
        private boolean holding;
        private boolean flushWanted;
        private boolean autoReadBefore = true;

        @Override
        public void handlerAdded(ChannelHandlerContext ctx) {
            context = ctx;
        }

        @Override
        public void handlerRemoved(ChannelHandlerContext ctx) {
            discard();
        }

        void startHolding() {
            if (context == null) {
                DisconnectDebug.event("wifi", "freeze could not start: handler has no context yet");
                return;
            }
            holding = true;
            autoReadBefore = context.channel().config().isAutoRead();
            context.channel().config().setAutoRead(false);
            DisconnectDebug.event("wifi", "holding started (autoRead was " + autoReadBefore + ")");
        }

        /** Writes out everything held, in the order it was written, and starts reading again. */
        int[] release() {
            int writes = 0;
            int bytes = 0;
            holding = false;
            try {
                if (context == null || !context.channel().isActive()) {
                    DisconnectDebug.event("wifi", "release: channel is not active, dropping " + queue.size() + " held writes");
                    discard();
                    return new int[] {0, 0};
                }
                Held held;
                while ((held = queue.poll()) != null) {
                    int size = held.message() instanceof ByteBuf buf ? buf.readableBytes() : 0;
                    try {
                        context.write(held.message(), held.promise());
                        writes++;
                        bytes += size;
                    } catch (RuntimeException e) {
                        DisconnectDebug.event("wifi", "release: a held write failed: " + e);
                        held.promise().tryFailure(e);
                    }
                }
                context.flush();
            } catch (Throwable t) {
                DisconnectDebug.event("wifi", "release failed: " + t);
            } finally {
                flushWanted = false;
                // Reading must come back even if writing out failed, or the connection would sit silent until it times out
                if (autoReadBefore && context != null) context.channel().config().setAutoRead(true);
            }
            return new int[] {writes, bytes};
        }

        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
            if (holding) queue.add(new Held(msg, promise));
            else ctx.write(msg, promise);
        }

        @Override
        public void flush(ChannelHandlerContext ctx) throws Exception {
            if (holding) flushWanted = true;
            else ctx.flush();
        }

        @Override
        public void close(ChannelHandlerContext ctx, ChannelPromise promise) throws Exception {
            discard();
            ctx.close(promise);
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) throws Exception {
            discard();
            ctx.fireChannelInactive();
        }

        private void discard() {
            Held held;
            while ((held = queue.poll()) != null) {
                ReferenceCountUtil.release(held.message());
                held.promise().tryFailure(new ClosedChannelException());
            }
        }
    }
}
