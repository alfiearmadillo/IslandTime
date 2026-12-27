package org.example.islandtime;

import net.minecraft.client.Minecraft;
import net.minecraft.network.protocol.ping.ServerboundPingRequestPacket;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntConsumer;

/**
 * A real round-trip time to the server. Hypixel's tab-list latency (what {@code PlayerInfo.getLatency()}
 * reports) is not a measurement of the connection, so it can read 1 ms on any link.
 *
 * <p>{@link #probe} sends one {@code ServerboundPingRequestPacket}, the packet vanilla sends while the F3
 * network chart is open, and times the {@code ClientboundPongResponsePacket} the server answers with (see
 * {@code PingPongMixin}). Nothing is sent in the background: callers probe at the moment they want a ping,
 * such as when a restart notice arrives. If the server never answers, the callback is never called, so no
 * made-up number is ever reported.
 */
public final class PingTracker {

    private static final long FRESH_NANOS = 30_000_000_000L;
    private static final long FORGET_NANOS = 10_000_000_000L;

    private static final IntConsumer IGNORE = rtt -> { };
    // The probe's payload is System.nanoTime(), which a vanilla probe (a millisecond clock) never matches
    private static final Map<Long, IntConsumer> inFlight = new ConcurrentHashMap<>();

    private static volatile long lastRttNanos = -1;
    private static volatile long lastSeenNanos;

    private PingTracker() {}

    /**
     * Sends one probe. {@code onResult} (may be null) is called from the network thread with the round trip in
     * milliseconds when the reply arrives.
     *
     * @return false if nothing was sent: no connection, or the connection is frozen by /it wifi
     */
    public static boolean probe(IntConsumer onResult) {
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.getConnection() == null || WifiPause.isPaused()) return false;

        long payload = System.nanoTime();
        inFlight.keySet().removeIf(sent -> payload - sent > FORGET_NANOS);
        inFlight.put(payload, onResult == null ? IGNORE : onResult);
        client.getConnection().send(new ServerboundPingRequestPacket(payload));
        return true;
    }

    /** Called from the network thread for every pong; true when it answered one of this class's probes. */
    public static boolean onPong(long payload) {
        IntConsumer callback = inFlight.remove(payload);
        if (callback == null) return false;
        long now = System.nanoTime();
        lastRttNanos = now - payload;
        lastSeenNanos = now;
        callback.accept(toMillis(lastRttNanos));
        return true;
    }

    /** The most recent measured round trip in milliseconds, or -1 if none has come back in the last 30 seconds. */
    public static int latestMillis() {
        long rtt = lastRttNanos;
        return rtt < 0 || System.nanoTime() - lastSeenNanos > FRESH_NANOS ? -1 : toMillis(rtt);
    }

    public static String describeLatest() {
        int ping = latestMillis();
        return ping < 0 ? "?" : ping + "ms";
    }

    private static int toMillis(long nanos) {
        return (int) Math.round(nanos / 1_000_000.0);
    }
}
