package me.ash.resonance.recommend;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A set of songs that recognises the same song under a different video ID or spelling
 * ("Song (Official Video)" by "X - Topic" is "Song" by "X").
 * <p>
 * Remixes, live and acoustic versions keep their own identity. Pure Java, not thread safe.
 */
public class KnownTracks {

  /** Only used when one side has no artist: durations must then be this close. */
  private static final long UNKNOWN_ARTIST_TOLERANCE_SECONDS = 5;

  private static final String NOISE =
      "official|video|audio|lyrics?|visuali[sz]er|remaster(ed)?|hd|hq|4k|mv|m/v|explicit"
          + "|feat\\.?|ft\\.?|featuring|(single|album) version";

  private static final Pattern BRACKETED_NOISE = Pattern.compile(
      "[(\\[【][^()\\[\\]【】]*(?<![\\p{L}\\p{N}])(" + NOISE + ")(?![\\p{L}\\p{N}])[^()\\[\\]【】]*[)\\]】]");
  private static final Pattern TRAILING_NOISE = Pattern.compile(
      "\\s+(-|\\|)\\s+[^-|]*\\b(remaster(ed)?|official|lyrics?|(single|album) version)\\b[^-|]*$"
          + "|\\s+(feat\\.?|ft\\.|featuring)\\s.*$");
  private static final Pattern DASH = Pattern.compile("\\s+[-–—]\\s+");
  private static final Pattern ARTIST_SEPARATOR =
      Pattern.compile("\\s*(,|;|&|/|\\s(x|and|feat\\.?|ft\\.?|featuring)\\s)\\s*");

  private final Set<String> ids = new HashSet<>();
  private final Map<String, List<Entry>> byTitle = new HashMap<>();

  private static final class Entry {
    final Set<String> artists;
    final long seconds;

    Entry(Set<String> artists, long seconds) {
      this.artists = artists;
      this.seconds = seconds;
    }
  }

  public void addId(String videoId) {
    if (videoId != null && !videoId.isEmpty()) ids.add(videoId);
  }

  public void add(String videoId, String title, String artist, long seconds) {
    addId(videoId);
    Set<String> artists = artistKeys(artist);
    for (Map.Entry<String, Set<String>> v : variants(title, artists).entrySet()) {
      byTitle.computeIfAbsent(v.getKey(), k -> new ArrayList<>())
          .add(new Entry(v.getValue(), seconds));
    }
  }

  public boolean contains(String videoId, String title, String artist, long seconds) {
    if (videoId != null && ids.contains(videoId)) return true;

    for (Map.Entry<String, Set<String>> v : variants(title, artistKeys(artist)).entrySet()) {
      List<Entry> entries = byTitle.get(v.getKey());
      if (entries == null) continue;
      for (Entry e : entries) {
        if (e.artists.isEmpty() || v.getValue().isEmpty()) {
          if (e.seconds > 0 && seconds > 0
              && Math.abs(e.seconds - seconds) <= UNKNOWN_ARTIST_TOLERANCE_SECONDS) return true;
        } else {
          for (String a : v.getValue()) if (e.artists.contains(a)) return true;
        }
      }
    }
    return false;
  }

  /**
   * Title keys a song can be found under, each with its artists. "Artist - Song" style titles
   * (videos, badly tagged files) are also indexed as "Song" by "Artist".
   */
  private static Map<String, Set<String>> variants(String title, Set<String> artists) {
    Map<String, Set<String>> out = new HashMap<>();
    String clean = cleanTitle(title);
    if (clean.isEmpty()) return out;
    out.put(key(clean), artists);

    Matcher dash = DASH.matcher(clean);
    if (dash.find()) {
      Set<String> combined = new HashSet<>(artists);
      combined.addAll(artistKeys(clean.substring(0, dash.start())));
      String rest = key(clean.substring(dash.end()));
      // Only trust the split if the left side is the artist, or there is no artist at all.
      Set<String> left = artistKeys(clean.substring(0, dash.start()));
      left.retainAll(artists);
      if (artists.isEmpty() || !left.isEmpty()) out.put(rest, combined);
    }
    return out;
  }

  private static String cleanTitle(String title) {
    String t = fold(title);
    t = BRACKETED_NOISE.matcher(t).replaceAll(" ");
    t = TRAILING_NOISE.matcher(t).replaceAll("");
    return t.trim();
  }

  /** Normalised artist names; empty when unknown. */
  public static Set<String> artistKeys(String artist) {
    Set<String> out = new HashSet<>();
    String a = fold(artist).replaceAll("\\s*-\\s*topic$", "").replaceAll("\\s*vevo$", "");
    for (String part : ARTIST_SEPARATOR.split(a)) {
      String k = key(part);
      if (!k.isEmpty() && !k.equals("unknown") && !k.equals("unknownartist")) out.add(k);
    }
    return out;
  }

  /** Lowercase with Latin accents removed (other scripts keep their marks). */
  private static String fold(String s) {
    if (s == null) return "";
    String d = Normalizer.normalize(s, Normalizer.Form.NFKD).replaceAll("[\\u0300-\\u036f]", "");
    return Normalizer.normalize(d, Normalizer.Form.NFC).toLowerCase(Locale.ROOT).trim();
  }

  /** Letters and digits only. Falls back to the text itself for all-symbol names. */
  private static String key(String s) {
    String k = s.replaceAll("[^\\p{L}\\p{M}\\p{N}]", "");
    return k.isEmpty() ? s.trim() : k;
  }
}
