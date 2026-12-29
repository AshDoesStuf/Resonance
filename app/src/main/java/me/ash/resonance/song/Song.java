package me.ash.resonance.song;

import android.net.Uri;

public class Song {
  public String id;
  public String videoId;
  public String serverId;
  public String path;
  public String contentHash;
  public String title;
  public String artist;
  public String album;
  public String duration;
  public Uri uri;
  public Uri albumArtUri;
  public long dateAdded = 0;

  public boolean downloaded = false;
  public boolean local = false;
  public boolean server = false;
  public boolean imported = false;
  /** A stale or second database entry: playlists can still resolve it, library lists skip it. */
  public boolean hidden = false;

  public Song(String id, String title, String artist, String album, String duration, Uri uri, Uri albumArtUri) {
    this(id, null, title, artist, album, duration, uri, albumArtUri);
  }

  public Song(String id, String serverId, String title, String artist, String album, String duration, Uri uri, Uri albumArtUri) {
    this.id = id;
    this.serverId = serverId;
    this.title = title;
    this.artist = artist;
    this.album = album;
    this.duration = duration;
    this.uri = uri;
    this.albumArtUri = albumArtUri;
  }

  public boolean isDownloaded() {
    return downloaded;
  }

  public boolean isImported() {
    return imported;
  }

  public boolean isLocal() {
    return local;
  }

  public boolean isServer() {
    return server;
  }
}
