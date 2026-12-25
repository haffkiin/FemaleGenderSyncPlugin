package com.novisvet.femalegendersync;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.plugin.messaging.PluginMessageRecipient;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lightweight Paper 26.2 relay plugin for Wildfire's Female Gender Mod v5.1.x (namespace female_gender_mod:*).
 * Handshakes SyncHelloPacket (VERSION = 2) during the configuration phase and relays validated
 * ServerboundSyncPacket -> ClientboundSyncPacket (16-byte UUID + compact AvatarConfig bytes) in play phase.
 */
public class FemaleGenderSyncPlugin extends JavaPlugin implements Listener, PluginMessageListener {

    public static final String CH_CB_HELLO = "female_gender_mod:clientbound/hello";
    public static final String CH_SB_HELLO = "female_gender_mod:serverbound/hello";
    public static final String CH_CB_SYNC = "female_gender_mod:clientbound/sync";
    public static final String CH_SB_SYNC = "female_gender_mod:serverbound/sync";
    public static final int PROTOCOL_VERSION = 2;
    public static final int MAX_SYNC_BYTES = 4096;

    private static final byte[] HELLO_PAYLOAD = encodeHelloPayload(new int[]{PROTOCOL_VERSION});

    private final Map<UUID, byte[]> latestConfigs = new ConcurrentHashMap<>();
    private final Set<UUID> syncedViewers = ConcurrentHashMap.newKeySet();
    private final RateLimiter rateLimiter = new RateLimiter(20, 1000L);
    private boolean debug;

    public static final class RateLimiter {
        private final int maxPerWindow;
        private final long windowMs;
        private final Map<UUID, long[]> buckets = new ConcurrentHashMap<>();

        public RateLimiter(int maxPerWindow, long windowMs) {
            this.maxPerWindow = Math.max(1, maxPerWindow);
            this.windowMs = Math.max(1L, windowMs);
        }

        public boolean allow(UUID playerId, long nowMs) {
            long[] state = buckets.compute(playerId, (k, existing) -> {
                if (existing == null || (nowMs - existing[0]) >= windowMs) {
                    return new long[]{nowMs, 1L};
                }
                existing[1]++;
                return existing;
            });
            return state[1] <= maxPerWindow;
        }

        public void remove(UUID playerId) {
            buckets.remove(playerId);
        }
    }

    // ==================== Pure Codec & Validation Helpers (TDD-tested) ====================

    public static byte[] encodeHelloPayload(int[] versions) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(8);
        writeVarInt(out, versions.length);
        for (int v : versions) {
            writeVarInt(out, v);
        }
        return out.toByteArray();
    }

    public static int decodeHelloVersion(byte[] data) {
        if (data == null || data.length == 0) return -1;
        int numRead = 0;
        int result = 0;
        byte read;
        do {
            if (numRead >= data.length || numRead >= 5) return -1;
            read = data[numRead];
            int value = (read & 0x7F);
            result |= (value << (7 * numRead));
            numRead++;
        } while ((read & 0x80) != 0);
        return result;
    }

    public static boolean isValidSyncPayload(byte[] data) {
        return data != null && data.length > 0 && data.length <= MAX_SYNC_BYTES;
    }

    public static byte[] encodeClientboundSync(UUID uuid, byte[] configBytes) {
        ByteBuffer buf = ByteBuffer.allocate(16 + configBytes.length);
        buf.putLong(uuid.getMostSignificantBits());
        buf.putLong(uuid.getLeastSignificantBits());
        buf.put(configBytes);
        return buf.array();
    }

    private static void writeVarInt(ByteArrayOutputStream out, int value) {
        int v = value;
        while ((v & ~0x7F) != 0) {
            out.write((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.write(v);
    }

    // ==================== Plugin Lifecycle ====================

    @Override
    public void onEnable() {
        saveDefaultConfig();
        debug = getConfig().getBoolean("debug", false);

        var messenger = getServer().getMessenger();
        messenger.registerOutgoingPluginChannel(this, CH_CB_HELLO);
        messenger.registerIncomingPluginChannel(this, CH_SB_HELLO, this);
        messenger.registerOutgoingPluginChannel(this, CH_CB_SYNC);
        messenger.registerIncomingPluginChannel(this, CH_SB_SYNC, this);

        Bukkit.getPluginManager().registerEvents(this, this);
        registerConfigPhaseListener("io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent");
        registerConfigPhaseListener("io.papermc.paper.event.connection.configuration.PlayerConnectionReconfigureEvent");
        getLogger().info("FemaleGenderSyncPlugin enabled (protocol v" + PROTOCOL_VERSION
                + ", channels: " + CH_CB_HELLO + " / " + CH_SB_SYNC + ").");
    }

    @Override
    public void onDisable() {
        var messenger = getServer().getMessenger();
        messenger.unregisterOutgoingPluginChannel(this, CH_CB_HELLO);
        messenger.unregisterIncomingPluginChannel(this, CH_SB_HELLO, this);
        messenger.unregisterOutgoingPluginChannel(this, CH_CB_SYNC);
        messenger.unregisterIncomingPluginChannel(this, CH_SB_SYNC, this);
        latestConfigs.clear();
        syncedViewers.clear();
    }

    // ==================== Configuration-Phase Hello ====================

    @SuppressWarnings("unchecked")
    private void registerConfigPhaseListener(String className) {
        try {
            Class<?> raw = Class.forName(className);
            if (!Event.class.isAssignableFrom(raw)) return;
            Class<? extends Event> eventClass = (Class<? extends Event>) raw;
            Method getConnection = raw.getMethod("getConnection");
            Bukkit.getPluginManager().registerEvent(eventClass, this, EventPriority.NORMAL, (listener, event) -> {
                if (!eventClass.isInstance(event)) return;
                try {
                    Object conn = getConnection.invoke(event);
                    if (conn instanceof PluginMessageRecipient recipient) {
                        recipient.sendPluginMessage(this, CH_CB_HELLO, HELLO_PAYLOAD);
                        if (debug) {
                            getLogger().info("[debug] Sent hello (" + raw.getSimpleName() + ") -> " + conn);
                        }
                    }
                } catch (Throwable t) {
                    if (debug) {
                        getLogger().warning("[debug] Failed sending hello (" + raw.getSimpleName() + "): " + t.getMessage());
                    }
                }
            }, this);
            getLogger().info("Hooked configuration event: " + raw.getSimpleName());
        } catch (ClassNotFoundException e) {
            getLogger().warning("Configuration event not available on this server: " + className);
        } catch (Throwable t) {
            getLogger().warning("Could not hook " + className + ": " + t.getMessage());
        }
    }

    // ==================== Play-Phase Channel Sync ====================

    @EventHandler
    public void onChannelRegister(PlayerRegisterChannelEvent event) {
        if (!CH_CB_SYNC.equals(event.getChannel())) return;
        Player viewer = event.getPlayer();
        syncedViewers.add(viewer.getUniqueId());
        if (debug) {
            getLogger().info("[debug] " + viewer.getName() + " registered " + CH_CB_SYNC + " — sending cached states (" + latestConfigs.size() + ")");
        }
        sendAllCachedTo(viewer);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player viewer = event.getPlayer();
        // Fallback sync after 20 ticks in case channel registration fired before join completed
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (!viewer.isOnline()) return;
            if (viewer.getListeningPluginChannels().contains(CH_CB_SYNC)) {
                syncedViewers.add(viewer.getUniqueId());
                sendAllCachedTo(viewer);
            }
        }, 20L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        latestConfigs.remove(id);
        syncedViewers.remove(id);
        rateLimiter.remove(id);
    }

    @Override
    public void onPluginMessageReceived(String channel, Player sender, byte[] message) {
        if (CH_SB_HELLO.equals(channel)) {
            int ver = decodeHelloVersion(message);
            if (debug) {
                getLogger().info("[debug] Hello reply from " + sender.getName() + ": version=" + ver);
            }
            return;
        }
        if (!CH_SB_SYNC.equals(channel)) return;

        if (!isValidSyncPayload(message)) {
            if (debug) {
                getLogger().warning("[debug] Rejected invalid sync payload from " + sender.getName()
                        + " (len=" + (message == null ? -1 : message.length) + ")");
            }
            return;
        }
        if (!rateLimiter.allow(sender.getUniqueId(), System.currentTimeMillis())) {
            return;
        }

        byte[] copy = message.clone();
        UUID senderId = sender.getUniqueId();
        latestConfigs.put(senderId, copy);
        syncedViewers.add(senderId);

        byte[] packet = encodeClientboundSync(senderId, copy);
        int sent = 0;
        for (Player target : Bukkit.getOnlinePlayers()) {
            if (target.getUniqueId().equals(senderId)) continue;
            if (syncedViewers.contains(target.getUniqueId())
                    || target.getListeningPluginChannels().contains(CH_CB_SYNC)) {
                try {
                    target.sendPluginMessage(this, CH_CB_SYNC, packet);
                    sent++;
                } catch (Throwable t) {
                    if (debug) {
                        getLogger().warning("[debug] Failed sending sync to " + target.getName() + ": " + t.getMessage());
                    }
                }
            }
        }
        if (debug) {
            getLogger().info("[debug] Relayed " + copy.length + "B sync from " + sender.getName() + " to " + sent + " viewer(s).");
        }
    }

    private void sendAllCachedTo(Player viewer) {
        UUID viewerId = viewer.getUniqueId();
        for (Map.Entry<UUID, byte[]> entry : latestConfigs.entrySet()) {
            UUID ownerId = entry.getKey();
            if (ownerId.equals(viewerId)) continue;
            if (Bukkit.getPlayer(ownerId) == null) continue;
            byte[] packet = encodeClientboundSync(ownerId, entry.getValue());
            try {
                viewer.sendPluginMessage(this, CH_CB_SYNC, packet);
            } catch (Throwable ignored) {
            }
        }
    }
}
