package com.local.svcast;

import java.util.ArrayList;
import java.util.List;

/**
 * H.264 bitstream helpers: MediaCodec emits Annex-B (00 00 01 start codes),
 * WebCodecs with an avcC description expects AVCC (4-byte big-endian lengths).
 */
public final class AvcUtils {
    private AvcUtils() {
    }

    public static List<byte[]> splitAnnexB(byte[] data) {
        List<byte[]> out = new ArrayList<>();
        if (data == null || data.length == 0) return out;
        int i = 0;
        int start = -1;
        boolean found = false;
        while (i + 2 < data.length) {
            if (data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1) {
                if (start >= 0) addNal(out, data, start, i);
                found = true;
                i += 3;
                start = i;
            } else {
                i++;
            }
        }
        if (!found) {
            // Some encoders hand over a bare NAL unit (no start code).
            addNal(out, data, 0, data.length);
            return out;
        }
        if (start >= 0) addNal(out, data, start, data.length);
        return out;
    }

    private static void addNal(List<byte[]> out, byte[] data, int from, int to) {
        int end = to;
        while (end > from && data[end - 1] == 0) end--;
        if (end > from) {
            byte[] nal = new byte[end - from];
            System.arraycopy(data, from, nal, 0, nal.length);
            out.add(nal);
        }
    }

    public static byte[] toAvcc(List<byte[]> nals) {
        int total = 0;
        for (byte[] n : nals) total += 4 + n.length;
        byte[] out = new byte[total];
        int p = 0;
        for (byte[] n : nals) {
            out[p++] = (byte) (n.length >>> 24);
            out[p++] = (byte) (n.length >>> 16);
            out[p++] = (byte) (n.length >>> 8);
            out[p++] = (byte) n.length;
            System.arraycopy(n, 0, out, p, n.length);
            p += n.length;
        }
        return out;
    }

    public static byte[] buildAvcC(byte[] csd0, byte[] csd1) {
        List<byte[]> s0 = splitAnnexB(csd0);
        List<byte[]> s1 = splitAnnexB(csd1);
        byte[] sps = null;
        byte[] pps = null;
        for (byte[] n : s0) {
            int t = n[0] & 0x1f;
            if (t == 7) sps = n;
            else if (t == 8) pps = n;
        }
        for (byte[] n : s1) {
            int t = n[0] & 0x1f;
            if (t == 7) sps = n;
            else if (t == 8) pps = n;
        }
        if (sps == null || pps == null || sps.length < 4) return null;

        byte[] avcC = new byte[11 + sps.length + pps.length];
        int p = 0;
        avcC[p++] = 1;
        avcC[p++] = sps[1];
        avcC[p++] = sps[2];
        avcC[p++] = sps[3];
        avcC[p++] = (byte) 0xFF;
        avcC[p++] = (byte) 0xE1;
        avcC[p++] = (byte) (sps.length >>> 8);
        avcC[p++] = (byte) sps.length;
        System.arraycopy(sps, 0, avcC, p, sps.length);
        p += sps.length;
        avcC[p++] = 1;
        avcC[p++] = (byte) (pps.length >>> 8);
        avcC[p++] = (byte) pps.length;
        System.arraycopy(pps, 0, avcC, p, pps.length);
        return avcC;
    }
}
