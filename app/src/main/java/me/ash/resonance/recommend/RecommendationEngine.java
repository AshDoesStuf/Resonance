package me.ash.resonance.recommend;

import android.content.Context;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import me.ash.resonance.MusicLoader;
import me.ash.resonance.db.AppDatabase;
import me.ash.resonance.db.SongMetadataEntity;
import me.ash.resonance.playlist.PlaybackStatsManager;
import me.ash.resonance.song.Song;

/**
 * Scores your library against a taste profile built from:
 *  - what you play in Resonance (PlaybackStatsManager + cached genres)
 *  - what you play everywhere else (TasteProfile, from ListenBrainz - includes Spotify listens)
 *
 * Uses cached metadata only - never triggers network lookups.
 */
public class RecommendationEngine {

  // Blend of local listening vs ListenBrainz listening (Spotify etc.) when both exist.
  private static final double LOCAL_WEIGHT = 0.6;
  private static final double EXTERNAL_WEIGHT = 0.4;

  private static final int TOP_ARTISTS_FOR_SIMILAR = 10;
  private static final int RECENT_PENALTY_WINDOW = 30;

  /** Songs that fit your taste, nudged toward things you haven't overplayed lately. */
  public static List<Song> forYou(Context ctx, int limit) {
    return rank(ctx, limit, Integer.MAX_VALUE);
  }

  /** Same scoring, but only songs you've played at most {@code maxPlays} times (default: unplayed). */
  public static List<Song> discovery(Context ctx, int limit) {
    return rank(ctx, limit, 0);
  }

  private static List<Song> rank(Context ctx, int limit, int maxPlays) {
    List<Song> songs = MusicLoader.loadLibrary(ctx);
    Map<String, SongMetadataEntity> metaById = new HashMap<>();
    for (SongMetadataEntity e : AppDatabase.get(ctx).songMetadataDao().getAll()) {
      if ("COMPLETED".equals(e.status)) metaById.put(e.songId, e);
    }

    PlaybackStatsManager stats = PlaybackStatsManager.get(ctx);
    Map<String, Integer> plays = stats.getPlayCounts();
    Set<String> recent = new HashSet<>(stats.getRecentlyPlayed(RECENT_PENALTY_WINDOW));
    TasteProfile external = TasteProfile.load(ctx);

    Profile profile = buildProfile(songs, metaById, plays, external);
    if (profile.genres.isEmpty() && profile.artists.isEmpty()) return new ArrayList<>();

    Random random = new Random();
    List<Scored> scored = new ArrayList<>();
    for (Song song : songs) {
      SongMetadataEntity meta = metaById.get(song.id);
      if (meta == null) continue;
      int playCount = plays.containsKey(song.id) ? plays.get(song.id) : 0;
      if (playCount > maxPlays) continue;

      double genreScore = genreScore(meta, profile.genres);
      double artistScore = song.artist == null ? 0
              : profile.artists.getOrDefault(song.artist.toLowerCase(Locale.ROOT), 0.0);
      double similarBoost = song.artist != null
              && profile.similarArtists.contains(song.artist.toLowerCase(Locale.ROOT)) ? 1.0 : 0.0;
      double novelty = 1.0 / (1 + playCount); // unplayed = 1.0, played once = 0.5, ...
      double recentPenalty = recent.contains(song.id) ? 1.0 : 0.0;

      double score = 0.55 * genreScore
              + 0.20 * artistScore
              + 0.15 * similarBoost
              + 0.10 * novelty
              - 0.30 * recentPenalty
              + random.nextDouble() * 0.05; // a little variety between refreshes

      if (genreScore > 0 || artistScore > 0 || similarBoost > 0) {
        scored.add(new Scored(song, score));
      }
    }

    Collections.sort(scored, (a, b) -> Double.compare(b.score, a.score));
    List<Song> result = new ArrayList<>();
    for (int i = 0; i < Math.min(limit, scored.size()); i++) result.add(scored.get(i).song);
    return result;
  }

  /**
   * Average profile weight of a song's genres. The primary genre counts the most; later ones
   * count less, so a song with many loosely-related tags doesn't beat a precise match.
   */
  private static double genreScore(SongMetadataEntity meta, Map<String, Double> profile) {
    List<String> genres = genreList(meta);
    if (genres.isEmpty()) return 0;
    double sum = 0, weightSum = 0;
    for (int i = 0; i < genres.size(); i++) {
      double w = 1.0 / (1 + i * 0.5);
      sum += profile.getOrDefault(genres.get(i), 0.0) * w;
      weightSum += w;
    }
    return weightSum == 0 ? 0 : sum / weightSum;
  }

  private static Profile buildProfile(List<Song> songs, Map<String, SongMetadataEntity> metaById,
                                      Map<String, Integer> plays, TasteProfile external) {
    Map<String, Double> localGenres = new HashMap<>();
    Map<String, Double> localArtists = new HashMap<>();
    Map<String, Double> playsByArtist = new HashMap<>();
    Map<String, SongMetadataEntity> metaByArtist = new HashMap<>();

    for (Song song : songs) {
      int p = plays.containsKey(song.id) ? plays.get(song.id) : 0;
      if (p <= 0) continue;
      double w = Math.log1p(p); // diminishing returns: 50 plays != 50x one play

      if (song.artist != null) {
        String a = song.artist.toLowerCase(Locale.ROOT);
        localArtists.merge(a, w, Double::sum);
        playsByArtist.merge(a, (double) p, Double::sum);
        SongMetadataEntity meta = metaById.get(song.id);
        if (meta != null && meta.similarArtists != null) metaByArtist.putIfAbsent(a, meta);
      }

      SongMetadataEntity meta = metaById.get(song.id);
      if (meta == null) continue;
      List<String> genres = genreList(meta);
      for (int i = 0; i < genres.size(); i++) {
        localGenres.merge(genres.get(i), w / (1 + i * 0.5), Double::sum);
      }
    }
    normalize(localGenres);
    normalize(localArtists);

    Profile profile = new Profile();
    boolean hasLocal = !localGenres.isEmpty();
    boolean hasExternal = !external.isEmpty();
    double lw = hasLocal ? (hasExternal ? LOCAL_WEIGHT : 1.0) : 0.0;
    double fw = hasExternal ? (hasLocal ? EXTERNAL_WEIGHT : 1.0) : 0.0;
    blend(profile.genres, localGenres, lw, external.genres, fw);
    blend(profile.artists, localArtists, lw, external.artists, fw);

    // Artists similar to the ones you play most (from cached Last.fm similar-artist data, if you have a key).
    List<Map.Entry<String, Double>> top = new ArrayList<>(playsByArtist.entrySet());
    Collections.sort(top, (a, b) -> Double.compare(b.getValue(), a.getValue()));
    for (int i = 0; i < Math.min(TOP_ARTISTS_FOR_SIMILAR, top.size()); i++) {
      SongMetadataEntity meta = metaByArtist.get(top.get(i).getKey());
      if (meta == null || meta.similarArtists == null) continue;
      for (String name : meta.similarArtists.split(",")) {
        String n = name.trim().toLowerCase(Locale.ROOT);
        if (!n.isEmpty()) profile.similarArtists.add(n);
      }
    }
    return profile;
  }

  private static void blend(Map<String, Double> out, Map<String, Double> a, double aw,
                            Map<String, Double> b, double bw) {
    for (Map.Entry<String, Double> e : a.entrySet()) out.merge(e.getKey(), e.getValue() * aw, Double::sum);
    for (Map.Entry<String, Double> e : b.entrySet()) out.merge(e.getKey(), e.getValue() * bw, Double::sum);
  }

  private static void normalize(Map<String, Double> map) {
    double max = 0;
    for (double v : map.values()) max = Math.max(max, v);
    if (max <= 0) return;
    for (Map.Entry<String, Double> e : map.entrySet()) e.setValue(e.getValue() / max);
  }

  private static List<String> genreList(SongMetadataEntity meta) {
    List<String> out = new ArrayList<>();
    if (meta.genres != null && !meta.genres.isEmpty()) {
      for (String g : meta.genres.split(",")) {
        String t = g.trim().toLowerCase(Locale.ROOT);
        if (!t.isEmpty()) out.add(t);
      }
    } else if (meta.genre != null && !meta.genre.isEmpty()) {
      out.add(meta.genre.toLowerCase(Locale.ROOT));
    }
    return out;
  }

  private static class Profile {
    final Map<String, Double> genres = new HashMap<>();
    final Map<String, Double> artists = new HashMap<>();
    final Set<String> similarArtists = new HashSet<>();
  }

  private static class Scored {
    final Song song;
    final double score;

    Scored(Song song, double score) {
      this.song = song;
      this.score = score;
    }
  }
}
