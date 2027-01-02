package org.nobody.multitts.cloud.core;

import java.util.ArrayList;

/**
 * fix159：分段 PCM 暂存器（离线直通/在线 JS 预取共用）。
 *
 * <p>替代 ByteArrayOutputStream：不再在扩容时反复整段复制，也不需要在结束时先
 * toByteArray() 再交给缓存层的 wrapNative() 二次拷贝。缓存路径直接
 * {@link #toNativeWrapped(int)} 一次拼出带 MPC1 头的最终数组。</p>
 */
public final class PcmCaptureBuffer {

    public static final int MAX_NATIVE_ENTRY_BYTES = Mpc1PcmCodec.MAX_NATIVE_ENTRY_BYTES;

    private final long maxBytes;
    private final ArrayList<byte[]> chunks = new ArrayList<>();
    private long size = 0L;
    private boolean overflowed = false;

    public PcmCaptureBuffer(long maxBytes) {
        this.maxBytes = Math.max(0L, maxBytes);
    }

    public boolean append(byte[] pcm, int offset, int length) {
        if (overflowed || pcm == null || length <= 0) return false;
        if (offset < 0 || offset + length > pcm.length) return false;
        if (size + length > maxBytes) {
            overflowed = true;
            return false;
        }
        byte[] copy = new byte[length];
        System.arraycopy(pcm, offset, copy, 0, length);
        chunks.add(copy);
        size += length;
        return true;
    }

    public long size() {
        return size;
    }

    public boolean isOverflowed() {
        return overflowed;
    }

    public void discard() {
        chunks.clear();
        size = 0L;
        overflowed = false;
    }

    public byte[] toByteArray() {
        if (size <= 0L) return new byte[0];
        if (size > Integer.MAX_VALUE) throw new IllegalStateException("captured pcm too large");
        byte[] out = new byte[(int) size];
        int pos = 0;
        for (byte[] c : chunks) {
            System.arraycopy(c, 0, out, pos, c.length);
            pos += c.length;
        }
        return out;
    }

    /**
     * 生成与 CloudPcmCache.putNative 完全同格式的 MPC1 数组（8 字节头 + 偶数长度 PCM）。
     */
    public byte[] toNativeWrapped(int sampleRate) {
        if (overflowed || !Mpc1PcmCodec.isValidSampleRate(sampleRate)) return null;
        int evenLength = (int) (size & ~1L);
        if (evenLength <= 0) return null;
        if (Mpc1PcmCodec.HEADER_BYTES + (long) evenLength > MAX_NATIVE_ENTRY_BYTES) return null;
        byte[] out = new byte[Mpc1PcmCodec.HEADER_BYTES + evenLength];
        Mpc1PcmCodec.writeHeader(out, 0, sampleRate);
        int pos = Mpc1PcmCodec.HEADER_BYTES;
        int remaining = evenLength;
        for (byte[] c : chunks) {
            if (remaining <= 0) break;
            int n = Math.min(c.length, remaining);
            System.arraycopy(c, 0, out, pos, n);
            pos += n;
            remaining -= n;
        }
        return out;
    }
}
