package com.novisvet.femalegendersync;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.UUID;

public final class FemaleGenderSyncCheck {

    private static void require(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void main(String[] args) {
        // 1. Exact channel constants matching Female-Gender-Mod 5.1.1+mc26.2-fabric
        require("female_gender_mod:clientbound/hello".equals(FemaleGenderSyncPlugin.CH_CB_HELLO),
                "Clientbound hello channel mismatch");
        require("female_gender_mod:serverbound/hello".equals(FemaleGenderSyncPlugin.CH_SB_HELLO),
                "Serverbound hello channel mismatch");
        require("female_gender_mod:clientbound/sync".equals(FemaleGenderSyncPlugin.CH_CB_SYNC),
                "Clientbound sync channel mismatch");
        require("female_gender_mod:serverbound/sync".equals(FemaleGenderSyncPlugin.CH_SB_SYNC),
                "Serverbound sync channel mismatch");
        require(FemaleGenderSyncPlugin.PROTOCOL_VERSION == 2,
                "Mod 5.1.1 SyncHelloPacket.VERSION must be 2");

        // 2. VarInt encoding & hello packet exact bytes
        byte[] hello = FemaleGenderSyncPlugin.encodeHelloPayload(new int[]{2});
        require(Arrays.equals(hello, new byte[]{0x01, 0x02}),
                "Hello payload for [2] must be {0x01, 0x02}, got " + Arrays.toString(hello));

        byte[] multi = FemaleGenderSyncPlugin.encodeHelloPayload(new int[]{2, 128});
        require(Arrays.equals(multi, new byte[]{0x02, 0x02, (byte) 0x80, 0x01}),
                "Multi-version VarInt hello mismatch: " + Arrays.toString(multi));

        // 3. Serverbound hello parsing
        require(FemaleGenderSyncPlugin.decodeHelloVersion(new byte[]{0x02}) == 2,
                "decodeHelloVersion must read VarInt 2");
        require(FemaleGenderSyncPlugin.decodeHelloVersion(new byte[]{}) == -1,
                "Empty hello must return -1");
        require(FemaleGenderSyncPlugin.decodeHelloVersion(new byte[]{(byte) 0x80}) == -1,
                "Truncated VarInt must return -1");

        // 4. Sync payload validation (bounded anti-flood)
        require(!FemaleGenderSyncPlugin.isValidSyncPayload(null), "null payload invalid");
        require(!FemaleGenderSyncPlugin.isValidSyncPayload(new byte[0]), "empty payload invalid");
        require(FemaleGenderSyncPlugin.isValidSyncPayload(new byte[]{1, 2, 3}), "small payload valid");
        require(FemaleGenderSyncPlugin.isValidSyncPayload(new byte[FemaleGenderSyncPlugin.MAX_SYNC_BYTES]),
                "max-sized payload valid");
        require(!FemaleGenderSyncPlugin.isValidSyncPayload(new byte[FemaleGenderSyncPlugin.MAX_SYNC_BYTES + 1]),
                "oversized payload invalid");

        // 5. Clientbound sync encoding: 16-byte big-endian UUID + raw config bytes
        UUID id = UUID.fromString("12345678-9abc-def0-0fed-cba987654321");
        byte[] cfg = new byte[]{0x0A, 0x0B, 0x0C, 0x0D};
        byte[] encoded = FemaleGenderSyncPlugin.encodeClientboundSync(id, cfg);
        require(encoded.length == 16 + cfg.length, "Encoded length must be 16 + config.length");
        ByteBuffer bb = ByteBuffer.wrap(encoded);
        UUID decoded = new UUID(bb.getLong(), bb.getLong());
        byte[] decodedCfg = new byte[cfg.length];
        bb.get(decodedCfg);
        require(id.equals(decoded), "UUID round-trip mismatch");
        require(Arrays.equals(cfg, decodedCfg), "Config bytes round-trip mismatch");

        // 6. Rate limiter (per-player burst guard)
        FemaleGenderSyncPlugin.RateLimiter rl = new FemaleGenderSyncPlugin.RateLimiter(3, 1000L);
        require(rl.allow(id, 1000L), "1st packet allowed");
        require(rl.allow(id, 1100L), "2nd packet allowed");
        require(rl.allow(id, 1200L), "3rd packet allowed");
        require(!rl.allow(id, 1300L), "4th packet in same window blocked");
        require(rl.allow(id, 2001L), "packet after window reset allowed");
        rl.remove(id);
        require(rl.allow(id, 2002L), "packet after remove allowed");

        System.out.println("PASS: FemaleGenderSyncCheck (channels, hello VarInt, UUID+sync codec, bounds, rate limit)");
    }
}
