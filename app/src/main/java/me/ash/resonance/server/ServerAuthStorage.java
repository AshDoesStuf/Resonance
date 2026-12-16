package me.ash.resonance.server;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKey;
import java.io.IOException;
import java.security.GeneralSecurityException;

public class ServerAuthStorage {
    private static final String PREF_FILE = "server_auth_prefs";
    private static final String KEY_BASE_URL = "base_url";
    private static final String KEY_ACCESS_TOKEN = "access_token";
    private static final String KEY_REFRESH_TOKEN = "refresh_token";
    private static final String KEY_DEVICE_ID = "device_id";
    private static final String KEY_CURSOR = "sync_cursor";

    private final SharedPreferences prefs;

    public ServerAuthStorage(Context context) {
        try {
            MasterKey masterKey = new MasterKey.Builder(context)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build();

            prefs = EncryptedSharedPreferences.create(
                    context,
                    PREF_FILE,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            );
        } catch (GeneralSecurityException | IOException e) {
            throw new RuntimeException("Failed to initialize EncryptedSharedPreferences", e);
        }
    }

    public void saveConfig(String baseUrl, String accessToken, String refreshToken, String deviceId) {
        prefs.edit()
                .putString(KEY_BASE_URL, baseUrl)
                .putString(KEY_ACCESS_TOKEN, accessToken)
                .putString(KEY_REFRESH_TOKEN, refreshToken)
                .putString(KEY_DEVICE_ID, deviceId)
                .apply();
    }

    public void updateTokens(String accessToken, String refreshToken) {
        prefs.edit()
                .putString(KEY_ACCESS_TOKEN, accessToken)
                .putString(KEY_REFRESH_TOKEN, refreshToken)
                .apply();
    }

    public String getBaseUrl() { return prefs.getString(KEY_BASE_URL, null); }
    public String getAccessToken() { return prefs.getString(KEY_ACCESS_TOKEN, null); }
    public String getRefreshToken() { return prefs.getString(KEY_REFRESH_TOKEN, null); }
    public String getDeviceId() { return prefs.getString(KEY_DEVICE_ID, null); }
    
    public void saveCursor(String cursor) {
        prefs.edit().putString(KEY_CURSOR, cursor).apply();
    }
    
    public String getCursor() {
        return prefs.getString(KEY_CURSOR, null);
    }

    public boolean isConfigured() {
        return getBaseUrl() != null && getAccessToken() != null;
    }

    public void clear() {
        prefs.edit().clear().apply();
    }
}
