package me.ash.resonance.remote;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.media3.common.MediaItem;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import me.ash.resonance.services.MusicService;
import me.ash.resonance.yt.StreamData;
import me.ash.resonance.yt.YtMusicService;
import okhttp3.Request;
import okhttp3.Response;

@androidx.media3.common.util.UnstableApi
public class LocalMediaServer {
  private static final String TAG = "LocalMediaServer";

  // googlevideo throttles / refuses unbounded ranges, so YouTube requests are
  // always capped to a chunk. The browser simply asks for the next range.
  private static final long YT_CHUNK_BYTES = 2L * 1024 * 1024;
  private static final int CACHE_MAX = 128;

  private final Context context;
  private final int port;
  // mediaId -> source uri (avoids a main-thread hop for every request)
  private final java.util.concurrent.ConcurrentHashMap<String, Uri> uriCache =
          new java.util.concurrent.ConcurrentHashMap<>();
  // videoId -> resolved upstream url, independent from MusicService's cache so
  // we can evict a bad url without touching the player
  private final java.util.concurrent.ConcurrentHashMap<String, YtSource> ytCache =
          new java.util.concurrent.ConcurrentHashMap<>();
  private ExecutorService executor;
  private ServerSocket serverSocket;
  private volatile boolean running;

  public LocalMediaServer(Context context, int port) {
    this.context = context.getApplicationContext();
    this.port = port;
  }

  private static void sendStatus(OutputStream out, String status) throws IOException {
    out.write(("HTTP/1.1 " + status + "\r\n"
            + "Content-Length: 0\r\n"
            + "Connection: close\r\n"
            + "Access-Control-Allow-Origin: *\r\n\r\n").getBytes());
  }

  /**
   * Parses "bytes=a-b", "bytes=a-" and "bytes=-n". Returns {start,end} or null if unsatisfiable.
   */
  private static long[] parseRange(String header, long total) {
    try {
      String spec = header.substring(6).trim();
      int comma = spec.indexOf(',');
      if (comma >= 0) spec = spec.substring(0, comma);
      int dash = spec.indexOf('-');
      if (dash < 0) return null;
      String a = spec.substring(0, dash).trim();
      String b = spec.substring(dash + 1).trim();
      long start;
      long end;
      if (a.isEmpty()) {
        long n = Long.parseLong(b);
        if (n <= 0) return null;
        start = Math.max(0, total - n);
        end = total - 1;
      } else {
        start = Long.parseLong(a);
        end = b.isEmpty() ? total - 1 : Math.min(Long.parseLong(b), total - 1);
      }
      if (start >= total || start > end) return null;
      return new long[]{start, end};
    } catch (NumberFormatException e) {
      return null;
    }
  }

  private static long extractExpireMs(String url) {
    try {
      String expire = Uri.parse(url).getQueryParameter("expire");
      if (expire != null) return Long.parseLong(expire) * 1000L;
    } catch (Exception ignored) {
    }
    return System.currentTimeMillis() + (30 * 60 * 1000L);
  }

  // ── Request plumbing ──────────────────────────────────────────────────────

  /**
   * rangeHeader is the browser's full value, e.g. "bytes=0-". (The old code
   * prefixed another "bytes=" and sent "bytes=bytes=0-" upstream.)
   */
  private static String buildUpstreamRange(String rangeHeader, boolean capChunk) {
    long start = 0;
    long end = -1;
    boolean hasRange = rangeHeader != null && rangeHeader.startsWith("bytes=");

    if (hasRange) {
      String spec = rangeHeader.substring(6).trim();
      int comma = spec.indexOf(',');
      if (comma >= 0) spec = spec.substring(0, comma);
      int dash = spec.indexOf('-');
      if (dash < 0) return capChunk ? "bytes=0-" + (YT_CHUNK_BYTES - 1) : rangeHeader;
      String a = spec.substring(0, dash).trim();
      String b = spec.substring(dash + 1).trim();
      if (a.isEmpty()) return "bytes=" + spec; // suffix range, forward untouched
      try {
        start = Long.parseLong(a);
        if (!b.isEmpty()) end = Long.parseLong(b);
      } catch (NumberFormatException e) {
        start = 0;
        end = -1;
      }
    }

    if (!capChunk) return hasRange ? rangeHeader : null;

    long capEnd = start + YT_CHUNK_BYTES - 1;
    if (end < 0 || end > capEnd) end = capEnd;
    return "bytes=" + start + "-" + end;
  }

  public synchronized void start() {
    if (running) return;
    running = true;
    // Cached pool: a browser keeps several connections open at once (current
    // track, preload, seeks, artwork) and a blocked write holds a thread for as
    // long as the browser doesn't read. A fixed pool of 4 starves quickly.
    executor = Executors.newCachedThreadPool();
    new Thread(() -> {
      try {
        serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        serverSocket.bind(new java.net.InetSocketAddress(port));
        Log.i(TAG, "Local media server started on port " + port);
        while (running) {
          Socket socket = serverSocket.accept();
          executor.execute(() -> handleRequest(socket));
        }
      } catch (Exception e) {
        if (running) {
          Log.e(TAG, "Error in local media server", e);
        }
      }
    }, "LocalMediaServer-accept").start();
  }

  // ── Artwork ───────────────────────────────────────────────────────────────

  public synchronized void stop() {
    running = false;
    try {
      if (serverSocket != null) {
        serverSocket.close();
      }
      if (executor != null) {
        executor.shutdownNow();
      }
    } catch (Exception e) {
      Log.e(TAG, "Error stopping local media server", e);
    }
  }

  // ── Stream dispatch ───────────────────────────────────────────────────────

  private void handleRequest(Socket socket) {
    try {
      socket.setSoTimeout(10000);
      socket.setTcpNoDelay(true);
    } catch (Exception ignored) {
    }
    try (InputStream in = socket.getInputStream();
         OutputStream out = new BufferedOutputStream(socket.getOutputStream(), 16384)) {

      java.io.BufferedReader reader = new java.io.BufferedReader(
              new java.io.InputStreamReader(in)
      );
      String line = reader.readLine();
      if (line == null) return;

      String rangeHeader = null;
      String headerLine;
      while ((headerLine = reader.readLine()) != null && !headerLine.isEmpty()) {
        if (headerLine.toLowerCase().startsWith("range:")) {
          rangeHeader = headerLine.substring(6).trim();
        }
      }

      if (line.startsWith("GET /artwork/")) {
        handleArtwork(line, out);
      } else if (line.startsWith("GET /stream/")) {
        handleStream(line, rangeHeader, out);
      } else {
        sendStatus(out, "400 Bad Request");
      }
      out.flush();
    } catch (java.net.SocketException e) {
      // Browser aborted (seek, track change, preload swap). Completely normal.
      Log.d(TAG, "Client closed connection: " + e.getMessage());
    } catch (Exception e) {
      Log.e(TAG, "Error handling request", e);
    } finally {
      try {
        socket.close();
      } catch (Exception ignored) {
      }
    }
  }

  private void handleArtwork(String requestLine, OutputStream out) throws Exception {
    String path = requestLine.split(" ")[1];
    String albumId = path.substring("/artwork/".length());
    if (albumId.contains("?")) {
      albumId = albumId.substring(0, albumId.indexOf("?"));
    }

    Uri artworkUri = Uri.parse("content://media/external/audio/albumart/" + albumId);

    InputStream is;
    try {
      is = context.getContentResolver().openInputStream(artworkUri);
    } catch (Exception e) {
      is = null;
    }
    if (is == null) {
      sendStatus(out, "404 Not Found");
      return;
    }

    try (InputStream stream = is) {
      out.write(("HTTP/1.1 200 OK\r\n"
              + "Content-Type: image/jpeg\r\n"
              + "Connection: close\r\n"
              + "Cache-Control: max-age=86400\r\n"
              + "Access-Control-Allow-Origin: *\r\n\r\n").getBytes());
      byte[] buffer = new byte[8192];
      int read;
      while ((read = stream.read(buffer)) != -1) {
        out.write(buffer, 0, read);
      }
    }
  }

  // ── Local files ───────────────────────────────────────────────────────────

  private void handleStream(String requestLine, String rangeHeader, OutputStream out) throws Exception {
    String path = requestLine.split(" ")[1];
    String id = path.substring("/stream/".length());
    if (id.contains("?")) {
      id = id.substring(0, id.indexOf("?"));
    }
    final String trackId = Uri.decode(id);

    Uri uri = lookupUri(trackId);
    if (uri == null) {
      sendStatus(out, "404 Not Found");
      return;
    }

    String scheme = uri.getScheme();
    if ("ytmusic".equals(scheme)) {
      handleYoutubeStream(trackId, rangeHeader, out);
    } else if ("resonanceserver".equals(scheme)) {
      handleServerStream(uri, rangeHeader, out);
    } else {
      handleLocalStream(uri, rangeHeader, out);
    }
  }

  /**
   * Finds the uri of a queued track. Cached after the first (main thread) lookup.
   */
  private Uri lookupUri(String trackId) {
    Uri cached = uriCache.get(trackId);
    if (cached != null) return cached;

    MusicService musicService = MusicService.getInstance();
    if (musicService == null) return null;

    final Uri[] found = new Uri[1];
    final CountDownLatch latch = new CountDownLatch(1);
    new Handler(Looper.getMainLooper()).post(() -> {
      try {
        androidx.media3.common.Player player = musicService.getPlayer();
        if (player != null) {
          for (int i = 0; i < player.getMediaItemCount(); i++) {
            MediaItem item = player.getMediaItemAt(i);
            if (Objects.equals(trackId, item.mediaId) && item.localConfiguration != null) {
              found[0] = item.localConfiguration.uri;
              break;
            }
          }
        }
      } catch (Exception e) {
        Log.e(TAG, "Error accessing player on main thread", e);
      } finally {
        latch.countDown();
      }
    });

    try {
      if (!latch.await(5, TimeUnit.SECONDS)) {
        Log.w(TAG, "Timeout waiting for player lookup");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }

    if (found[0] != null) {
      if (uriCache.size() > CACHE_MAX) uriCache.clear();
      uriCache.put(trackId, found[0]);
    }
    return found[0];
  }

  // ── Resonance server tracks (scheme "resonanceserver") ────────────────────

  private void handleLocalStream(Uri uri, String rangeHeader, OutputStream out) throws Exception {
    android.os.ParcelFileDescriptor opened = null;
    try {
      opened = context.getContentResolver().openFileDescriptor(uri, "r");
    } catch (Exception e) {
      Log.e(TAG, "Could not open " + uri, e);
    }
    if (opened == null) {
      sendStatus(out, "404 Not Found");
      return;
    }

    try (android.os.ParcelFileDescriptor pfd = opened;
         java.io.FileInputStream fis = new java.io.FileInputStream(pfd.getFileDescriptor())) {

      long total = pfd.getStatSize();
      String mime = context.getContentResolver().getType(uri);
      if (mime == null) mime = "audio/mpeg";

      long start = 0;
      long end = total - 1;
      boolean partial = false;

      if (total > 0 && rangeHeader != null && rangeHeader.startsWith("bytes=")) {
        long[] r = parseRange(rangeHeader, total);
        if (r == null) {
          out.write(("HTTP/1.1 416 Range Not Satisfiable\r\n"
                  + "Content-Range: bytes */" + total + "\r\n"
                  + "Content-Length: 0\r\n"
                  + "Connection: close\r\n"
                  + "Access-Control-Allow-Origin: *\r\n\r\n").getBytes());
          return;
        }
        start = r[0];
        end = r[1];
        partial = true;
      }

      StringBuilder h = new StringBuilder();
      h.append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
      h.append("Content-Type: ").append(mime).append("\r\n");
      h.append("Accept-Ranges: bytes\r\n");
      h.append("Connection: close\r\n");
      h.append("Access-Control-Allow-Origin: *\r\n");
      long remaining = -1;
      if (total > 0) {
        remaining = end - start + 1;
        h.append("Content-Length: ").append(remaining).append("\r\n");
        if (partial) {
          h.append("Content-Range: bytes ").append(start).append("-").append(end)
                  .append("/").append(total).append("\r\n");
        }
      }
      h.append("\r\n");
      out.write(h.toString().getBytes());
      out.flush();

      if (start > 0) fis.getChannel().position(start);

      byte[] buffer = new byte[16384];
      while (remaining != 0) {
        int toRead = remaining < 0 ? buffer.length : (int) Math.min(buffer.length, remaining);
        int read = fis.read(buffer, 0, toRead);
        if (read == -1) break;
        out.write(buffer, 0, read);
        if (remaining > 0) remaining -= read;
      }
    }
  }

  // ── YouTube proxy ─────────────────────────────────────────────────────────

  private void handleServerStream(Uri uri, String rangeHeader, OutputStream out) throws Exception {
    String serverId = uri.getLastPathSegment();
    String url = null;
    try {
      if (serverId != null && !serverId.isEmpty()) {
        url = me.ash.resonance.server.ServerRepository.get(context).getStreamUrlBlocking(serverId);
      }
    } catch (Exception e) {
      Log.w(TAG, "Server resolve failed for " + serverId, e);
    }
    if (url == null || url.isEmpty()) {
      sendStatus(out, "404 Not Found");
      return;
    }

    Response resp;
    try {
      resp = openUpstream(url, null, rangeHeader, false);
    } catch (IOException e) {
      Log.w(TAG, "Server proxy failed for " + serverId, e);
      sendStatus(out, "502 Bad Gateway");
      return;
    }
    try (Response r = resp) {
      relay(r, out);
    }
  }

  private void handleYoutubeStream(String videoId, String rangeHeader, OutputStream out) throws Exception {
    long startTime = System.currentTimeMillis();

    // Attempt 0 uses cached urls. If googlevideo refuses it (expired / client
    // rejected) we evict everything and resolve a fresh one exactly once.
    for (int attempt = 0; attempt < 2; attempt++) {
      boolean fresh = attempt > 0;

      YtSource src = null;
      try {
        src = resolveYt(videoId, fresh);
      } catch (Exception e) {
        Log.w(TAG, "YT resolve failed for " + videoId + " (attempt " + attempt + ")", e);
      }
      if (src == null) continue;

      Response resp = null;
      try {
        resp = openUpstream(src.url, src.userAgent, rangeHeader, true);
      } catch (IOException e) {
        Log.w(TAG, "YT upstream failed for " + videoId + " (attempt " + attempt + ")", e);
      }

      if (resp == null) {
        invalidateYt(videoId);
        continue;
      }

      int code = resp.code();
      if (code == 403 || code == 404 || code == 410 || code >= 500) {
        Log.w(TAG, "YT upstream HTTP " + code + " for " + videoId + " (attempt " + attempt + ")");
        resp.close();
        invalidateYt(videoId);
        continue;
      }

      Log.d(TAG, "YT Proxy TTFB for " + videoId + ": "
              + (System.currentTimeMillis() - startTime) + "ms");
      try (Response r = resp) {
        relay(r, out);
      }
      return;
    }

    sendStatus(out, "502 Bad Gateway");
  }

  private YtSource resolveYt(String videoId, boolean fresh) throws Exception {
    if (!fresh) {
      YtSource cached = ytCache.get(videoId);
      if (cached != null && System.currentTimeMillis() < cached.expireMs) return cached;

      MusicService ms = MusicService.getInstance();
      if (ms != null) {
        StreamData fromPlayer = ms.getSongUrlCache(videoId);
        if (fromPlayer != null) return rememberYt(videoId, fromPlayer);
      }
    }
    return rememberYt(videoId, YtMusicService.get().resolveStreamUrlBlocking(videoId));
  }

  private YtSource rememberYt(String videoId, StreamData sd) {
    if (sd == null || sd.url() == null || sd.url().isEmpty()) return null;
    long expireMs = extractExpireMs(sd.url()) - 60_000L;
    YtSource s = new YtSource(sd.url(), sd.userAgent(), expireMs);
    if (ytCache.size() > CACHE_MAX) ytCache.clear();
    ytCache.put(videoId, s);
    return s;
  }

  private void invalidateYt(String videoId) {
    ytCache.remove(videoId);
    try {
      YtMusicService.get().evictStreamCache(videoId);
    } catch (Exception e) {
      Log.w(TAG, "evictStreamCache failed for " + videoId, e);
    }
  }

  // ── Upstream helpers ──────────────────────────────────────────────────────

  private Response openUpstream(String url, String userAgent, String rangeHeader, boolean capChunk)
          throws IOException {
    Request.Builder rb = new Request.Builder().url(url);
    if (userAgent != null && !userAgent.isEmpty()) {
      rb.header("User-Agent", userAgent);
    }
    String range = buildUpstreamRange(rangeHeader, capChunk);
    if (range != null) {
      rb.header("Range", range);
    }
    return YtMusicService.get().http.newCall(rb.build()).execute();
  }

  private void relay(Response response, OutputStream out) throws IOException {
    int code = response.code();
    String message = response.message();
    if (message == null || message.isEmpty()) {
      message = code == 200 ? "OK" : code == 206 ? "Partial Content"
              : code == 416 ? "Range Not Satisfiable" : "Status";
    }

    StringBuilder h = new StringBuilder();
    h.append("HTTP/1.1 ").append(code).append(" ").append(message).append("\r\n");
    boolean sawAcceptRanges = false;
    for (String name : response.headers().names()) {
      if (name.equalsIgnoreCase("Content-Type")
              || name.equalsIgnoreCase("Content-Length")
              || name.equalsIgnoreCase("Content-Range")) {
        h.append(name).append(": ").append(response.header(name)).append("\r\n");
      } else if (name.equalsIgnoreCase("Accept-Ranges")) {
        sawAcceptRanges = true;
        h.append(name).append(": ").append(response.header(name)).append("\r\n");
      }
    }
    if (!sawAcceptRanges) h.append("Accept-Ranges: bytes\r\n");
    h.append("Connection: close\r\n");
    h.append("Access-Control-Allow-Origin: *\r\n\r\n");
    out.write(h.toString().getBytes());
    out.flush(); // don't make the browser wait for 16 KB of body before it sees headers

    okhttp3.ResponseBody body = response.body();
    if (body == null) return;
    InputStream is = body.byteStream();
    byte[] buffer = new byte[16384];
    int read;
    while ((read = is.read(buffer)) != -1) {
      out.write(buffer, 0, read);
    }
  }

  private record YtSource(String url, String userAgent, long expireMs) {
  }
}