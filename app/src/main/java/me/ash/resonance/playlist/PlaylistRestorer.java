package me.ash.resonance.playlist;

import android.content.Context;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import me.ash.resonance.MusicLoader;
import me.ash.resonance.db.AppDatabase;
import me.ash.resonance.db.PlaylistDao;
import me.ash.resonance.db.PlaylistEntity;
import me.ash.resonance.db.PlaylistTrackEntity;
import me.ash.resonance.server.ServerRepository;
import me.ash.resonance.song.Song;

public class PlaylistRestorer {

  /**
   * Server playlists that no longer exist on this device. Call off the main thread.
   */
  public static List<ServerRepository.RemotePlaylist> findMissing(Context ctx) throws IOException {
    Set<String> localIds = new HashSet<>();
    for (PlaylistEntity p : AppDatabase.get(ctx).playlistDao().getAllPlaylists()) {
      localIds.add(p.clientPlaylistId);
    }
    List<ServerRepository.RemotePlaylist> missing = new ArrayList<>();
    for (ServerRepository.RemotePlaylist p : ServerRepository.get(ctx).getPlaylists()) {
      if (p.clientPlaylistId != null && !localIds.contains(p.clientPlaylistId)) missing.add(p);
    }
    return missing;
  }

  public static void restore(Context ctx, ServerRepository.RemotePlaylist remote) throws IOException {
    List<ServerRepository.RemoteTrack> tracks =
        ServerRepository.get(ctx).getPlaylist(remote.id).tracks;

    // Prefer whatever ID the library currently uses for each file
    Map<String, String> idsByHash = new HashMap<>();
    for (Song s : MusicLoader.loadSongs(ctx)) {
      if (s.contentHash != null) idsByHash.put(s.contentHash, s.id);
    }

    AppDatabase db = AppDatabase.get(ctx);
    PlaylistDao dao = db.playlistDao();
    db.runInTransaction(() -> {
      String name = remote.name;
      for (int n = 1; dao.getPlaylistByName(name) != null; n++) {
        name = remote.name + " (Restored " + n + ")";
      }

      PlaylistEntity entity = new PlaylistEntity();
      entity.name = name;
      entity.clientPlaylistId = remote.clientPlaylistId; // keeps it linked to the server copy
      entity.serverPlaylistId = remote.id;
      entity.dirty = false;
      long playlistId = dao.insertPlaylist(entity);

      List<PlaylistTrackEntity> rows = new ArrayList<>();
      for (ServerRepository.RemoteTrack t : tracks) {
        PlaylistTrackEntity row = new PlaylistTrackEntity();
        row.playlistId = playlistId;
        String localId = idsByHash.get(t.contentHash);
        row.mediaId = localId != null ? localId : t.id;
        row.position = rows.size();
        rows.add(row);
      }
      dao.insertTracks(rows);
    });
  }
}