package me.ash.resonance.server;

import android.content.Context;
import android.os.Build;
import android.util.Log;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.google.gson.Gson;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import me.ash.resonance.db.AppDatabase;
import me.ash.resonance.db.ServerSongEntity;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

public class ServerRepository {
  private static final String TAG = "ServerRepository";
  private static final java.util.regex.Pattern VIDEO_ID_PATTERN =
      java.util.regex.Pattern.compile("^[A-Za-z0-9_-]{11}$");
  private static final java.util.regex.Pattern CONTENT_HASH_PATTERN =
      java.util.regex.Pattern.compile("^[a-fA-F0-9]{64}$");
  private static ServerRepository instance;
  private final Context context;
  private final ServerAuthStorage authStorage;
  private final OkHttpClient client;
  private final OkHttpClient longTimeoutClient;

  private final Gson gson;
  private final MutableLiveData<String> syncStatus = new MutableLiveData<>();

  private ServerRepository(Context context) {
    this.context = context.getApplicationContext();
    this.authStorage = new ServerAuthStorage(this.context);
    this.client = new OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build();
    this.longTimeoutClient = client.newBuilder()
        .readTimeout(30, TimeUnit.SECONDS)
        .build();
    this.gson = new Gson();
  }

  public static synchronized ServerRepository get(Context context) {
    if (instance == null) {
      instance = new ServerRepository(context);
    }
    return instance;
  }

  public boolean isConfigured() {
    return authStorage.isConfigured();
  }

  public LiveData<String> getSyncStatus() {
    return syncStatus;
  }

  public void login(String baseUrl, String username, String password, AuthCallback callback) {
    new Thread(() -> {
      try {
        String deviceName = Build.MODEL;
        LoginRequest loginReq = new LoginRequest(username, password, deviceName, "ANDROID");
        String json = gson.toJson(loginReq);

        Request request = new Request.Builder()
            .url(baseUrl + "/api/v1/auth/login")
            .post(RequestBody.create(json, MediaType.parse("application/json")))
            .build();

        try (Response response = client.newCall(request).execute()) {
          if (response.isSuccessful() && response.body() != null) {
            AuthResponse authRes = gson.fromJson(response.body().string(), AuthResponse.class);
            authStorage.saveConfig(baseUrl, authRes.accessToken, authRes.refreshToken, authRes.deviceId);
            callback.onSuccess();
          } else {
            callback.onError(new IOException("Login failed: " + response.code()));
          }
        }
      } catch (Exception e) {
        callback.onError(e);
      }
    }).start();
  }

  public void sync() {
    if (!authStorage.isConfigured()) return;

    new Thread(() -> {
      try {
        syncStatus.postValue("Sync started...");
        performSync();
        scheduleBackup();
      } catch (Exception e) {
        Log.e(TAG, "Sync failed", e);
        syncStatus.postValue("Sync failed: " + e.getMessage());
      }
    }).start();
  }

  public void scheduleBackup() {
    androidx.work.Constraints constraints = new androidx.work.Constraints.Builder()
        .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
        .build();

    androidx.work.OneTimeWorkRequest backupRequest = new androidx.work.OneTimeWorkRequest.Builder(BackupWorker.class)
        .setConstraints(constraints)
        .setExpedited(androidx.work.OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, androidx.work.WorkRequest.MIN_BACKOFF_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS)
        .addTag("backup")
        .build();

    androidx.work.WorkManager.getInstance(context)
        .enqueueUniqueWork("local_music_backup", androidx.work.ExistingWorkPolicy.REPLACE, backupRequest);
  }

  // upload songs to the server
  public void upload() {

  }

  public HashCheckResponse checkHashes(List<String> hashes) throws IOException {
    if (!authStorage.isConfigured()) throw new IOException("Server not configured");
    String baseUrl = authStorage.getBaseUrl();
    HashCheckRequest req = new HashCheckRequest(hashes);
    String json = gson.toJson(req);

    Request request = new Request.Builder()
        .url(baseUrl + "/api/v1/library/tracks/check")
        .header("Authorization", "Bearer " + authStorage.getAccessToken())
        .post(RequestBody.create(json, MediaType.parse("application/json")))
        .build();

    try (Response response = client.newCall(request).execute()) {
      if (response.code() == 401 && refreshTokens()) {
        return checkHashes(hashes);
      }
      if (!response.isSuccessful() || response.body() == null) {
        throw new IOException("Hash check failed: " + response.code());
      }
      return gson.fromJson(response.body().string(), HashCheckResponse.class);
    }
  }

  public CreateUploadResponse createUpload(String hash, long size, String mimeType, String title, String artist, String album, String videoId, String extension, String originalHash) throws IOException {
    if (!authStorage.isConfigured()) throw new IOException("Server not configured");
    String baseUrl = authStorage.getBaseUrl();
    CreateUploadRequest req = new CreateUploadRequest(hash, size, mimeType, title, artist, album, videoId, extension, originalHash);
    String json = gson.toJson(req);

    Request request = new Request.Builder()
        .url(baseUrl + "/api/v1/uploads")
        .header("Authorization", "Bearer " + authStorage.getAccessToken())
        .post(RequestBody.create(json, MediaType.parse("application/json")))
        .build();

    try (Response response = client.newCall(request).execute()) {
      if (response.code() == 401 && refreshTokens()) {
        return createUpload(hash, size, mimeType, title, artist, album, videoId, extension, originalHash);
      }
      if (!response.isSuccessful() || response.body() == null) {
        throw new IOException("Create upload failed: " + response.code());
      }
      return gson.fromJson(response.body().string(), CreateUploadResponse.class);
    }
  }

  public void uploadChunk(String uploadId, int chunkNumber, byte[] data) throws IOException {
    if (!authStorage.isConfigured()) throw new IOException("Server not configured");
    String baseUrl = authStorage.getBaseUrl();

    Request request = new Request.Builder()
        .url(baseUrl + "/api/v1/uploads/" + uploadId + "/chunks/" + chunkNumber)
        .header("Authorization", "Bearer " + authStorage.getAccessToken())
        .put(RequestBody.create(data, MediaType.parse("application/octet-stream")))
        .build();

    try (Response response = client.newCall(request).execute()) {
      if (response.code() == 401 && refreshTokens()) {
        uploadChunk(uploadId, chunkNumber, data);
        return;
      }
      if (!response.isSuccessful()) {
        throw new IOException("Chunk upload failed: " + response.code());
      }
    }
  }

  public String completeUpload(String uploadId, String hash, String extension) throws IOException {
    if (!authStorage.isConfigured()) throw new IOException("Server not configured");
    String baseUrl = authStorage.getBaseUrl();
    CompleteUploadRequest req = new CompleteUploadRequest(hash, extension);
    String json = gson.toJson(req);

    Request request = new Request.Builder()
        .url(baseUrl + "/api/v1/uploads/" + uploadId + "/complete")
        .header("Authorization", "Bearer " + authStorage.getAccessToken())
        .post(RequestBody.create(json, MediaType.parse("application/json")))
        .build();

    try (Response response = client.newCall(request).execute()) {
      if (response.code() == 401 && refreshTokens()) {
        return completeUpload(uploadId, hash, extension);
      }
      if (!response.isSuccessful() || response.body() == null) {
        throw new IOException("Complete upload failed: " + response.code());
      }
      CompleteUploadResponse res = gson.fromJson(response.body().string(), CompleteUploadResponse.class);
      return res.trackId;
    }
  }

  public void abortUpload(String uploadId) throws IOException {
    if (!authStorage.isConfigured()) throw new IOException("Server not configured");
    String baseUrl = authStorage.getBaseUrl();

    Request request = new Request.Builder()
        .url(baseUrl + "/api/v1/uploads/" + uploadId)
        .header("Authorization", "Bearer " + authStorage.getAccessToken())
        .delete()
        .build();

    try (Response response = client.newCall(request).execute()) {
      if (response.code() == 401 && refreshTokens()) {
        abortUpload(uploadId);
      }
    }
  }

  public MetadataUpdateResponse updateMetadata(List<MetadataEntry> entries) throws IOException {
    if (!authStorage.isConfigured()) throw new IOException("Server not configured");
    if (entries.isEmpty()) {
      MetadataUpdateResponse empty = new MetadataUpdateResponse();
      empty.tracksUpdated = 0;
      empty.tracksSkipped = 0;
      empty.artworkCached = 0;
      return empty;
    }
    if (entries.size() > 50) {
      throw new IllegalArgumentException("updateMetadata accepts at most 50 entries per request");
    }
    for (MetadataEntry e : entries) {
      if (e.contentHash == null || !CONTENT_HASH_PATTERN.matcher(e.contentHash).matches()) {
        throw new IllegalArgumentException("Invalid contentHash: " + e.contentHash);
      }
      if (e.videoId == null || !VIDEO_ID_PATTERN.matcher(e.videoId).matches()) {
        throw new IllegalArgumentException("Invalid videoId: " + e.videoId);
      }
    }

    String baseUrl = authStorage.getBaseUrl();
    MetadataUpdateRequest req = new MetadataUpdateRequest(entries);
    String json = gson.toJson(req);

    Request request = new Request.Builder()
        .url(baseUrl + "/api/v1/library/tracks/metadata")
        .header("Authorization", "Bearer " + authStorage.getAccessToken())
        .post(RequestBody.create(json, MediaType.parse("application/json")))
        .build();

    try (Response response = longTimeoutClient.newCall(request).execute()) {
      if (response.code() == 401 && refreshTokens()) {
        return updateMetadata(entries);
      }
      if (!response.isSuccessful() || response.body() == null) {
        throw new IOException("Metadata update failed: " + response.code());
      }
      return gson.fromJson(response.body().string(), MetadataUpdateResponse.class);
    }
  }

  private void performSync() throws IOException {
    String baseUrl = authStorage.getBaseUrl();
    String cursor = authStorage.getCursor();
    boolean hasMore = true;
    int totalProcessed = 0;

    syncStatus.postValue("Fetching library from server...");

    while (hasMore) {
      String url = baseUrl + "/api/v1/library/tracks?limit=100";
      if (cursor != null) {
        url += "&since=" + cursor;
      }

      Request request = new Request.Builder()
          .url(url)
          .header("Authorization", "Bearer " + authStorage.getAccessToken())
          .build();

      try (Response response = client.newCall(request).execute()) {
        if (response.code() == 401) {
          if (refreshTokens()) {
            performSync(); // Retry once
            return;
          } else {
            throw new IOException("Unauthorized and refresh failed");
          }
        }

        if (!response.isSuccessful() || response.body() == null) {
          throw new IOException("Sync request failed: " + response.code());
        }

        LibraryResponse libRes = gson.fromJson(response.body().string(), LibraryResponse.class);
        processTracks(libRes.tracks);
        totalProcessed += libRes.tracks.size();
        syncStatus.postValue("Downloaded " + totalProcessed + " tracks...");

        cursor = libRes.nextCursor;
        hasMore = libRes.hasMore;
        authStorage.saveCursor(cursor);
      }
    }
    syncStatus.postValue("Library sync complete. Starting local backup...");
  }

  private void processTracks(List<Track> tracks) {
    if (tracks.isEmpty()) return;

    AppDatabase db = AppDatabase.get(context);
    List<ServerSongEntity> entities = new ArrayList<>();
    long now = System.currentTimeMillis();

    for (Track t : tracks) {
      if (t.deletedAt != null) {
        db.serverSongDao().deleteByServerId(t.id);
      } else {
        ServerSongEntity e = new ServerSongEntity();
        e.serverId = t.id;
        e.title = t.title;
        e.artist = t.artist;
        e.album = t.album;
        e.contentHash = t.contentHash;
        e.durationMs = t.durationMs;
        e.lastSyncedAt = now;
        entities.add(e);
      }
    }
    db.serverSongDao().insertAll(entities);

    // Invalidate MusicLoader cache to show new songs
    me.ash.resonance.MusicLoader.invalidate();
  }

  private boolean refreshTokens() throws IOException {
    String baseUrl = authStorage.getBaseUrl();
    RefreshRequest refreshReq = new RefreshRequest(authStorage.getDeviceId(), authStorage.getRefreshToken());
    String json = gson.toJson(refreshReq);

    Request request = new Request.Builder()
        .url(baseUrl + "/api/v1/auth/refresh")
        .post(RequestBody.create(json, MediaType.parse("application/json")))
        .build();

    try (Response response = client.newCall(request).execute()) {
      if (response.isSuccessful() && response.body() != null) {
        AuthResponse authRes = gson.fromJson(response.body().string(), AuthResponse.class);
        authStorage.updateTokens(authRes.accessToken, authRes.refreshToken);
        return true;
      }
    }
    return false;
  }

  public String getStreamUrlBlocking(String serverId) throws IOException {
    if (!authStorage.isConfigured()) throw new IOException("Server not configured");

    String baseUrl = authStorage.getBaseUrl();
    Request request = new Request.Builder()
        .url(baseUrl + "/api/v1/tracks/" + serverId + "/stream-url")
        .header("Authorization", "Bearer " + authStorage.getAccessToken())
        .build();

    try (Response response = client.newCall(request).execute()) {
      if (response.code() == 401) {
        if (refreshTokens()) {
          return getStreamUrlBlocking(serverId); // Retry
        }
      }

      if (!response.isSuccessful() || response.body() == null) {
        throw new IOException("Stream URL request failed: " + response.code());
      }

      StreamUrlResponse streamRes = gson.fromJson(response.body().string(), StreamUrlResponse.class);
      return baseUrl + streamRes.url;
    }
  }

  public PlaylistSyncResponse syncPlaylist(String clientPlaylistId, String name, List<String> contentHashes) throws IOException {
    if (!authStorage.isConfigured()) throw new IOException("Server not configured");
    String baseUrl = authStorage.getBaseUrl();
    PlaylistSyncRequest req = new PlaylistSyncRequest(clientPlaylistId, name, contentHashes);
    String json = gson.toJson(req);

    Request request = new Request.Builder()
        .url(baseUrl + "/api/v1/playlists/sync")
        .header("Authorization", "Bearer " + authStorage.getAccessToken())
        .post(RequestBody.create(json, MediaType.parse("application/json")))
        .build();

    try (Response response = client.newCall(request).execute()) {
      if (response.code() == 401 && refreshTokens()) {
        return syncPlaylist(clientPlaylistId, name, contentHashes);
      }
      if (!response.isSuccessful() || response.body() == null) {
        throw new IOException("Playlist sync failed: " + response.code());
      }
      return gson.fromJson(response.body().string(), PlaylistSyncResponse.class);
    }
  }

  public RemotePlaylist[] getPlaylists() throws IOException {
    return getJson("/api/v1/playlists", RemotePlaylist[].class);
  }

  public RemotePlaylistDetail getPlaylist(String id) throws IOException {
    return getJson("/api/v1/playlists/" + id, RemotePlaylistDetail.class);
  }

  private <T> T getJson(String path, Class<T> type) throws IOException {
    if (!authStorage.isConfigured()) throw new IOException("Server not configured");
    Request request = new Request.Builder()
        .url(authStorage.getBaseUrl() + path)
        .header("Authorization", "Bearer " + authStorage.getAccessToken())
        .build();
    try (Response response = client.newCall(request).execute()) {
      if (response.code() == 401 && refreshTokens()) return getJson(path, type);
      if (!response.isSuccessful() || response.body() == null) {
        throw new IOException("Request failed: " + response.code());
      }
      return gson.fromJson(response.body().string(), type);
    }
  }

  public interface AuthCallback {
    void onSuccess();

    void onError(Exception e);
  }

  public static class RemotePlaylist {
    public String id, name, clientPlaylistId;
    public int trackCount;
  }

  public static class RemotePlaylistDetail {
    public List<RemoteTrack> tracks;
  }

  public static class RemoteTrack {
    public String id, contentHash;
  }

  // API Models
  private static class LoginRequest {
    String username, password, deviceName, platform;

    LoginRequest(String u, String p, String d, String pl) {
      username = u;
      password = p;
      deviceName = d;
      platform = pl;
    }
  }

  private static class RefreshRequest {
    String deviceId, refreshToken;

    RefreshRequest(String d, String r) {
      deviceId = d;
      refreshToken = r;
    }
  }

  private static class AuthResponse {
    String accessToken, refreshToken, deviceId;
  }

  private static class LibraryResponse {
    List<Track> tracks;
    String nextCursor;
    boolean hasMore;
  }

  private static class Track {
    String id;
    String title;
    String artist;
    String album;
    Long durationMs;
    String contentHash;
    String deletedAt;
  }

  private static class StreamUrlResponse {
    String url;
  }

  public static class HashCheckRequest {
    List<String> hashes;

    public HashCheckRequest(List<String> hashes) {
      this.hashes = hashes;
    }
  }

  public static class HashCheckResponse {
    public List<HashCheckResult> tracks;
  }

  public static class HashCheckResult {
    public String contentHash;
    public boolean exists;
    public String trackId;
  }

  public static class CreateUploadRequest {
    String declaredHash;
    long declaredSize;
    String mimeType;
    String title;
    String artist;
    String album;
    String videoId;
    String extension;
    String originalHash;

    public CreateUploadRequest(String hash, long size, String mime, String t, String ar, String al, String vid, String ext, String original) {
      this.originalHash = original;
      this.declaredHash = hash;
      this.declaredSize = size;
      this.mimeType = mime;
      this.title = t;
      this.artist = ar;
      this.album = al;
      this.videoId = vid;
      this.extension = ext;
    }
  }

  public static class CreateUploadResponse {
    public String uploadId;
    public int chunkSize;
    public boolean dedupHit;
    public String trackId;
  }

  public static class CompleteUploadRequest {
    String sha256;
    String extension;

    public CompleteUploadRequest(String hash, String ext) {
      this.sha256 = hash;
      this.extension = ext;
    }
  }

  public static class CompleteUploadResponse {
    public String trackId;
  }

  public static class PlaylistSyncRequest {
    String clientPlaylistId;
    String name;
    List<String> contentHashes;

    public PlaylistSyncRequest(String cid, String n, List<String> h) {
      this.clientPlaylistId = cid;
      this.name = n;
      this.contentHashes = h;
    }
  }

  public static class PlaylistSyncResponse {
    public String playlistId;
    public boolean created;
    public int tracksSynced;
    public int tracksSkipped;
  }

  public static class MetadataEntry {
    public String contentHash;
    public String videoId;

    public MetadataEntry(String contentHash, String videoId) {
      this.contentHash = contentHash;
      this.videoId = videoId;
    }
  }

  public static class MetadataUpdateRequest {
    List<MetadataEntry> tracks;

    public MetadataUpdateRequest(List<MetadataEntry> tracks) {
      this.tracks = tracks;
    }
  }

  public static class MetadataUpdateResponse {
    public int tracksUpdated;
    public int tracksSkipped;
    public int artworkCached;
  }
}
