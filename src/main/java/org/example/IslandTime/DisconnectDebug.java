package org.example.islandtime;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.protocol.Packet;
import org.example.islandtime.mixin.ConnectionAccessor;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * {@code /it disconnectdebug}: records what the connection does while the player drops and restores
 * their real wifi, so it can be compared with what {@link WifiPause} does. Passive: the monitors only
 * count and time what passes and never hold, change or drop anything. Chat is not recorded.
 *
 * <p>The byte monitor sits just behind the wifi-pause handler, so it sees writes when the game makes
 * them, as the game does during a real outage. The packet monitor sits in front of the game's own
 * handler and names the keep-alive, ping and disconnect style packets as they pass.
 */
public final class DisconnectDebug {

    static final String WIRE_HANDLER = "islandtime_wire_monitor";
    static final String PACKET_HANDLER = "islandtime_packet_monitor";

    private static final Path LOG_DIR = Paths.get("config", "IslandTime", "disconnect-debug");
    private static final DateTimeFormatter FILE_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final DateTimeFormatter LINE_STAMP = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    private static final Object LOCK = new Object();

    /** Silence from the server this long counts as a gap worth a line of its own. */
    private static final long GAP_NANOS = 1_000_000_000L;
    private static final long SECOND_NANOS = 1_000_000_000L;

    private static BufferedWriter out;
    private static Path file;
    private static volatile boolean active;
    private static long startNanos;

    private static final AtomicLong bytesIn = new AtomicLong();
    private static final AtomicLong bytesOut = new AtomicLong();
    private static final AtomicLong packetsIn = new AtomicLong();
    private static final AtomicLong packetsOut = new AtomicLong();
    private static final AtomicLong pingsIn = new AtomicLong();
    private static final AtomicLong pongsOut = new AtomicLong();
    private static volatile long lastInNanos;
    private static volatile long lastOutNanos;

    private static long lastSummaryNanos;
    private static long prevBytesIn, prevBytesOut, prevPacketsIn, prevPacketsOut, prevPings, prevPongs;
    private static boolean hadConnection;

    private DisconnectDebug() {}

    public static boolean isActive() { return active; }

    public static Path currentFile() { return file; }

    public static Path start(Minecraft client) throws IOException {
        synchronized (LOCK) {
            if (active) return file;
            Files.createDirectories(LOG_DIR);
            file = LOG_DIR.resolve("disconnect-" + LocalDateTime.now().format(FILE_STAMP) + ".log");
            out = Files.newBufferedWriter(file);
            startNanos = System.nanoTime();
            active = true;
            bytesIn.set(0); bytesOut.set(0); packetsIn.set(0); packetsOut.set(0); pingsIn.set(0); pongsOut.set(0);
            prevBytesIn = prevBytesOut = prevPacketsIn = prevPacketsOut = prevPings = prevPongs = 0;
            lastInNanos = 0;
            lastOutNanos = 0;
            lastSummaryNanos = startNanos;
            hadConnection = false;
            writeLocked("log", "started; one [net] line per second: in/out = bytes and packets since the last line, "
                    + "sinceIn/sinceOut = time since the server / this client last sent data");
        }
        attach(client);
        return file;
    }

    public static Path stop(String reason) {
        synchronized (LOCK) {
            if (!active) return null;
            writeLocked("log", "stopped (" + reason + ")");
            active = false;
            try {
                out.close();
            } catch (IOException ignored) {
            }
            out = null;
            return file;
        }
    }

    public static String status() {
        return active ? "Recording the connection to " + file : "The disconnect debug log is not running.";
    }

    public static void note(String text) {
        event("note", text);
    }

    public static void event(String tag, String message) {
        if (!active) return;
        synchronized (LOCK) {
            if (active) writeLocked(tag, message);
        }
    }

    /** Called when a connection is established (and on start), to put the monitors on it. */
    public static void attach(Minecraft client) {
        if (!active || client.getConnection() == null) return;
        Connection connection = client.getConnection().getConnection();
        if (connection == null) return;
        Channel channel = ((ConnectionAccessor) connection).islandtime$getChannel();
        if (channel == null) return;

        if (channel.pipeline().get(WIRE_HANDLER) == null) {
            WireMonitor wire = new WireMonitor();
            if (channel.pipeline().get(WifiPause.HANDLER) != null) {
                channel.pipeline().addAfter(WifiPause.HANDLER, WIRE_HANDLER, wire);
            } else {
                channel.pipeline().addFirst(WIRE_HANDLER, wire);
            }
        }
        if (channel.pipeline().get(PACKET_HANDLER) == null) {
            if (channel.pipeline().get("packet_handler") != null) {
                channel.pipeline().addBefore("packet_handler", PACKET_HANDLER, new PacketMonitor());
            } else {
                event("log", "no packet_handler in the pipeline; individual packets will not be named");
            }
        }
        lastInNanos = System.nanoTime();
        lastOutNanos = lastInNanos;
        hadConnection = true;
        event("conn", "monitoring a connection (wifi pause is " + (WifiPause.isPaused() ? "ON" : "off") + ")");
    }

    public static void onDisconnect(ClientPacketListener handler) {
        if (!active) return;
        String reason = "unknown";
        try {
            DisconnectionDetails details = handler.getConnection().getDisconnectionDetails();
            if (details != null) reason = details.reason().getString();
        } catch (RuntimeException ignored) {
        }
        event("conn", "DISCONNECTED: " + reason);
        hadConnection = false;
    }

    /** Client tick: the once-a-second summary line. */
    public static void tick(Minecraft client) {
        if (!active) return;
        long now = System.nanoTime();
        if (now - lastSummaryNanos < SECOND_NANOS) return;
        lastSummaryNanos = now;

        Connection connection = client.getConnection() == null ? null : client.getConnection().getConnection();
        if (connection == null) {
            if (hadConnection) {
                event("conn", "no connection any more");
                hadConnection = false;
            }
            return;
        }

        Channel channel = ((ConnectionAccessor) connection).islandtime$getChannel();
        long bIn = bytesIn.get(), bOut = bytesOut.get(), pIn = packetsIn.get(), pOut = packetsOut.get();
        long pings = pingsIn.get(), pongs = pongsOut.get();
        String line = String.format(Locale.ROOT,
                "in=%dB/%dpk out=%dB/%dpk pingIn=%d pongOut=%d sinceIn=%dms sinceOut=%dms ping=%s active=%s open=%s autoRead=%s wifiPause=%s",
                bIn - prevBytesIn, pIn - prevPacketsIn, bOut - prevBytesOut, pOut - prevPacketsOut,
                pings - prevPings, pongs - prevPongs,
                ageMs(lastInNanos, now), ageMs(lastOutNanos, now), ping(client),
                channel != null && channel.isActive(), channel != null && channel.isOpen(),
                channel != null && channel.config().isAutoRead(), WifiPause.isPaused() ? "ON" : "off");
        prevBytesIn = bIn; prevBytesOut = bOut; prevPacketsIn = pIn; prevPacketsOut = pOut;
        prevPings = pings; prevPongs = pongs;
        event("net", line);
    }

    private static long ageMs(long then, long now) {
        return then == 0 ? -1 : (now - then) / 1_000_000L;
    }

    private static String ping(Minecraft client) {
        if (client.player == null || client.getConnection() == null) return "?";
        PlayerInfo info = client.getConnection().getPlayerInfo(client.player.getUUID());
        return info == null ? "?" : info.getLatency() + "ms";
    }

    private static void writeLocked(String tag, String message) {
        if (out == null) return;
        long elapsed = System.nanoTime() - startNanos;
        try {
            out.write(String.format(Locale.ROOT, "%s +%8.3fs [%s] %s%n",
                    LocalDateTime.now().format(LINE_STAMP), elapsed / 1e9, tag, message));
            out.flush();
        } catch (IOException e) {
            active = false;
        }
    }

    private static void inbound(int bytes) {
        long now = System.nanoTime();
        long before = lastInNanos;
        lastInNanos = now;
        bytesIn.addAndGet(bytes);
        if (before != 0 && now - before >= GAP_NANOS) {
            event("gap", "data from the server resumed after " + (now - before) / 1_000_000L + " ms of silence (first read: " + bytes + " bytes)");
        }
    }

    private static boolean notable(String name) {
        return name.contains("KeepAlive") || name.contains("Disconnect")
                || name.contains("Configuration") || name.contains("Transfer");
    }

    /** Counts and times the finished bytes; sees an exception such as the read timeout before the game does. */
    private static final class WireMonitor extends ChannelDuplexHandler {
        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
            if (msg instanceof ByteBuf buf) inbound(buf.readableBytes());
            ctx.fireChannelRead(msg);
        }

        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
            if (msg instanceof ByteBuf buf) {
                bytesOut.addAndGet(buf.readableBytes());
                lastOutNanos = System.nanoTime();
            }
            ctx.write(msg, promise);
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) throws Exception {
            event("channel", "exception: " + cause.getClass().getName() + ": " + cause.getMessage());
            ctx.fireExceptionCaught(cause);
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) throws Exception {
            event("channel", "inactive: the socket is closed");
            ctx.fireChannelInactive();
        }

        @Override
        public void close(ChannelHandlerContext ctx, ChannelPromise promise) throws Exception {
            event("channel", "close requested by the game");
            ctx.close(promise);
        }
    }

    /** Counts packets and names the ones that say something about the state of the connection. */
    private static final class PacketMonitor extends ChannelDuplexHandler {
        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
            if (msg instanceof Packet<?>) {
                packetsIn.incrementAndGet();
                String name = msg.getClass().getSimpleName();
                if (name.contains("Ping")) pingsIn.incrementAndGet();
                if (notable(name)) event("packet in", name);
            }
            ctx.fireChannelRead(msg);
        }

        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
            if (msg instanceof Packet<?>) {
                packetsOut.incrementAndGet();
                String name = msg.getClass().getSimpleName();
                if (name.contains("Pong")) pongsOut.incrementAndGet();
                if (notable(name)) event("packet out", name);
            }
            ctx.write(msg, promise);
        }
    }
}
