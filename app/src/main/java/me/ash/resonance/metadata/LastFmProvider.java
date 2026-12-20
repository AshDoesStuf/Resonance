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

public class LastFmProvider implements MetadataProvider {
    private static final String TAG = "LastFmProvider";
    private static final int MAX_GENRES = 6;
    /** artist.getTopTags counts are 0-100 relative to the top tag; ignore the long tail. */
    private static final int MIN_ARTIST_TAG_COUNT = 20;
    private final Gson gson = new Gson();

    @Override
    public void enrich(String title, String artist, SongMetadataEntity entity) {
        if (!LastFmConfig.hasApiKey()) {
            Log.d(TAG, "No Last.fm API key (optional). Skipping Last.fm lookup.");
            return;
        }

        try {
            fetchTrackInfo(title, artist, entity);
            fetchArtistInfo(artist, entity);
            // Track tags are often empty for less popular songs; fall back to the artist's tags.
            if (entity.genres == null || entity.genres.isEmpty()) {
                fetchArtistTopTags(artist, entity);
            }
        } catch (Exception e) {
            Log.e(TAG, "Error enriching from Last.fm", e);
        }
    }

    private HttpUrl.Builder base(String method) {
        return HttpUrl.parse(LastFmConfig.BASE_URL).newBuilder()
                .addQueryParameter("method", method)
                .addQueryParameter("api_key", LastFmConfig.apiKey())
                .addQueryParameter("autocorrect", "1")
                .addQueryParameter("format", "json");
    }

    private void markSource(SongMetadataEntity entity) {
        if (entity.providerSource == null) entity.providerSource = "lastfm";
        else if (!entity.providerSource.contains("lastfm")) entity.providerSource += ",lastfm";
    }

    private void fetchTrackInfo(String title, String artist, SongMetadataEntity entity) throws IOException {
        HttpUrl url = base("track.getInfo")
                .addQueryParameter("artist", artist)
                .addQueryParameter("track", title)
                .build();

        JsonObject json = get(url);
        if (json == null || !json.has("track")) return;
        JsonObject track = json.getAsJsonObject("track");

        if (track.has("url")) entity.trackFmUrl = track.get("url").getAsString();
        if (track.has("mbid") && entity.mbid == null) {
            String mbid = track.get("mbid").getAsString();
            if (!mbid.isEmpty()) entity.mbid = mbid;
        }

        if (track.has("toptags") && track.get("toptags").isJsonObject()) {
            List<String> rawTags = tagNames(track.getAsJsonObject("toptags").get("tag"));
            applyTags(entity, rawTags);
        }
        markSource(entity);
    }

    private void fetchArtistInfo(String artist, SongMetadataEntity entity) throws IOException {
        HttpUrl url = base("artist.getInfo").addQueryParameter("artist", artist).build();
        JsonObject json = get(url);
        if (json == null || !json.has("artist")) return;
        JsonObject artistObj = json.getAsJsonObject("artist");

        if (artistObj.has("url")) entity.artistFmUrl = artistObj.get("url").getAsString();
        if (artistObj.has("mbid") && entity.artistMbid == null) {
            String mbid = artistObj.get("mbid").getAsString();
            if (!mbid.isEmpty()) entity.artistMbid = mbid;
        }
        if (artistObj.has("bio") && artistObj.get("bio").isJsonObject()) {
            JsonObject bio = artistObj.getAsJsonObject("bio");
            if (bio.has("summary")) entity.artistBio = bio.get("summary").getAsString();
        }

        // Similar Artists
        if (artistObj.has("similar") && artistObj.get("similar").isJsonObject()) {
            JsonObject similar = artistObj.getAsJsonObject("similar");
            List<String> names = new ArrayList<>();
            for (JsonElement el : asArray(similar.get("artist"))) {
                if (el.isJsonObject() && el.getAsJsonObject().has("name")) {
                    names.add(el.getAsJsonObject().get("name").getAsString());
                }
            }
            if (!names.isEmpty()) entity.similarArtists = String.join(",", names);
        }
        markSource(entity);
    }

    private void fetchArtistTopTags(String artist, SongMetadataEntity entity) throws IOException {
        HttpUrl url = base("artist.getTopTags").addQueryParameter("artist", artist).build();
        JsonObject json = get(url);
        if (json == null || !json.has("toptags") || !json.get("toptags").isJsonObject()) return;

        List<String> rawTags = new ArrayList<>();
        for (JsonElement el : asArray(json.getAsJsonObject("toptags").get("tag"))) {
            if (!el.isJsonObject()) continue;
            JsonObject tag = el.getAsJsonObject();
            int count = tag.has("count") ? tag.get("count").getAsInt() : 100;
            if (count >= MIN_ARTIST_TAG_COUNT && tag.has("name")) {
                rawTags.add(tag.get("name").getAsString());
            }
        }
        applyTags(entity, rawTags);
    }

    /** Last.fm returns tags ranked by popularity, so order is preserved (first = primary genre). */
    private void applyTags(SongMetadataEntity entity, List<String> rawTags) {
        if (rawTags.isEmpty()) return;
        List<String> normalized = MetadataNormalizer.normalizeTags(rawTags);
        if (normalized.size() > MAX_GENRES) normalized = normalized.subList(0, MAX_GENRES);
        if (!normalized.isEmpty()) {
            entity.genre = normalized.get(0);
            entity.genres = String.join(",", normalized);
        }
        entity.tags = String.join(",", rawTags);
    }

    private List<String> tagNames(JsonElement tagElement) {
        List<String> names = new ArrayList<>();
        for (JsonElement el : asArray(tagElement)) {
            if (el.isJsonObject() && el.getAsJsonObject().has("name")) {
                names.add(el.getAsJsonObject().get("name").getAsString());
            }
        }
        return names;
    }

    /** Last.fm's JSON gives a bare object instead of an array when there's a single item. */
    static JsonArray asArray(JsonElement el) {
        JsonArray out = new JsonArray();
        if (el == null || el.isJsonNull()) return out;
        if (el.isJsonArray()) return el.getAsJsonArray();
        if (el.isJsonObject()) out.add(el);
        return out;
    }

    private JsonObject get(HttpUrl url) throws IOException {
        Request request = new Request.Builder().url(url).build();
        try (Response response = YtMusicService.get().http.newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) return null;
            JsonObject json = gson.fromJson(response.body().string(), JsonObject.class);
            // Last.fm reports errors (e.g. "track not found") with HTTP 200 and an "error" field
            if (json == null || json.has("error")) return null;
            return json;
        }
    }
}
