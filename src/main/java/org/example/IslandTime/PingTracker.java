package org.example.islandtime;

import net.minecraft.client.Minecraft;
import net.minecraft.network.protocol.ping.ServerboundPingRequestPacket;

import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A real round-trip time to the server. Hypixel's tab-list latency (what {@code PlayerInfo.getLatency()}
 * reports) is not a measurement of the connection, so it can read 1 ms on any link.
 *
 * <p>This sends the same {@code ServerboundPingRequestPacket} that vanilla sends while the F3 network chart
 * is open, and times the {@code ClientboundPongResponsePacket} the server answers with (see
 * {@code PingPongMixin}). It only probes while something that shows a ping is switched on, and reports
 * nothing (-1) when no recent answer has come back, so a server that does not answer never gives a made-up
 * number.
 */
public final class PingTracker {

    private static final int KEPT = 5;
    private static final long FRESH_NANOS = 30_000_000_000L;
    private static final int FAST_TICKS = 20;
    private static final int SLOW_TICKS = 100;

    // The probe's own payload is System.nanoTime(), which a vanilla probe (a millisecond clock) never matches
    private static final Set<Long> inFlight = ConcurrentHashMap.newKeySet();
    private static final long[] rtts = new long[KEPT];
    private static final long[] seenAt = new long[KEPT];
    private static int next;
    private static int ticks;

    private PingTracker() {}

    public static void tick(Minecraft client) {
        int interval = interval();
        if (interval == 0 || client.player == null || client.getConnection() == null || WifiPause.isPaused()) return;
        if (++ticks < interval) return;
        ticks = 0;

        if (inFlight.size() > 16) inFlight.clear();
        long payload = System.nanoTime();
        inFlight.add(payload);
        client.getConnection().send(new ServerboundPingRequestPacket(payload));
    }

    private static int interval() {
        if (AltarLog.isActive()) return FAST_TICKS;
        IslandTimeConfig config = ConfigManager.getConfig();
        boolean restartAlerts = config != null && config.chatAlerts.restartEnabled;
        return restartAlerts || DisconnectDebug.isActive() ? SLOW_TICKS : 0;
    }

    /** Called from the network thread for every pong; true when it answered one of this class's probes. */
    public static boolean onPong(long payload) {
        if (!inFlight.remove(payload)) return false;
        long now = System.nanoTime();
        synchronized (rtts) {
            rtts[next] = now - payload;
            seenAt[next] = now;
            next = (next + 1) % KEPT;
        }
        return true;
    }

    /** The median of the recent round trips in milliseconds, or -1 if none has come back lately. */
    public static int pingMillis() {
        long now = System.nanoTime();
        long[] fresh = new long[KEPT];
        int count = 0;
        synchronized (rtts) {
            for (int i = 0; i < KEPT; i++) {
                if (seenAt[i] != 0 && now - seenAt[i] <= FRESH_NANOS) fresh[count++] = rtts[i];
            }
        }
        if (count == 0) return -1;
        Arrays.sort(fresh, 0, count);
        return (int) Math.round(fresh[count / 2] / 1_000_000.0);
    }

    public static String describe() {
        int ping = pingMillis();
        return ping < 0 ? "?" : ping + "ms";
    }
}
