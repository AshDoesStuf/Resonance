package me.ash.resonance.ui;

import android.annotation.SuppressLint;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.animation.AnimationUtils;
import android.view.animation.LayoutAnimationController;
import android.view.animation.PathInterpolator;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import me.ash.resonance.R;

/** Small, reusable motion helpers. Nothing here holds state beyond the views it touches. */
public final class Motion {
  private Motion() {}

  /** cubic-bezier(0.05, 0.7, 0.1, 1) */
  public static final PathInterpolator DECELERATE = new PathInterpolator(0.05f, 0.7f, 0.1f, 1f);

  // ── Press feedback ────────────────────────────────────────────────────────

  /** Shrinks the view slightly while it is held. Doesn't consume touches, so clicks still work. */
  @SuppressLint("ClickableViewAccessibility")
  public static void pressFeedback(@NonNull View v) {
    v.setOnTouchListener((view, e) -> {
      switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
          view.animate().scaleX(0.9f).scaleY(0.9f).setDuration(90).start();
          break;
        case MotionEvent.ACTION_UP:
        case MotionEvent.ACTION_CANCEL:
          view.animate().scaleX(1f).scaleY(1f).setDuration(220)
              .setInterpolator(new android.view.animation.OvershootInterpolator(2.2f)).start();
          break;
      }
      return false;
    });
  }

  // ── Entrances ─────────────────────────────────────────────────────────────

  /** Fades a view in while it rises a few dp. */
  public static void riseIn(@NonNull View v, long delayMs) {
    float dy = 18 * v.getResources().getDisplayMetrics().density;
    v.setAlpha(0f);
    v.setTranslationY(dy);
    v.animate().alpha(1f).translationY(0f)
        .setStartDelay(delayMs).setDuration(420).setInterpolator(DECELERATE).start();
  }

  /** Slide a hidden view up from the bottom edge and show it. */
  public static void slideUpShow(@NonNull View v) {
    if (v.getVisibility() == View.VISIBLE) return;
    v.setAlpha(0f);
    v.setTranslationY(Math.max(v.getHeight(), 120 * v.getResources().getDisplayMetrics().density) * 0.6f);
    v.setVisibility(View.VISIBLE);
    v.animate().alpha(1f).translationY(0f).setDuration(380).setInterpolator(DECELERATE).start();
  }

  /** Small scale "pop", e.g. when a play/pause icon swaps. */
  public static void pop(@NonNull View v) {
    v.setScaleX(0.75f);
    v.setScaleY(0.75f);
    v.animate().scaleX(1f).scaleY(1f).setDuration(260)
        .setInterpolator(new android.view.animation.OvershootInterpolator(2.4f)).start();
  }

  /** Quick dip-and-return fade for text that just changed. */
  public static void refreshFade(@NonNull View v) {
    v.setAlpha(0f);
    v.animate().alpha(1f).setDuration(260).start();
  }

  // ── Lists ─────────────────────────────────────────────────────────────────

  /**
   * Animates the first batch of items of a tall RecyclerView in (stagger). Runs once, on the
   * first frame that has children, so late-loading data is still animated.
   */
  public static void listEntrance(@NonNull RecyclerView rv) {
    final LayoutAnimationController controller =
        AnimationUtils.loadLayoutAnimation(rv.getContext(), R.anim.layout_fall_in);
    final int minHeight = (int) (160 * rv.getResources().getDisplayMetrics().density);

    rv.setLayoutAnimation(controller);
    ViewTreeObserver.OnPreDrawListener listener = new ViewTreeObserver.OnPreDrawListener() {
      @Override
      public boolean onPreDraw() {
        if (rv.getChildCount() == 0) {
          rv.scheduleLayoutAnimation(); // keep it armed until there is something to animate
          return true;
        }
        ViewTreeObserver vto = rv.getViewTreeObserver();
        if (vto.isAlive()) vto.removeOnPreDrawListener(this);
        if (rv.getHeight() < minHeight) rv.setLayoutAnimation(null); // e.g. a tab strip
        return true;
      }
    };
    rv.getViewTreeObserver().addOnPreDrawListener(listener);
  }
}
