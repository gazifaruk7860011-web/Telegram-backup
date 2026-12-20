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
    private static final String DEVICE_KEY = "encrypted_device_key";
    private static final String SERVER_URL = "backup_server_url";
    private static final String ALIAS = "telegram_media_backup_device_key";
    private static final String LEGACY_ALIAS = "telegram_media_backup_key";
    private static final int IV_BYTES = 12;

    private final SharedPreferences preferences;

    Secrets(Context context) {
        preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        removeLegacyCredentials();
    }

    void saveDeviceKey(String deviceKey) throws Exception {
        byte[] iv = new byte[IV_BYTES];
        new SecureRandom().nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(), new GCMParameterSpec(128, iv));
        byte[] encrypted = cipher.doFinal(deviceKey.getBytes(StandardCharsets.UTF_8));
        byte[] combined = new byte[iv.length + encrypted.length];
        System.arraycopy(iv, 0, combined, 0, iv.length);
        System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
        if (!preferences.edit().putString(DEVICE_KEY, Base64.encodeToString(combined, Base64.NO_WRAP)).commit()) {
            throw new IllegalStateException("Could not save encrypted device key.");
        }
    }

    String getDeviceKey() throws Exception {
        String encoded = preferences.getString(DEVICE_KEY, null);
        if (encoded == null) return null;
        byte[] combined = Base64.decode(encoded, Base64.NO_WRAP);
        if (combined.length <= IV_BYTES) throw new IllegalStateException("Stored access key data is invalid.");
        byte[] iv = new byte[IV_BYTES];
        byte[] ciphertext = new byte[combined.length - IV_BYTES];
        System.arraycopy(combined, 0, iv, 0, IV_BYTES);
        System.arraycopy(combined, IV_BYTES, ciphertext, 0, ciphertext.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), new GCMParameterSpec(128, iv));
        return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
    }

    void clearDeviceKey() {
        preferences.edit().remove(DEVICE_KEY).remove(SERVER_URL).apply();
        try {
            KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
            keyStore.load(null);
            if (keyStore.containsAlias(ALIAS)) keyStore.deleteEntry(ALIAS);
        } catch (Exception e) {
            throw new IllegalStateException("Could not remove the encrypted device access key.", e);
        }
    }

    String getServerUrl() {
        return preferences.getString(SERVER_URL, "");
    }

    void saveServerUrl(String serverUrl) {
        if (!preferences.edit().putString(SERVER_URL, serverUrl).commit()) {
            throw new IllegalStateException("Could not save the Render server URL.");
        }
    }

    boolean isConsented() {
        return preferences.getBoolean("backup_consent", false)
                && preferences.getInt("consent_version", 0) == 2;
    }

    void setConsented(boolean consented) {
        SharedPreferences.Editor editor = preferences.edit().putBoolean("backup_consent", consented);
        if (consented) editor.putInt("consent_version", 2);
        editor.apply();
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

    private void removeLegacyCredentials() {
        preferences.edit().remove("encrypted_bot_token").remove("channel_id").apply();
        try {
            KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
            keyStore.load(null);
            if (keyStore.containsAlias(LEGACY_ALIAS)) keyStore.deleteEntry(LEGACY_ALIAS);
        } catch (Exception e) {
            throw new IllegalStateException("Could not remove legacy Telegram credentials.", e);
        }
    }
}
