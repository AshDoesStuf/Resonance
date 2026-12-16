package me.ash.resonance.yt;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Parses the response of the YouTube Music {@code /next} endpoint when it is
 * called with a radio playlist ({@code RDAMVM<videoId>}) into a list of
 * {@link YtTrack}s.
 * <p>
 * Pure JSON parsing only — no networking — so it stays easy to test and the
 * request side lives in {@link YtMusicService#fetchRelatedTracks}.
 */
final class YtRelatedParser {

  private YtRelatedParser() {
  }

  /**
   * @param json        full {@code /next} response body
   * @param seedVideoId the video the radio was seeded from (always the first
   *                    item in the panel, so it is skipped)
   */
  static List<YtTrack> parse(JSONObject json, String seedVideoId) {
    List<YtTrack> out = new ArrayList<>();
    JSONArray items = findPanelItems(json);
    if (items == null) return out;

    Set<String> seen = new HashSet<>();
    for (int i = 0; i < items.length(); i++) {
      JSONObject item = items.optJSONObject(i);
      if (item == null) continue;

      JSONObject renderer = item.optJSONObject("playlistPanelVideoRenderer");
      if (renderer == null) {
        // Radio results sometimes wrap the real renderer (video + audio variant)
        JSONObject wrapper = item.optJSONObject("playlistPanelVideoWrapperRenderer");
        JSONObject primary = wrapper != null ? wrapper.optJSONObject("primaryRenderer") : null;
        renderer = primary != null ? primary.optJSONObject("playlistPanelVideoRenderer") : null;
      }
      if (renderer == null) continue;

      YtTrack track = parseRenderer(renderer);
      if (track == null) continue;
      if (track.videoId.equals(seedVideoId)) continue;
      if (!seen.add(track.videoId)) continue;
      out.add(track);
    }
    return out;
  }

  private static JSONArray findPanelItems(JSONObject json) {
    JSONObject panel = json
        .optJSONObject("contents");
    panel = child(panel, "singleColumnMusicWatchNextResultsRenderer");
    panel = child(panel, "tabbedRenderer");
    panel = child(panel, "watchNextTabbedResultsRenderer");
    if (panel == null) return null;

    JSONArray tabs = panel.optJSONArray("tabs");
    if (tabs == null || tabs.length() == 0) return null;

    JSONObject tab = tabs.optJSONObject(0);
    tab = child(tab, "tabRenderer");
    tab = child(tab, "content");
    tab = child(tab, "musicQueueRenderer");
    tab = child(tab, "content");
    tab = child(tab, "playlistPanelRenderer");
    return tab != null ? tab.optJSONArray("contents") : null;
  }

  private static JSONObject child(JSONObject parent, String key) {
    return parent != null ? parent.optJSONObject(key) : null;
  }

  private static YtTrack parseRenderer(JSONObject r) {
    String videoId = r.optString("videoId", "");
    if (videoId.isEmpty()) return null;

    String title = firstRunText(r.optJSONObject("title"));
    if (title == null || title.isEmpty()) return null;

    // Byline looks like: Artist [& Artist2] • Album • Year
    // Artist is everything before the first bullet; album is the run that
    // links to an album page (browseId MPREb…).
    StringBuilder artist = new StringBuilder();
    String album = null;
    JSONObject byline = r.optJSONObject("longBylineText");
    if (byline == null) byline = r.optJSONObject("shortBylineText");
    JSONArray runs = byline != null ? byline.optJSONArray("runs") : null;
    if (runs != null) {
      boolean pastArtist = false;
      for (int i = 0; i < runs.length(); i++) {
        JSONObject run = runs.optJSONObject(i);
        if (run == null) continue;
        String text = run.optString("text", "");
        if (text.contains("•")) {
          pastArtist = true;
          continue;
        }
        if (!pastArtist) {
          artist.append(text);
        } else if (album == null && isAlbumRun(run)) {
          album = text.trim();
        }
      }
    }

    long duration = parseDuration(firstRunText(r.optJSONObject("lengthText")));

    String thumb = null;
    JSONObject thumbObj = r.optJSONObject("thumbnail");
    JSONArray thumbs = thumbObj != null ? thumbObj.optJSONArray("thumbnails") : null;
    if (thumbs != null && thumbs.length() > 0) {
      JSONObject last = thumbs.optJSONObject(thumbs.length() - 1);
      if (last != null) thumb = last.optString("url", null);
    }

    String artistName = artist.toString().replace(" - Topic", "").trim();
    return new YtTrack(videoId, title, artistName, album, thumb, duration,
        "https://www.youtube.com/watch?v=" + videoId);
  }

  private static boolean isAlbumRun(JSONObject run) {
    JSONObject nav = run.optJSONObject("navigationEndpoint");
    JSONObject browse = nav != null ? nav.optJSONObject("browseEndpoint") : null;
    if (browse == null) return false;
    String browseId = browse.optString("browseId", "");
    return browseId.startsWith("MPREb") || browseId.startsWith("OLAK5uy");
  }

  private static String firstRunText(JSONObject textObj) {
    if (textObj == null) return null;
    JSONArray runs = textObj.optJSONArray("runs");
    if (runs == null || runs.length() == 0) return null;
    JSONObject first = runs.optJSONObject(0);
    return first != null ? first.optString("text", null) : null;
  }

  /**
   * "3:45" → 225, "1:02:03" → 3723. Returns 0 if it can't be parsed.
   */
  private static long parseDuration(String text) {
    if (text == null || text.isEmpty()) return 0;
    try {
      String[] parts = text.trim().split(":");
      long total = 0;
      for (String p : parts) total = total * 60 + Long.parseLong(p.trim());
      return total;
    } catch (NumberFormatException e) {
      return 0;
    }
  }
}
