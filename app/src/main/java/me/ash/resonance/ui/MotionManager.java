package me.ash.resonance.ui;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageButton;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.fragment.app.FragmentManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import me.ash.resonance.NowPlayingActivity;
import me.ash.resonance.R;

/**
 * App-wide motion: page transitions, list entrances and press feedback.
 * Registered once from the Application; screens don't need to opt in.
 */
public final class MotionManager implements Application.ActivityLifecycleCallbacks {

  /** Marker for activities that set their own open/close transition (e.g. vertical sheets). */
  public interface OwnsTransition {}

  public static void init(Application app) {
    app.registerActivityLifecycleCallbacks(new MotionManager());
  }

  @Override
  public void onActivityPostCreated(@NonNull Activity activity, @Nullable Bundle state) {
    // Now Playing owns its transition (a vertical sheet).
    if (!(activity instanceof NowPlayingActivity) && !(activity instanceof OwnsTransition)) {
      activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN,
          R.anim.page_enter, R.anim.page_exit);
      activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE,
          R.anim.page_pop_enter, R.anim.page_pop_exit);
    }

    View content = activity.findViewById(android.R.id.content);
    if (content != null) decorate(content);

    if (activity instanceof FragmentActivity) {
      ((FragmentActivity) activity).getSupportFragmentManager().registerFragmentLifecycleCallbacks(
          new FragmentManager.FragmentLifecycleCallbacks() {
            @Override
            public void onFragmentViewCreated(@NonNull FragmentManager fm, @NonNull Fragment f,
                                              @NonNull View v, @Nullable Bundle b) {
              decorate(v);
            }
          }, true);
    }
  }

  /** Walks a view tree once, adding press feedback to buttons and an entrance to tall lists. */
  private static void decorate(View v) {
    if (v instanceof RecyclerView) {
      if (!(v.getParent() instanceof ViewPager2)) Motion.listEntrance((RecyclerView) v);
      return;
    }
    if (v instanceof ImageButton || v instanceof Button) {
      Motion.pressFeedback(v);
      return;
    }
    if (v instanceof ViewGroup) {
      ViewGroup g = (ViewGroup) v;
      for (int i = 0; i < g.getChildCount(); i++) decorate(g.getChildAt(i));
    }
  }

  @Override public void onActivityCreated(@NonNull Activity a, @Nullable Bundle s) {}
  @Override public void onActivityStarted(@NonNull Activity a) {}
  @Override public void onActivityResumed(@NonNull Activity a) {}
  @Override public void onActivityPaused(@NonNull Activity a) {}
  @Override public void onActivityStopped(@NonNull Activity a) {}
  @Override public void onActivitySaveInstanceState(@NonNull Activity a, @NonNull Bundle s) {}
  @Override public void onActivityDestroyed(@NonNull Activity a) {}
}
