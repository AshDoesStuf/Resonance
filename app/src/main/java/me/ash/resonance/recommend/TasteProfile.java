package me.ash.resonance.recommend;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import me.ash.resonance.metadata.MetadataNormalizer;
import me.ash.resonance.metadata.MusicBrainzProvider;
import me.ash.resonance.yt.YtMusicService;
import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Your listening taste, built from ListenBrainz (what you play, including anything scrobbled
 * from other apps such as Spotify) plus MusicBrainz (what genre those artists are).
 * <p>
 * Both maps are normalised to 0..1 and cached in SharedPreferences.
 */
public class TasteProfile {
  private static final String TAG = "TasteProfile";
  private static final String PREFS = "resonance_taste_profile";
  private static final String KEY_JSON = "profile";
  private static final long REFRESH_AFTER_MS = 24L * 60 * 60 * 1000;

  // week | month | quarter | year | half_yearly | all_time
  private static final String RANGE = "half_yearly";
  private static final int TOP_ARTISTS_FETCHED = 60;
  private static final int ARTISTS_TO_TAG = 25;
  private static final int GENRES_PER_ARTIST = 5;

  /**
   * genre (normalised, lowercase) -> 0..1
   */
  public final Map<String, Double> genres = new HashMap<>();
  /**
   * artist (lowercase) -> 0..1
   */
  public final Map<String, Double> artists = new HashMap<>();
  public long fetchedAt = 0;

  public static TasteProfile load(Context ctx) {
    TasteProfile p = new TasteProfile();
    try {
      SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
      String raw = prefs.getString(KEY_JSON, null);
      if (raw == null) return p;
      JsonObject json = new Gson().fromJson(raw, JsonObject.class);
      p.fetchedAt = json.has("fetchedAt") ? json.get("fetchedAt").getAsLong() : 0;
      readMap(json.getAsJsonObject("genres"), p.genres);
      readMap(json.getAsJsonObject("artists"), p.artists);
    } catch (Exception e) {
      Log.w(TAG, "Failed to read cached taste profile", e);
    }
    return p;
  }

  // ---------------------------------------------------------------- cache

  public static boolean needsRefresh(Context ctx) {
    return System.currentTimeMillis() - load(ctx).fetchedAt > REFRESH_AFTER_MS;
  }

  private static void readMap(JsonObject obj, Map<String, Double> out) {
    if (obj == null) return;
    for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
      out.put(e.getKey(), e.getValue().getAsDouble());
    }
  }

  private static JsonObject writeMap(Map<String, Double> map) {
    JsonObject obj = new JsonObject();
    for (Map.Entry<String, Double> e : map.entrySet()) obj.addProperty(e.getKey(), e.getValue());
    return obj;
  }

  /**
   * Fetches a fresh profile and caches it. BLOCKING network work (~30s: MusicBrainz is limited
   * to 1 request/second) - call from a worker/background thread. Returns the new profile, or
   * null if ListenBrainz isn't configured / has no stats yet / the request failed. The old
   * cached profile is left untouched in that case.
   */
  public static TasteProfile sync(Context ctx) {
    if (!ListenBrainzConfig.hasUser()) {
      Log.w(TAG, "ListenBrainz not configured (listenbrainz.user in local.properties)");
      return null;
    }
    try {
      Gson gson = new Gson();

      // 1) Who do you actually listen to?
      HttpUrl url = HttpUrl.parse(ListenBrainzConfig.BASE_URL)
          .newBuilder()
          .addPathSegment("stats").addPathSegment("user")
          .addPathSegment(ListenBrainzConfig.user())
          .addPathSegment("artists")
          .addQueryParameter("range", RANGE)
          .addQueryParameter("count", String.valueOf(TOP_ARTISTS_FETCHED))
          .build();
      List<String> names = new ArrayList<>();
      List<String> mbids = new ArrayList<>();
      List<Double> plays = new ArrayList<>();

      JsonObject json = get(gson, url);
      if (json != null && json.has("payload")
          && json.getAsJsonObject("payload").has("artists")) {
        for (JsonElement el : json.getAsJsonObject("payload").getAsJsonArray("artists")) {
          JsonObject a = el.getAsJsonObject();
          if (!a.has("artist_name")) continue;
          names.add(a.get("artist_name").getAsString());
          // artist_mbid is optional in the API
          mbids.add(a.has("artist_mbid") && !a.get("artist_mbid").isJsonNull()
              ? a.get("artist_mbid").getAsString() : null);
          plays.add(a.has("listen_count") ? a.get("listen_count").getAsDouble() : 0);
        }
      }

      // Stats aren't calculated yet (HTTP 204) for new accounts - count recent listens instead.
      if (names.isEmpty()) {
        Log.d(TAG, "No ListenBrainz stats yet, counting recent listens instead");
        topArtistsFromRecentListens(gson, names, mbids, plays);
      }
      if (names.isEmpty()) return null;

      double maxPlays = 1;
      for (double p : plays) maxPlays = Math.max(maxPlays, p);

      TasteProfile profile = new TasteProfile();
      for (int i = 0; i < names.size(); i++) {
        profile.artists.put(names.get(i).toLowerCase(Locale.ROOT), plays.get(i) / maxPlays);
      }

      // 2) What genres are those artists? (MusicBrainz, weighted by how much you play them)
      MusicBrainzProvider musicBrainz = new MusicBrainzProvider();
      Map<String, Double> genreSums = new HashMap<>();
      int tagged = Math.min(ARTISTS_TO_TAG, names.size());
      for (int i = 0; i < tagged; i++) {
        if (mbids.get(i) == null) continue;
        double artistWeight = plays.get(i) / maxPlays;
        List<String> artistGenres;
        try {
          artistGenres = musicBrainz.artistGenres(mbids.get(i));
        } catch (IOException e) {
          Log.w(TAG, "MusicBrainz genre lookup failed for " + names.get(i), e);
          continue;
        }
        int taken = 0;
        for (String raw : artistGenres) {
          if (taken >= GENRES_PER_ARTIST) break;
          String genre = MetadataNormalizer.normalizeGenre(raw);
          if (genre == null) continue;
          // earlier (more-voted) genres count more
          genreSums.merge(genre, artistWeight / (1 + taken * 0.5), Double::sum);
          taken++;
        }
      }

      double maxGenre = 0;
      for (double v : genreSums.values()) maxGenre = Math.max(maxGenre, v);
      if (maxGenre > 0) {
        for (Map.Entry<String, Double> e : genreSums.entrySet()) {
          profile.genres.put(e.getKey(), e.getValue() / maxGenre);
        }
      }

      profile.fetchedAt = System.currentTimeMillis();
      profile.save(ctx);
      Log.d(TAG, "Synced taste profile: " + profile.artists.size() + " artists, "
          + profile.genres.size() + " genres");
      return profile;
    } catch (Exception e) {
      Log.e(TAG, "Taste profile sync failed", e);
      return null;
    }
  }

  /**
   * Fallback when ListenBrainz hasn't calculated stats: tally artists from the most recent
   * listens (up to 1000, which ListenBrainz allows in one request). Fills the three lists,
   * sorted by listen count, top {@link #TOP_ARTISTS_FETCHED} only.
   */
  private static void topArtistsFromRecentListens(Gson gson, List<String> names,
                                                  List<String> mbids, List<Double> plays)
      throws IOException {
    HttpUrl url = HttpUrl.parse(ListenBrainzConfig.BASE_URL)
        .newBuilder()
        .addPathSegment("user").addPathSegment(ListenBrainzConfig.user())
        .addPathSegment("listens")
        .addQueryParameter("count", "1000")
        .build();
    JsonObject json = get(gson, url);
    if (json == null || !json.has("payload")
        || !json.getAsJsonObject("payload").has("listens")) return;

    Map<String, Integer> counts = new HashMap<>();
    Map<String, String> mbidByArtist = new HashMap<>();
    Map<String, String> displayName = new HashMap<>();
    for (JsonElement el : json.getAsJsonObject("payload").getAsJsonArray("listens")) {
      JsonObject meta = el.getAsJsonObject().getAsJsonObject("track_metadata");
      if (meta == null || !meta.has("artist_name")) continue;
      String name = meta.get("artist_name").getAsString();
      String key = name.toLowerCase(Locale.ROOT);
      counts.merge(key, 1, Integer::sum);
      displayName.putIfAbsent(key, name);
      if (!mbidByArtist.containsKey(key)) {
        String mbid = firstArtistMbid(meta);
        if (mbid != null) mbidByArtist.put(key, mbid);
      }
    }

    List<Map.Entry<String, Integer>> sorted = new ArrayList<>(counts.entrySet());
    sorted.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
    for (int i = 0; i < Math.min(TOP_ARTISTS_FETCHED, sorted.size()); i++) {
      String key = sorted.get(i).getKey();
      names.add(displayName.get(key));
      mbids.add(mbidByArtist.get(key));
      plays.add((double) sorted.get(i).getValue());
    }
  }

  // ---------------------------------------------------------------- sync

  /**
   * Prefers the server-resolved mbid_mapping, falls back to what the client submitted.
   */
  private static String firstArtistMbid(JsonObject trackMetadata) {
    if (trackMetadata.has("mbid_mapping") && trackMetadata.get("mbid_mapping").isJsonObject()) {
      String m = firstOf(trackMetadata.getAsJsonObject("mbid_mapping").get("artist_mbids"));
      if (m != null) return m;
    }
    if (trackMetadata.has("additional_info") && trackMetadata.get("additional_info").isJsonObject()) {
      return firstOf(trackMetadata.getAsJsonObject("additional_info").get("artist_mbids"));
    }
    return null;
  }

  private static String firstOf(JsonElement arr) {
    if (arr == null || !arr.isJsonArray() || arr.getAsJsonArray().size() == 0) return null;
    JsonElement first = arr.getAsJsonArray().get(0);
    return first.isJsonNull() ? null : first.getAsString();
  }

  /**
   * Returns null on non-200 (including 204 "stats not calculated yet") or an empty body.
   */
  private static JsonObject get(Gson gson, HttpUrl url) throws IOException {
    Request.Builder rb = new Request.Builder()
        .url(url)
        .header("User-Agent", ListenBrainzConfig.USER_AGENT);
    if (ListenBrainzConfig.hasToken()) {
      rb.header("Authorization", "Token " + ListenBrainzConfig.token());
    }
    try (Response response = YtMusicService.get().http.newCall(rb.build()).execute()) {
      String body = response.body() != null ? response.body().string() : "";
      Log.d(TAG, "GET " + url + " -> HTTP " + response.code() + ", "
          + body.length() + " bytes: " + body.substring(0, Math.min(200, body.length())));
      if (response.code() != 200 || body.isEmpty()) return null;
      try {
        JsonElement parsed = com.google.gson.JsonParser.parseString(body);
        return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
      } catch (com.google.gson.JsonParseException e) {
        // e.g. a "Verifying your browser" bot-check page instead of JSON
        Log.w(TAG, "ListenBrainz returned non-JSON (bot check?), will retry later");
        return null;
      }
    }
  }

  public boolean isEmpty() {
    return genres.isEmpty() && artists.isEmpty();
  }

  private void save(Context ctx) {
    JsonObject json = new JsonObject();
    json.addProperty("fetchedAt", fetchedAt);
    json.add("genres", writeMap(genres));
    json.add("artists", writeMap(artists));
    ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .edit().putString(KEY_JSON, json.toString()).apply();
  }
}