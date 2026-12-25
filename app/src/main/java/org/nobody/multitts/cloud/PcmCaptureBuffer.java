package org.nobody.multitts.cloud;

import java.util.ArrayList;

/**
 * fix159：分段 PCM 暂存器（离线直通/在线 JS 预取共用）。
 *
 * <p>替代 ByteArrayOutputStream：不再在扩容时反复整段复制，也不需要在结束时先
 * toByteArray() 再交给 CloudPcmCache.wrapNative() 二次拷贝。缓存路径直接
 * {@link #toNativeWrapped(int)} 一次拼出带 MPC1 头的最终数组，随后即可零拷贝交给
 * CloudPcmCache 的异步落盘队列。</p>
 */
final class PcmCaptureBuffer {

    private static final byte[] NATIVE_MAGIC = new byte[] {'M', 'P', 'C', '1'};

    private final long maxBytes;
    private final ArrayList<byte[]> chunks = new ArrayList<>();
    private long size = 0L;
    private boolean overflowed = false;

    PcmCaptureBuffer(long maxBytes) {
        this.maxBytes = Math.max(0L, maxBytes);
    }

    boolean append(byte[] pcm, int offset, int length) {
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

    long size() {
        return size;
    }

    boolean isOverflowed() {
        return overflowed;
    }

    void discard() {
        chunks.clear();
        size = 0L;
        overflowed = false;
    }

    byte[] toByteArray() {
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
     * 返回数组由调用方独占，可直接交给 owned 版缓存入口。
     */
    byte[] toNativeWrapped(int sampleRate) {
        if (overflowed || sampleRate < 8000 || sampleRate > 96000) return null;
        int evenLength = (int) (size & ~1L);
        if (evenLength <= 0) return null;
        if (8L + evenLength > CloudPcmCache.MAX_ENTRY_BYTES) return null;
        byte[] out = new byte[8 + evenLength];
        System.arraycopy(NATIVE_MAGIC, 0, out, 0, 4);
        out[4] = (byte) ((sampleRate >>> 24) & 0xFF);
        out[5] = (byte) ((sampleRate >>> 16) & 0xFF);
        out[6] = (byte) ((sampleRate >>> 8) & 0xFF);
        out[7] = (byte) (sampleRate & 0xFF);
        int pos = 8;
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