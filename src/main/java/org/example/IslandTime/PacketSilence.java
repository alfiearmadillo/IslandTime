package org.example.islandtime;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import org.example.islandtime.mixin.ConnectionAccessor;

/**
 * Times how long it has been since any data last arrived from the server, for the Connection Warning widget.
 *
 * <p>A handler at the very front of the connection's netty pipeline notes the time of every read. Raw reads
 * are used rather than decoded packets because any data at all proves the connection is alive. It sits behind
 * {@link WifiPause}'s handler, which is also added at the front later, so a frozen connection counts as silent
 * exactly as a dropped one would.
 */
public final class PacketSilence {

    private static final String HANDLER = "islandtime_packet_silence";

    private static volatile long lastReadNanos;
    private static volatile boolean watching;

    private PacketSilence() {}

    /** Puts the watcher on the current connection. Called when a connection is established. */
    public static void attach(Minecraft client) {
        if (client.getConnection() == null) return;
        Connection connection = client.getConnection().getConnection();
        if (connection == null) return;
        Channel channel = ((ConnectionAccessor) connection).islandtime$getChannel();
        if (channel == null) return;

        if (channel.pipeline().get(HANDLER) == null) channel.pipeline().addFirst(HANDLER, new Watch());
        lastReadNanos = System.nanoTime();
        watching = true;
    }

    public static void detach() {
        watching = false;
    }

    /** Milliseconds since data last arrived, or -1 when there is no connection being watched. */
    public static long silenceMs() {
        if (!watching) return -1;
        return Math.max(0, (System.nanoTime() - lastReadNanos) / 1_000_000L);
    }

    private static final class Watch extends ChannelInboundHandlerAdapter {
        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
            lastReadNanos = System.nanoTime();
            ctx.fireChannelRead(msg);
        }
    }
}
