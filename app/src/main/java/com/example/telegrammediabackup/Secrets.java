package com.example.telegrammediabackup;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class Secrets {
    private static final String PREFS = "backup_settings";
    private static final String TOKEN = "encrypted_bot_token";
    private static final String ALIAS = "telegram_media_backup_key";
    private static final int IV_BYTES = 12;

    private final SharedPreferences preferences;

    Secrets(Context context) {
        preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    void saveToken(String token) throws Exception {
        byte[] iv = new byte[IV_BYTES];
        new SecureRandom().nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(), new GCMParameterSpec(128, iv));
        byte[] encrypted = cipher.doFinal(token.getBytes(StandardCharsets.UTF_8));
        byte[] combined = new byte[iv.length + encrypted.length];
        System.arraycopy(iv, 0, combined, 0, iv.length);
        System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
        if (!preferences.edit().putString(TOKEN, Base64.encodeToString(combined, Base64.NO_WRAP)).commit()) {
            throw new IllegalStateException("Could not save encrypted token.");
        }
    }

    String getToken() throws Exception {
        String encoded = preferences.getString(TOKEN, null);
        if (encoded == null) return null;
        byte[] combined = Base64.decode(encoded, Base64.NO_WRAP);
        if (combined.length <= IV_BYTES) throw new IllegalStateException("Stored token data is invalid.");
        byte[] iv = new byte[IV_BYTES];
        byte[] ciphertext = new byte[combined.length - IV_BYTES];
        System.arraycopy(combined, 0, iv, 0, IV_BYTES);
        System.arraycopy(combined, IV_BYTES, ciphertext, 0, ciphertext.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), new GCMParameterSpec(128, iv));
        return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
    }

    void clearToken() {
        preferences.edit().remove(TOKEN).apply();
        try {
            KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
            keyStore.load(null);
            if (keyStore.containsAlias(ALIAS)) keyStore.deleteEntry(ALIAS);
        } catch (Exception e) {
            throw new IllegalStateException("Could not remove the encrypted token key.", e);
        }
    }

    String getChannelId() {
        return preferences.getString("channel_id", "");
    }

    void saveChannelId(String channelId) {
        if (!preferences.edit().putString("channel_id", channelId).commit()) {
            throw new IllegalStateException("Could not save channel ID.");
        }
    }

    boolean isConsented() {
        return preferences.getBoolean("backup_consent", false);
    }

    void setConsented(boolean consented) {
        preferences.edit().putBoolean("backup_consent", consented).apply();
    }

    String getWorkerStatus() {
        return preferences.getString("worker_status", "");
    }

    void setWorkerStatus(String status) {
        preferences.edit().putString("worker_status", status).apply();
    }

    private SecretKey getOrCreateKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        if (keyStore.containsAlias(ALIAS)) {
            return ((KeyStore.SecretKeyEntry) keyStore.getEntry(ALIAS, null)).getSecretKey();
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build());
        return generator.generateKey();
    }
}
