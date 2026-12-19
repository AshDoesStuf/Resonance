package me.ash.resonance.ui;

import android.animation.TimeInterpolator;
import android.content.Context;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

import androidx.annotation.Nullable;
import androidx.coordinatorlayout.widget.CoordinatorLayout;

/**
 * A screen-sized layout that follows a downward drag and dismisses past a threshold or fling.
 * Touches that start on an "ignored" view (e.g. a seek bar) are never hijacked.
 */
public class DragDismissLayout extends CoordinatorLayout {

  private static final float DISMISS_FRACTION = 0.25f;
  private static final float DISMISS_VELOCITY = 1400f; // px/s

  private final int touchSlop;
  private final Rect hit = new Rect();
  private final int[] loc = new int[2];
  private final View[] ignored = new View[4];
  private int ignoredCount = 0;

  private float downX, downY;
  private boolean dragging;
  private boolean downOnIgnored;
  @Nullable private VelocityTracker velocity;
  @Nullable private Runnable onDismiss;

  public DragDismissLayout(Context context) {
    this(context, null);
  }

  public DragDismissLayout(Context context, AttributeSet attrs) {
    super(context, attrs);
    touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
  }

  public void setOnDismiss(@Nullable Runnable onDismiss) {
    this.onDismiss = onDismiss;
  }

  public void addIgnoredView(View v) {
    if (ignoredCount < ignored.length) ignored[ignoredCount++] = v;
  }

  private boolean isOnIgnored(float rawX, float rawY) {
    for (int i = 0; i < ignoredCount; i++) {
      View v = ignored[i];
      v.getLocationOnScreen(loc);
      hit.set(loc[0], loc[1], loc[0] + v.getWidth(), loc[1] + v.getHeight());
      // Generous vertical padding so a thumb near the bar doesn't start a dismiss.
      hit.inset(0, -(int) (16 * getResources().getDisplayMetrics().density));
      if (hit.contains((int) rawX, (int) rawY)) return true;
    }
    return false;
  }

  @Override
  public boolean onInterceptTouchEvent(MotionEvent ev) {
    switch (ev.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        downX = ev.getRawX();
        downY = ev.getRawY();
        dragging = false;
        downOnIgnored = isOnIgnored(downX, downY);
        resetVelocity();
        velocity.addMovement(ev);
        break;
      case MotionEvent.ACTION_MOVE:
        if (velocity != null) velocity.addMovement(ev);
        if (!dragging && !downOnIgnored) {
          float dy = ev.getRawY() - downY;
          float dx = Math.abs(ev.getRawX() - downX);
          if (dy > touchSlop && dy > dx * 1.5f) {
            dragging = true;
            getParent().requestDisallowInterceptTouchEvent(true);
          }
        }
        return dragging;
      case MotionEvent.ACTION_CANCEL:
      case MotionEvent.ACTION_UP:
        recycleVelocity();
        break;
    }
    return dragging;
  }

  @Override
  public boolean onTouchEvent(MotionEvent ev) {
    if (!dragging) return super.onTouchEvent(ev);
    if (velocity != null) velocity.addMovement(ev);

    switch (ev.getActionMasked()) {
      case MotionEvent.ACTION_MOVE: {
        float dy = Math.max(0f, ev.getRawY() - downY);
        // A little resistance so it feels attached to the finger, not glued.
        setTranslationY(dy * 0.92f);
        return true;
      }
      case MotionEvent.ACTION_UP:
      case MotionEvent.ACTION_CANCEL: {
        float vy = 0f;
        if (velocity != null) {
          velocity.computeCurrentVelocity(1000);
          vy = velocity.getYVelocity();
        }
        recycleVelocity();
        dragging = false;

        boolean dismiss = ev.getActionMasked() == MotionEvent.ACTION_UP
            && (getTranslationY() > getHeight() * DISMISS_FRACTION || vy > DISMISS_VELOCITY);
        if (dismiss) {
          animate().translationY(getHeight())
              .setDuration(Math.max(140, (long) (220 * (1f - getTranslationY() / getHeight()) + 120)))
              .setInterpolator((TimeInterpolator) new DecelerateInterpolator(1.4f))
              .withEndAction(() -> {
                if (onDismiss != null) onDismiss.run();
              })
              .start();
        } else {
          animate().translationY(0f)
              .setDuration(300)
              .setInterpolator(new OvershootInterpolator(0.8f))
              .start();
        }
        return true;
      }
    }
    return true;
  }

  private void resetVelocity() {
    recycleVelocity();
    velocity = VelocityTracker.obtain();
  }

  private void recycleVelocity() {
    if (velocity != null) {
      velocity.recycle();
      velocity = null;
    }
  }
}
