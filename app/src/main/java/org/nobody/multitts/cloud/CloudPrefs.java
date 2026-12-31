package org.nobody.multitts.cloud;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.UnrecoverableKeyException;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * 统一配置与敏感凭据管理中心（CloudPrefs）：
 * 1. 收口分散在业务各处的 SharedPreferences 文件名常量与获取入口。
 * 2. 为 API Key / WebDAV 密码等敏感字段提供基于 AndroidKeyStore (AES-256-GCM) 的加密存取，
 *    并在读取时透明兼容历史明文与低版本设备，不破坏存量用户配置。
 */
public final class CloudPrefs {

    public static final String PREFS_CORE = "cloud_tts_prefs";
    public static final String PREFS_UI = "cloud_tts_ui";
    public static final String PREFS_POLY = "cloud_poly_ai";
    public static final String PREFS_WEBDAV = "cloud_webdav_prefs";

    private static final String KEYSTORE_PROVIDER = "AndroidKeyStore";
    private static final String KEY_ALIAS = "multitts_cloud_secrets_v1";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String PREFIX_ENC_V1 = "enc:v1:";
    private static final String PREFIX_OBF_V1 = "obf:v1:";
    private static final int GCM_IV_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final byte[] OBF_MASK = "MultiTTS-Cloud-Mask-v1".getBytes(StandardCharsets.UTF_8);
    private static final java.util.Set<String> FAILED_DECRYPT_KEYS =
            java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<String>());
    private static volatile boolean obfFallbackWarned = false;
    private static volatile boolean decryptWarned = false;
    /** perf177：SecureRandom 只保留一个进程级实例，避免每次加密都重新播种。 */
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    /** perf177：缓存 AndroidKeyStore 取出的 SecretKey，避免每次读写凭据都重新 load KeyStore。 */
    private static volatile SecretKey cachedAesKey = null;
    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();

    public static void recordFailedDecryptKey(String key) {
        if (key != null && !key.isEmpty()) FAILED_DECRYPT_KEYS.add(key);
    }

    public static java.util.List<String> getFailedDecryptKeys() {
        synchronized (FAILED_DECRYPT_KEYS) {
            return new java.util.ArrayList<>(FAILED_DECRYPT_KEYS);
        }
    }

    public static java.util.List<String> getAndClearFailedDecryptKeys() {
        synchronized (FAILED_DECRYPT_KEYS) {
            java.util.List<String> copy = new java.util.ArrayList<>(FAILED_DECRYPT_KEYS);
            FAILED_DECRYPT_KEYS.clear();
            return copy;
        }
    }

    public static boolean isEncryptedV1(String stored) {
        return stored != null && stored.startsWith(PREFIX_ENC_V1);
    }

    private CloudPrefs() {
    }

    public static SharedPreferences core(Context ctx) {
        return ctx.getSharedPreferences(PREFS_CORE, Context.MODE_PRIVATE);
    }

    public static SharedPreferences ui(Context ctx) {
        return ctx.getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE);
    }

    public static SharedPreferences poly(Context ctx) {
        return ctx.getSharedPreferences(PREFS_POLY, Context.MODE_PRIVATE);
    }

    public static SharedPreferences webdav(Context ctx) {
        return ctx.getSharedPreferences(PREFS_WEBDAV, Context.MODE_PRIVATE);
    }

    public static void putSecret(SharedPreferences sp, String key, String plainValue) {
        if (sp == null || key == null) return;
        String encrypted = encryptSecret(plainValue);
        sp.edit().putString(key, encrypted).apply();
    }

    /**
     * 同步落盘版：迁移等“必须先确认密钥已持久化、才能删除明文副本”的场景使用。
     * 返回 true 表示已 commit 成功；加密失败或磁盘不可写时返回 false。
     */
    public static boolean putSecretSync(SharedPreferences sp, String key, String plainValue) {
        if (sp == null || key == null) return false;
        String encrypted = encryptSecret(plainValue);
        // 只有真正的 AndroidKeyStore 密文才算“安全落盘”；obf:v1 只是 XOR 混淆，
        // 必须返回 false，避免迁移逻辑据此删除 SQLite 里的明文副本。
        if (!isEncryptedV1(encrypted)) return false;
        return sp.edit().putString(key, encrypted).commit();
    }

    /** 仅当异常链指向密钥本身失效时才清空缓存；单条密文损坏（AEADBadTag 等）不能连累其他凭据。 */
    static boolean isKeyInvalidation(Throwable t) {
        for (int depth = 0; t != null && depth < 8; depth++, t = t.getCause()) {
            // KeyPermanentlyInvalidatedException 是 InvalidKeyException 的子类，一并覆盖。
            if (t instanceof InvalidKeyException || t instanceof UnrecoverableKeyException) {
                return true;
            }
        }
        return false;
    }

    public static String getSecret(SharedPreferences sp, String key, String defaultValue) {
        if (sp == null || key == null) return defaultValue;
        String stored = sp.getString(key, null);
        if (stored == null) return defaultValue;
        String dec = decryptSecret(stored);
        if (dec.isEmpty() && stored.startsWith(PREFIX_ENC_V1)) {
            recordFailedDecryptKey(key);
        }
        return dec;
    }

    static String encryptSecret(String plainValue) {
        if (plainValue == null || plainValue.isEmpty()) return "";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            SecretKey key = null;
            try {
                key = getOrCreateAesKey();
                if (key != null) {
                    Cipher cipher = Cipher.getInstance(TRANSFORMATION);
                    byte[] iv = new byte[GCM_IV_BYTES];
                    SECURE_RANDOM.nextBytes(iv);
                    cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
                    byte[] ct = cipher.doFinal(plainValue.getBytes(StandardCharsets.UTF_8));
                    byte[] combined = new byte[iv.length + ct.length];
                    System.arraycopy(iv, 0, combined, 0, iv.length);
                    System.arraycopy(ct, 0, combined, iv.length, ct.length);
                    return PREFIX_ENC_V1 + toHex(combined);
                }
            } catch (Exception e) {
                if (isKeyInvalidation(e)) handleKeyFailure(e, key);
                try {
                    android.util.Log.e("CloudPrefs", "Keystore encrypt failed, falling back to obfuscation: " + e.getMessage());
                } catch (Throwable ignored) {}
                if (!obfFallbackWarned) {
                    obfFallbackWarned = true;
                    try {
                        TtsDiagnostics.recordRuntimeWarning("CloudPrefs.encryptSecret",
                                "Keystore 加密不可用，已降级为混淆存储，请重新保存 API Key/密码");
                    } catch (Throwable ignored) {}
                }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !obfFallbackWarned) {
            obfFallbackWarned = true;
            try {
                android.util.Log.e("CloudPrefs", "Keystore key unavailable, falling back to obfuscation");
                TtsDiagnostics.recordRuntimeWarning("CloudPrefs.encryptSecret",
                        "Keystore 密钥不可用，已降级为混淆存储，请重新保存 API Key/密码");
            } catch (Throwable ignored) {}
        }
        return PREFIX_OBF_V1 + toHex(xorBytes(plainValue.getBytes(StandardCharsets.UTF_8)));
    }

    static String decryptSecret(String stored) {
        if (stored == null || stored.isEmpty()) return "";
        if (stored.startsWith(PREFIX_ENC_V1)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                SecretKey key = null;
                try {
                    byte[] combined = fromHex(stored.substring(PREFIX_ENC_V1.length()));
                    if (combined != null && combined.length > GCM_IV_BYTES) {
                        key = getOrCreateAesKey();
                        if (key != null) {
                            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
                            cipher.init(Cipher.DECRYPT_MODE, key,
                                    new GCMParameterSpec(GCM_TAG_BITS, combined, 0, GCM_IV_BYTES));
                            byte[] plain = cipher.doFinal(combined, GCM_IV_BYTES, combined.length - GCM_IV_BYTES);
                            return new String(plain, StandardCharsets.UTF_8);
                        }
                    }
                } catch (Exception e) {
                    if (isKeyInvalidation(e)) handleKeyFailure(e, key);
                    try {
                        android.util.Log.w("CloudPrefs", "enc:v1 decrypt failed (device/key changed? please re-enter key): " + e.getMessage());
                    } catch (Throwable ignored) {}
                    if (!decryptWarned) {
                        decryptWarned = true;
                        try {
                            TtsDiagnostics.recordRuntimeWarning("CloudPrefs.decryptSecret",
                                    "加密凭据无法解密（可能换机或 Keystore 变更），请重新填写并保存");
                        } catch (Throwable ignored) {}
                    }
                    return "";
                }
            }
            return "";
        }
        if (stored.startsWith(PREFIX_OBF_V1)) {
            byte[] raw = fromHex(stored.substring(PREFIX_OBF_V1.length()));
            return raw != null ? new String(xorBytes(raw), StandardCharsets.UTF_8) : "";
        }
        // 兼容历史明文存储
        return stored;
    }

    private static boolean isPermanentKeyLoss(Throwable t) {
        for (int depth = 0; t != null && depth < 8; depth++, t = t.getCause()) {
            if (t instanceof UnrecoverableKeyException) return true;
            if (t.getClass().getName().endsWith("KeyPermanentlyInvalidatedException")) return true;
        }
        return false;
    }

    /**
     * 仅清缓存会导致已永久失效的 KeyStore 别名一直被复用、后续保存永远只能降级混淆；
     * 因此永久失效时删掉坏别名，让下一次 getOrCreateAesKey() 重新生成可用密钥。
     */
    private static synchronized void handleKeyFailure(Throwable e, SecretKey failedKey) {
        if (cachedAesKey != null && cachedAesKey != failedKey) return;
        cachedAesKey = null;
        if (!isPermanentKeyLoss(e) || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
        try {
            KeyStore ks = KeyStore.getInstance(KEYSTORE_PROVIDER);
            ks.load(null);
            if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS);
        } catch (Throwable ignored) {}
    }

    private static synchronized SecretKey getOrCreateAesKey() throws Exception {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null;
        SecretKey cached = cachedAesKey;
        if (cached != null) return cached;
        KeyStore ks = KeyStore.getInstance(KEYSTORE_PROVIDER);
        ks.load(null);
        if (ks.containsAlias(KEY_ALIAS)) {
            KeyStore.Entry entry = ks.getEntry(KEY_ALIAS, null);
            if (entry instanceof KeyStore.SecretKeyEntry) {
                SecretKey existing = ((KeyStore.SecretKeyEntry) entry).getSecretKey();
                cachedAesKey = existing;
                return existing;
            }
        }
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER);
        kg.init(new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(false)
                .build());
        SecretKey generated = kg.generateKey();
        cachedAesKey = generated;
        return generated;
    }

    private static byte[] xorBytes(byte[] input) {
        byte[] out = new byte[input.length];
        for (int i = 0; i < input.length; i++) {
            out[i] = (byte) (input[i] ^ OBF_MASK[i % OBF_MASK.length]);
        }
        return out;
    }

    private static String toHex(byte[] data) {
        char[] out = new char[data.length * 2];
        for (int i = 0; i < data.length; i++) {
            int v = data[i] & 0xFF;
            out[i * 2] = HEX_DIGITS[v >>> 4];
            out[i * 2 + 1] = HEX_DIGITS[v & 0x0F];
        }
        return new String(out);
    }

    private static byte[] fromHex(String hex) {
        if (hex == null || (hex.length() & 1) != 0) return null;
        int len = hex.length() / 2;
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return null;
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }
}
