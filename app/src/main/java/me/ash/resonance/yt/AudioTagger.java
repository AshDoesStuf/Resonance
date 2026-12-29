package me.ash.resonance.yt;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.util.Log;

import org.jaudiotagger.audio.AudioFile;
import org.jaudiotagger.audio.AudioFileIO;
import org.jaudiotagger.tag.FieldKey;
import org.jaudiotagger.tag.Tag;
import org.jaudiotagger.tag.TagOptionSingleton;
import org.jaudiotagger.tag.mp4.Mp4Tag;
import org.jaudiotagger.tag.vorbiscomment.VorbisCommentFieldKey;
import org.jaudiotagger.tag.vorbiscomment.VorbisCommentTag;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Base64;

import okhttp3.Request;
import okhttp3.Response;

/** Writes title, artist, album and cover art into AAC (MP4) or Opus (WebM/Ogg) audio. */
final class AudioTagger {

  private static final String TAG = "AudioTagger";
  static final String HASH_PREFIX = "resonance-sha256:";

  private AudioTagger() {
  }

  /** Returns a new tagged temp file. The caller deletes it. */
  static File tag(Context ctx, File source, YtTrack track) throws Exception {
    return tag(ctx, source, track, null);
  }

  /** originalHash, if given, is stored so backups keep identifying the song by it. */
  static File tag(Context ctx, File source, YtTrack track, String originalHash) throws Exception {
    // Go by the content: old ".opus" downloads are really WebM
    String container = container(source);
    boolean mp4 = container.equals("mp4");
    // jaudiotagger picks its reader from the extension
    File out = File.createTempFile("tagged_", mp4 ? ".m4a" : ".opus", ctx.getCacheDir());
    try {
      if (container.equals("ogg")) {
        Files.copy(source.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING);
      } else {
        // Both repack without re-encoding: fragmented MP4 to plain MP4, WebM to Ogg
        remux(source, out, mp4
            ? MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            : MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG);
      }

      TagOptionSingleton.getInstance().setAndroid(true);
      AudioFile file = AudioFileIO.read(out);
      Tag tag = file.getTagOrCreateAndSetDefault();
      tag.setField(FieldKey.TITLE, track.title);
      tag.setField(FieldKey.ARTIST, track.artist != null ? track.artist : "Unknown Artist");
      // A shared placeholder album would make other apps group unrelated songs together
      tag.setField(FieldKey.ALBUM, track.albumName != null ? track.albumName : track.title);

      if (originalHash != null) {
        tag.setField(FieldKey.COMMENT, HASH_PREFIX + originalHash);
      }

      byte[] art = fetchCover(track.thumbnailUrl);
      if (art != null && tag instanceof Mp4Tag) {
        tag.setField(((Mp4Tag) tag).createArtworkField(art));
      } else if (art != null && tag instanceof VorbisCommentTag) {
        VorbisCommentTag vorbis = (VorbisCommentTag) tag;
        vorbis.setField(vorbis.createField(
            VorbisCommentFieldKey.METADATA_BLOCK_PICTURE, pictureBlock(art)));
      }
      file.commit();
      return out;
    } catch (Exception e) {
      out.delete();
      throw e;
    }
  }

  private static String container(File file) throws Exception {
    byte[] head = new byte[8];
    try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
      in.readFully(head);
    }
    String text = new String(head, StandardCharsets.ISO_8859_1);
    if (text.startsWith("OggS")) return "ogg";
    if (text.startsWith("\u001A\u0045\u00DF\u00A3")) return "webm";
    if (text.substring(4).equals("ftyp")) return "mp4";
    throw new IllegalArgumentException("Unsupported audio container");
  }

  /** Base64 FLAC picture block, which is how Ogg files carry cover art. */
  private static String pictureBlock(byte[] jpeg) {
    byte[] mime = "image/jpeg".getBytes(StandardCharsets.US_ASCII);
    BitmapFactory.Options size = new BitmapFactory.Options();
    size.inJustDecodeBounds = true;
    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, size);

    ByteBuffer block = ByteBuffer.allocate(32 + mime.length + jpeg.length);
    block.putInt(3) // front cover
        .putInt(mime.length).put(mime)
        .putInt(0) // no description
        .putInt(size.outWidth).putInt(size.outHeight)
        .putInt(24).putInt(0) // colour depth, not indexed
        .putInt(jpeg.length).put(jpeg);
    return Base64.getEncoder().encodeToString(block.array());
  }

  private static void remux(File in, File out, int outputFormat) throws Exception {
    MediaExtractor extractor = new MediaExtractor();
    MediaMuxer muxer = null;
    try {
      extractor.setDataSource(in.getAbsolutePath());
      MediaFormat format = extractor.getTrackFormat(0);
      if (outputFormat == MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG
          && !MediaFormat.MIMETYPE_AUDIO_OPUS.equals(format.getString(MediaFormat.KEY_MIME))) {
        throw new IllegalArgumentException("Not Opus audio: " + format.getString(MediaFormat.KEY_MIME));
      }
      extractor.selectTrack(0);

      muxer = new MediaMuxer(out.getAbsolutePath(), outputFormat);
      int outTrack = muxer.addTrack(format);
      muxer.start();

      ByteBuffer buffer = ByteBuffer.allocate(1024 * 1024);
      MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
      int size;
      while ((size = extractor.readSampleData(buffer, 0)) >= 0) {
        info.set(0, size, extractor.getSampleTime(), MediaCodec.BUFFER_FLAG_KEY_FRAME);
        muxer.writeSampleData(outTrack, buffer, info);
        extractor.advance();
      }
      muxer.stop();
    } finally {
      if (muxer != null) muxer.release();
      extractor.release();
    }
  }

  /** Square JPEG cover, or null if it can't be fetched. */
  private static byte[] fetchCover(String url) {
    if (url == null) return null;
    // Google image URLs encode the size; ask for a large one instead of the list thumbnail
    String large = url.replaceFirst("=w\\d+-h\\d+", "=w1080-h1080");
    try (Response resp = YtMusicService.get().http
        .newCall(new Request.Builder().url(large).build()).execute()) {
      if (!resp.isSuccessful() || resp.body() == null) return null;
      byte[] data = resp.body().bytes();
      Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length);
      if (bmp == null) return null;

      // Video thumbnails are 16:9, so crop to the centre
      int side = Math.min(bmp.getWidth(), bmp.getHeight());
      Bitmap square = Bitmap.createBitmap(bmp,
          (bmp.getWidth() - side) / 2, (bmp.getHeight() - side) / 2, side, side);
      ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
      square.compress(Bitmap.CompressFormat.JPEG, 90, jpeg);
      return jpeg.toByteArray();
    } catch (Exception e) {
      Log.w(TAG, "Cover fetch failed: " + large, e);
      return null;
    }
  }
}
