package me.ash.resonance.songs;

import android.content.Context;
import android.content.res.ColorStateList;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;
import androidx.media3.common.MediaItem;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.resource.bitmap.RoundedCorners;
import com.bumptech.glide.request.RequestOptions;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;

import me.ash.resonance.R;
import me.ash.resonance.ui.SheetInsets;

/**
 * Per-song action menu, shown as a bottom sheet:
 * a header (art, title, artist) so it's clear which song was tapped,
 * a row of quick-action tiles, then a short list of the remaining actions.
 */
public class SongActionMenu {

  private static final RequestOptions ART_OPTIONS = new RequestOptions()
      .placeholder(R.drawable.music_note_24px)
      .error(R.drawable.music_note_24px)
      .transform(new RoundedCorners(24));

  public static void show(Context ctx, MediaItem song, SongContext context, ActionHandler handler) {
    BottomSheetDialog sheet = new BottomSheetDialog(ctx, R.style.BottomSheetStyle);
    me.ash.resonance.ResonanceApp.hideSystemBars(sheet.getWindow());
    LayoutInflater inflater = LayoutInflater.from(sheet.getContext());
    View root = inflater.inflate(R.layout.bottom_sheet_song_actions, null);
    sheet.setContentView(root);
    SheetInsets.apply(sheet, root);

    bindHeader(root, song);

    LinearLayout quickActions = root.findViewById(R.id.quickActions);
    LinearLayout listActions = root.findViewById(R.id.listActions);

    // ── Quick actions (same on every screen) ──────────────────────────────
    addTile(sheet, inflater, quickActions, R.drawable.ic_next, "Play next",
        () -> handler.onPlayNext(song));
    addTile(sheet, inflater, quickActions, R.drawable.queue_music_24px, "Add to queue",
        () -> handler.onAddToQueue(song));
    addTile(sheet, inflater, quickActions, R.drawable.ic_playlist_add, "Add to playlist",
        () -> handler.onAddToPlaylist(song));
    addTile(sheet, inflater, quickActions, R.drawable.ic_share, "Share",
        () -> handler.onShare(song));

    // ── Remaining actions ─────────────────────────────────────────────────
    // Artist/Album navigation only works for local library songs.
    // Streamed songs (ytmusic://) don't have backing data entities for this yet.
    // Note: If streamed metadata is enriched later, this should be replaced
    // with a real capability check.
    boolean isStreamed = song.localConfiguration != null
        && "ytmusic".equals(song.localConfiguration.uri.getScheme());

    if (!isStreamed) {
      addRow(sheet, inflater, listActions, R.drawable.ic_person, "Go to artist", false,
          () -> handler.onGoToArtist(song));
      addRow(sheet, inflater, listActions, R.drawable.ic_library_music, "Go to album", false,
          () -> handler.onGoToAlbum(song));
    }

    switch (context.type) {
      case PLAYLIST:
        addRow(sheet, inflater, listActions, R.drawable.ic_close, "Remove from playlist", true,
            () -> handler.onRemoveFromPlaylist(song, context.playlistId));
        break;
      case QUEUE:
        addRow(sheet, inflater, listActions, R.drawable.ic_close, "Remove from queue", true,
            () -> handler.onRemoveFromQueue(song, context.queueIndex));
        break;
      case DOWNLOADED:
        addRow(sheet, inflater, listActions, R.drawable.ic_delete, "Remove download", true,
            () -> handler.onRemoveDownload(song));
        break;
      default:
        break;
    }

    // Nothing below the tiles (e.g. a streamed song in the library): hide the divider
    if (listActions.getChildCount() == 0) {
      root.findViewById(R.id.actionsDivider).setVisibility(View.GONE);
    }

    // Open fully expanded instead of peeking at half height
    sheet.setOnShowListener(d -> {
      View bottomSheet = sheet.findViewById(com.google.android.material.R.id.design_bottom_sheet);
      if (bottomSheet != null) {
        BottomSheetBehavior.from(bottomSheet).setState(BottomSheetBehavior.STATE_EXPANDED);
      }
    });
    sheet.show();
  }

  private static void bindHeader(View root, MediaItem song) {
    TextView title = root.findViewById(R.id.tvSongTitle);
    TextView artist = root.findViewById(R.id.tvSongArtist);
    ImageView art = root.findViewById(R.id.ivSongArt);

    title.setText(song.mediaMetadata.title != null ? song.mediaMetadata.title : "Unknown");
    artist.setText(song.mediaMetadata.artist != null ? song.mediaMetadata.artist : "Unknown");

    Glide.with(art)
        .load(song.mediaMetadata.artworkUri != null ? song.mediaMetadata.artworkUri : song)
        .apply(ART_OPTIONS)
        .into(art);
  }

  // ── Helpers ───────────────────────────────────────────────────────────────

  private static void addTile(BottomSheetDialog sheet, LayoutInflater inflater, LinearLayout parent,
                              int iconRes, String label, Runnable action) {
    View tile = inflater.inflate(R.layout.item_song_action_tile, parent, false);
    ((ImageView) tile.findViewById(R.id.ivActionIcon)).setImageResource(iconRes);
    ((TextView) tile.findViewById(R.id.tvActionLabel)).setText(label);
    tile.setOnClickListener(v -> {
      // Dismiss first so any follow-up dialog (e.g. playlist picker) isn't stacked on the sheet
      sheet.dismiss();
      action.run();
    });
    parent.addView(tile);
  }

  private static void addRow(BottomSheetDialog sheet, LayoutInflater inflater, LinearLayout parent,
                             int iconRes, String label, boolean destructive, Runnable action) {
    View row = inflater.inflate(R.layout.item_song_action_row, parent, false);
    ImageView icon = row.findViewById(R.id.ivActionIcon);
    TextView text = row.findViewById(R.id.tvActionLabel);
    icon.setImageResource(iconRes);
    text.setText(label);
    if (destructive) {
      int red = ContextCompat.getColor(row.getContext(), R.color.accent_red);
      icon.setImageTintList(ColorStateList.valueOf(red));
      text.setTextColor(red);
    }
    row.setOnClickListener(v -> {
      sheet.dismiss();
      action.run();
    });
    parent.addView(row);
  }

  public interface ActionHandler {
    void onPlayNext(MediaItem song);

    void onAddToQueue(MediaItem song);

    void onAddToPlaylist(MediaItem song);

    void onGoToArtist(MediaItem song);

    void onGoToAlbum(MediaItem song);

    void onShare(MediaItem song);

    void onRemoveFromPlaylist(MediaItem song, String playlistId);

    void onRemoveFromQueue(MediaItem song, int index);

    void onRemoveDownload(MediaItem song);
  }
}