package me.ash.resonance.metadata;

import android.util.Log;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import me.ash.resonance.db.SongMetadataEntity;
import me.ash.resonance.yt.YtMusicService;
import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.Response;

public class MusicBrainzProvider implements MetadataProvider {
  private static final String TAG = "MusicBrainzProvider";
  private static final String BASE_URL = "https://musicbrainz.org/ws/2/";
  private static final String USER_AGENT = "ResonanceMusicPlayer/1.0 ( https://github.com/AshDoesStuf/Resonance )";
  private static final int MIN_SEARCH_SCORE = 90;
  private static final int MAX_GENRES = 6;
  /**
   * MusicBrainz allows ~1 request per second.
   */
  private static final long MIN_REQUEST_GAP_MS = 1100;

  private static long lastRequestAt = 0;
  private final Gson gson = new Gson();

  /**
   * Escapes quotes/backslashes so titles like  Don't Stop "Believin"  don't break the Lucene query.
   */
  private static String escape(String s) {
    return s.replace("\\", "\\\\").replace("\"", "\\\"");
  }

  private static synchronized void throttle() {
    long wait = MIN_REQUEST_GAP_MS - (System.currentTimeMillis() - lastRequestAt);
    if (wait > 0) {
      try {
        Thread.sleep(wait);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
    lastRequestAt = System.currentTimeMillis();
  }

  @Override
  public void enrich(String title, String artist, SongMetadataEntity entity) {
    try {
      searchRecording(title, artist, entity);
      // Genres are far better populated on the artist than on individual recordings.
      if (entity.artistMbid != null) {
        fetchArtistGenres(entity.artistMbid, entity);
      }
    } catch (Exception e) {
      Log.e(TAG, "Error enriching from MusicBrainz", e);
    }
  }

  private void searchRecording(String title, String artist, SongMetadataEntity entity) throws IOException {
    String query = "recording:\"" + escape(title) + "\" AND artist:\"" + escape(artist) + "\"";
    HttpUrl url = HttpUrl.parse(BASE_URL + "recording/").newBuilder()
        .addQueryParameter("query", query)
        .addQueryParameter("limit", "5")
        .addQueryParameter("fmt", "json")
        .build();

    JsonObject json = get(url);
    if (json == null || !json.has("recordings")) return;

    // Take the best match above the score threshold instead of blindly trusting result #0.
    JsonObject recording = null;
    for (JsonElement el : json.getAsJsonArray("recordings")) {
      JsonObject r = el.getAsJsonObject();
      int score = r.has("score") ? r.get("score").getAsInt() : 0;
      if (score >= MIN_SEARCH_SCORE) {
        recording = r;
        break;
      }
    }
    if (recording == null) return;

    if (recording.has("id") && entity.mbid == null) entity.mbid = recording.get("id").getAsString();

    // Artist ID
    if (recording.has("artist-credit")) {
      JsonArray credit = recording.getAsJsonArray("artist-credit");
      if (credit.size() > 0) {
        JsonObject artistRef = credit.get(0).getAsJsonObject();
        if (artistRef.has("artist")) {
          JsonObject actualArtist = artistRef.getAsJsonObject("artist");
          if (actualArtist.has("id")) entity.artistMbid = actualArtist.get("id").getAsString();
        }
      }
    }

    // Release / Album info
    if (recording.has("releases")) {
      JsonArray releases = recording.getAsJsonArray("releases");
      if (releases.size() > 0) {
        JsonObject release = releases.get(0).getAsJsonObject();
        if (release.has("id")) entity.releaseMbid = release.get("id").getAsString();
        if (release.has("date")) entity.releaseDate = release.get("date").getAsString();
      }
    }

    markSource(entity);
  }

  /**
   * Genre names for an artist, most-voted first. Empty if MusicBrainz has none.
   * Shares this class's 1 request/second throttle, so it is safe to call in a loop.
   */
  public List<String> artistGenres(String artistMbid) throws IOException {
    HttpUrl url = HttpUrl.parse(BASE_URL + "artist/" + artistMbid).newBuilder()
        .addQueryParameter("inc", "genres")
        .addQueryParameter("fmt", "json")
        .build();

    List<String> names = new ArrayList<>();
    JsonObject json = get(url);
    if (json == null || !json.has("genres")) return names;

    // Sort by vote count so the most agreed-upon genre comes first.
    List<JsonObject> genreObjs = new ArrayList<>();
    for (JsonElement el : json.getAsJsonArray("genres")) genreObjs.add(el.getAsJsonObject());
    genreObjs.sort((a, b) -> Integer.compare(
        b.has("count") ? b.get("count").getAsInt() : 0,
        a.has("count") ? a.get("count").getAsInt() : 0));

    for (JsonObject g : genreObjs) {
      if (g.has("name")) names.add(g.get("name").getAsString());
    }
    return names;
  }

  private void fetchArtistGenres(String artistMbid, SongMetadataEntity entity) throws IOException {
    List<String> names = artistGenres(artistMbid);
    if (names.isEmpty()) return;

    // Last.fm (run first) is kept as primary; MusicBrainz fills in / adds to it.
    List<String> merged = MetadataNormalizer.mergeGenres(entity.genres, names, MAX_GENRES);
    if (!merged.isEmpty()) {
      entity.genres = String.join(",", merged);
      if (entity.genre == null) entity.genre = merged.get(0);
    }
    markSource(entity);
  }

  private void markSource(SongMetadataEntity entity) {
    if (entity.providerSource == null) entity.providerSource = "musicbrainz";
    else if (!entity.providerSource.contains("musicbrainz"))
      entity.providerSource += ",musicbrainz";
  }

  private JsonObject get(HttpUrl url) throws IOException {
    throttle();
    Request request = new Request.Builder()
        .url(url)
        .header("User-Agent", USER_AGENT)
        .build();
    try (Response response = YtMusicService.get().http.newCall(request).execute()) {
      if (!response.isSuccessful() || response.body() == null) return null;
      return gson.fromJson(response.body().string(), JsonObject.class);
    }
  }
}
