package me.ash.resonance.playlist;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import me.ash.resonance.db.AppDatabase;
import me.ash.resonance.db.PlaylistDao;
import me.ash.resonance.db.PlaylistEntity;
import me.ash.resonance.db.PlaylistTrackEntity;

public class PlaylistManager {

  public static final String SMART_MOST_PLAYED = "__most_played__";
  public static final String SMART_RECENTLY_PLAYED = "__recently_played__";
  public static final String SMART_RECENTLY_ADDED = "__recently_added__";
  public static final String SMART_DOWNLOADS = "__downloads__";
  private static final String PREFS = "resonance_playlists";
  private static final String KEY_FAVOURITES = "favourites";
  private static final String KEY_PLAYLISTS = "playlists";
  private static final String KEY_SORT = "playlist_sort";

  private static PlaylistManager instance;
  private final SharedPreferences prefs;
  private final PlaylistDao dao;
  private final ExecutorService executor = Executors.newSingleThreadExecutor();

  private PlaylistManager(Context ctx) {
    prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    dao = AppDatabase.get(ctx).playlistDao();
    migrateIfNeeded();
  }

  public static PlaylistManager get(Context ctx) {
    if (instance == null) instance = new PlaylistManager(ctx.getApplicationContext());
    return instance;
  }

  private void migrateIfNeeded() {
    // Check if Room is empty but SharedPreferences has data
    executor.execute(() -> {
      if (dao.getAllPlaylists().isEmpty()) {
        String json = prefs.getString(KEY_PLAYLISTS, null);
        if (json != null && !json.equals("{}")) {
          try {
            JSONObject obj = new JSONObject(json);
            for (java.util.Iterator<String> it = obj.keys(); it.hasNext(); ) {
              String name = it.next();
              JSONArray arr = obj.getJSONArray(name);
              List<String> ids = new ArrayList<>();
              for (int i = 0; i < arr.length(); i++) ids.add(arr.getString(i));

              PlaylistEntity entity = new PlaylistEntity();
              entity.name = name;
              entity.dirty = true;
              long pid = dao.insertPlaylist(entity);
              dao.updatePlaylistTracks(pid, ids);
            }
          } catch (Exception ignored) {
          }
        }
      }
    });
  }

  // ── Favourites ────────────────────────────────────────────────────────
  // ... (keep favourites in SharedPreferences for now as they are handled differently)

  // ── Favourites ────────────────────────────────────────────────────────

  public boolean isFavourite(String mediaId) {
    return getFavouriteIds().contains(mediaId);
  }

  /**
   * Returns the new state (true = now favourite)
   */
  public boolean toggleFavourite(String mediaId) {
    List<String> favs = getFavouriteIds();
    boolean nowFav;
    if (favs.contains(mediaId)) {
      favs.remove(mediaId);
      nowFav = false;
    } else {
      favs.add(0, mediaId);
      nowFav = true;
    }
    saveFavouriteIds(favs);
    return nowFav;
  }

  /**
   * Moves a song from one index to another within a playlist.
   */
  public void reorderPlaylist(String name, int fromIndex, int toIndex) {
    PlaylistEntity playlist = dao.getPlaylistByName(name);
    if (playlist == null) return;
    List<PlaylistTrackEntity> tracks = dao.getTracksForPlaylist(playlist.id);
    if (fromIndex < 0 || toIndex < 0 || fromIndex >= tracks.size() || toIndex >= tracks.size()) return;
    
    List<String> ids = new ArrayList<>();
    for (PlaylistTrackEntity t : tracks) ids.add(t.mediaId);
    
    String moved = ids.remove(fromIndex);
    ids.add(toIndex, moved);
    
    dao.updatePlaylistTracks(playlist.id, ids);
  }

  public void appendSongsToPlaylist(String playlistName, List<String> mediaIds) {
    PlaylistEntity playlist = dao.getPlaylistByName(playlistName);
    if (playlist == null) return;
    List<PlaylistTrackEntity> tracks = dao.getTracksForPlaylist(playlist.id);
    List<String> ids = new ArrayList<>();
    for (PlaylistTrackEntity t : tracks) ids.add(t.mediaId);
    
    for (String id : mediaIds) {
      if (!ids.contains(id)) ids.add(id);
    }
    dao.updatePlaylistTracks(playlist.id, ids);
  }

  public void saveQueueAsPlaylist(String name, List<String> ids) {
    PlaylistEntity playlist = dao.getPlaylistByName(name);
    if (playlist == null) {
      playlist = new PlaylistEntity();
      playlist.name = name;
      long pid = dao.insertPlaylist(playlist);
      dao.updatePlaylistTracks(pid, ids);
    } else {
      dao.updatePlaylistTracks(playlist.id, ids);
    }
  }

  /**
   * Duplicates a playlist with " (Copy)" appended to the name.
   */
  public void duplicatePlaylist(String name) {
    PlaylistEntity playlist = dao.getPlaylistByName(name);
    if (playlist == null) return;
    
    String copyName = name + " (Copy)";
    int suffix = 2;
    while (dao.getPlaylistByName(copyName) != null) copyName = name + " (Copy " + suffix++ + ")";
    
    List<PlaylistTrackEntity> tracks = dao.getTracksForPlaylist(playlist.id);
    List<String> ids = new ArrayList<>();
    for (PlaylistTrackEntity t : tracks) ids.add(t.mediaId);
    
    PlaylistEntity copy = new PlaylistEntity();
    copy.name = copyName;
    long cid = dao.insertPlaylist(copy);
    dao.updatePlaylistTracks(cid, ids);
  }

  public List<String> getFavouriteIds() {
    List<String> ids = new ArrayList<>();
    try {
      JSONArray arr = new JSONArray(prefs.getString(KEY_FAVOURITES, "[]"));
      for (int i = 0; i < arr.length(); i++) ids.add(arr.getString(i));
    } catch (Exception ignored) {
    }
    return ids;
  }

  private void saveFavouriteIds(List<String> ids) {
    prefs.edit().putString(KEY_FAVOURITES, new JSONArray(ids).toString()).apply();
  }

  // ── Named playlists ───────────────────────────────────────────────────

  /**
   * Returns map of playlistName → list of mediaIds, insertion-ordered
   */
  public Map<String, List<String>> getAllPlaylists() {
    Map<String, List<String>> map = new LinkedHashMap<>();
    List<PlaylistEntity> playlists = dao.getAllPlaylists();
    for (PlaylistEntity p : playlists) {
      List<PlaylistTrackEntity> tracks = dao.getTracksForPlaylist(p.id);
      List<String> ids = new ArrayList<>();
      for (PlaylistTrackEntity t : tracks) ids.add(t.mediaId);
      map.put(p.name, ids);
    }
    return map;
  }

  public void createPlaylist(String name) {
    if (dao.getPlaylistByName(name) == null) {
      PlaylistEntity entity = new PlaylistEntity();
      entity.name = name;
      dao.insertPlaylist(entity);
    }
  }

  public void setPlaylistSort(String playlistName, String sortMode) {
    prefs.edit().putString(KEY_SORT + "_" + playlistName, sortMode).apply();
  }

  public String getPlaylistSort(String playlistName) {
    return prefs.getString(KEY_SORT + "_" + playlistName, "NONE");
  }

  public void addToPlaylist(String playlistName, String mediaId) {
    PlaylistEntity playlist = dao.getPlaylistByName(playlistName);
    if (playlist == null) return;
    List<PlaylistTrackEntity> tracks = dao.getTracksForPlaylist(playlist.id);
    List<String> ids = new ArrayList<>();
    for (PlaylistTrackEntity t : tracks) ids.add(t.mediaId);
    
    if (!ids.contains(mediaId)) {
      ids.add(mediaId);
      dao.updatePlaylistTracks(playlist.id, ids);
    }
  }

  public void removeFromPlaylist(String playlistName, String mediaId) {
    PlaylistEntity playlist = dao.getPlaylistByName(playlistName);
    if (playlist == null) return;
    List<PlaylistTrackEntity> tracks = dao.getTracksForPlaylist(playlist.id);
    List<String> ids = new ArrayList<>();
    for (PlaylistTrackEntity t : tracks) ids.add(t.mediaId);
    
    if (ids.remove(mediaId)) {
      dao.updatePlaylistTracks(playlist.id, ids);
    }
  }

  public void deletePlaylist(String name) {
    dao.deletePlaylistByName(name);
  }

  public boolean isInPlaylist(String playlistName, String mediaId) {
    PlaylistEntity playlist = dao.getPlaylistByName(playlistName);
    if (playlist == null) return false;
    List<PlaylistTrackEntity> tracks = dao.getTracksForPlaylist(playlist.id);
    for (PlaylistTrackEntity t : tracks) {
      if (t.mediaId.equals(mediaId)) return true;
    }
    return false;
  }

  /**
   * Renames a playlist while preserving its position in the list and all its songs.
   * No-op if oldName doesn't exist or newName is already taken.
   */
  public void renamePlaylist(String oldName, String newName) {
    if (dao.getPlaylistByName(newName) != null) return;
    dao.renamePlaylist(oldName, newName, System.currentTimeMillis());
  }
}