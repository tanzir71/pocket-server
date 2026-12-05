package dev.tanzir.pocketserver;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class SecretStore {
    static final String CF_API_TOKEN = "cloudflare_api_token";
    static final String CF_TUNNEL_TOKEN = "cloudflare_tunnel_token";

    private static final String FILE = "private_secrets";
    private static final String KEY_ALIAS = "pocket_server_secrets_v1";

    private SecretStore() {}

    static void put(Context context, String name, String value) {
        SharedPreferences preferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        if (value == null || value.isBlank()) {
            preferences.edit().remove(name).apply();
            return;
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key());
            byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            String encoded = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP)
                    + "." + Base64.encodeToString(encrypted, Base64.NO_WRAP);
            preferences.edit().putString(name, encoded).apply();
        } catch (Exception exception) {
            throw new IllegalStateException("Android could not secure the Cloudflare credential.", exception);
        }
    }

    static String get(Context context, String name) {
        String encoded = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getString(name, "");
        if (encoded == null || encoded.isBlank()) return "";
        try {
            String[] parts = encoded.split("\\.", 2);
            if (parts.length != 2) throw new IllegalArgumentException("Invalid encrypted value");
            byte[] iv = Base64.decode(parts[0], Base64.NO_WRAP);
            byte[] encrypted = Base64.decode(parts[1], Base64.NO_WRAP);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (Exception exception) {
            context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().remove(name).apply();
            throw new IllegalStateException(
                    "A saved Cloudflare credential can no longer be decrypted. Enter it again.", exception);
        }
    }

    static boolean contains(Context context, String name) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE).contains(name);
    }

    static void remove(Context context, String name) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().remove(name).apply();
    }

    private static SecretKey key() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        if (keyStore.containsAlias(KEY_ALIAS)) {
            return ((KeyStore.SecretKeyEntry) keyStore.getEntry(KEY_ALIAS, null)).getSecretKey();
        }
        KeyGenerator generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return generator.generateKey();
    }
}
