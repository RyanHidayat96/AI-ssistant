package com.aissistant.app.data;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.UnrecoverableKeyException;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Android-keystore encrypted credential store. Metadata keeps only opaque references. */
final class AndroidKeystoreProviderSecretStore implements ProviderSecretStore {
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "com.aissistant.provider-secrets.v1";
    private static final String PREF = "aissistant.provider-secrets.v1";
    private static final String PREFIX = "keystore:v1:";
    private static final int TAG_BITS = 128;

    private final SharedPreferences encryptedRows;

    AndroidKeystoreProviderSecretStore(Context context) {
        encryptedRows = context.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    @Override public synchronized String putProviderSecret(String providerId, String secret) {
        String value = secret == null ? "" : secret.trim();
        if (value.isEmpty()) return "";
        try {
            String reference = PREFIX + stableId(providerId);
            String row;
            try {
                row = encryptRow(value, false);
            } catch (UnrecoverableKeyException | InvalidKeyException keyErr) {
                Log.w("AIssistant", "Keystore key invalid; recreating alias: " + keyErr.getClass().getSimpleName());
                row = encryptRow(value, true);
            }
            if (!encryptedRows.edit().putString(reference, row).commit()) {
                Log.e("AIssistant", "Failed to commit encrypted provider secret row");
                return "";
            }
            return reference;
        } catch (Throwable err) {
            Log.e("AIssistant", "Keystore write failed: " + err.getClass().getSimpleName() + ": " + err.getMessage());
            return "";
        }
    }

    private static String encryptRow(String value, boolean recreateKey) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key(recreateKey));
        byte[] iv = cipher.getIV();
        if (iv == null || iv.length == 0) {
            throw new IllegalStateException("AndroidKeyStore returned empty GCM IV");
        }
        byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(iv, Base64.NO_WRAP) + "."
                + Base64.encodeToString(encrypted, Base64.NO_WRAP);
    }

    @Override public synchronized String readProviderSecret(String reference) {
        if (!validReference(reference)) return "";
        try {
            String row = encryptedRows.getString(reference, "");
            int dot = row == null ? -1 : row.indexOf('.');
            if (dot <= 0 || dot >= row.length() - 1) return "";
            byte[] iv = Base64.decode(row.substring(0, dot), Base64.NO_WRAP);
            byte[] encrypted = Base64.decode(row.substring(dot + 1), Base64.NO_WRAP);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (Throwable err) {
            Log.e("AIssistant", "Keystore read failed: " + err.getClass().getSimpleName() + ": " + err.getMessage());
            return "";
        }
    }

    @Override public synchronized void deleteProviderSecret(String reference) {
        if (validReference(reference)) encryptedRows.edit().remove(reference).apply();
    }

    private static boolean validReference(String reference) {
        return reference != null && reference.matches("keystore:v1:[0-9a-f]{24}");
    }

    private static String stableId(String providerId) throws Exception {
        String source = providerId == null ? "" : providerId.trim();
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(source.getBytes(StandardCharsets.UTF_8));
        StringBuilder out = new StringBuilder(24);
        for (int i = 0; i < 12; i++) out.append(String.format(java.util.Locale.ROOT, "%02x", digest[i] & 0xff));
        return out.toString();
    }

    private static SecretKey key(boolean recreate) throws Exception {
        KeyStore store = KeyStore.getInstance(KEYSTORE);
        store.load(null);
        if (recreate && store.containsAlias(KEY_ALIAS)) {
            store.deleteEntry(KEY_ALIAS);
        }
        SecretKey current = (SecretKey) store.getKey(KEY_ALIAS, null);
        if (current != null) return current;
        if (Build.VERSION.SDK_INT < 23) throw new IllegalStateException("Android Keystore requires API 23");
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return generator.generateKey();
    }
}
