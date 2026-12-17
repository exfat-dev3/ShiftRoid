package jp.kurowa.shiftroid;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.animation.LayoutTransition;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * アプリ内カスタムトースト（SynDroid方式）。
 * 画面上部中央からスライドダウンして表示され、数秒で自動消去する。
 * 連続表示時は縦にスタックし、各トーストが個別タイマーで消えて
 * 下のものが詰まる。タップでも消せる。
 * Android標準Toastは使わない（配色をアイコンの濃紺＋黄色に統一するため）。
 */
public class AppToast {
    private static final int MAX_STACK = 5;
    private static final Handler handler = new Handler(Looper.getMainLooper());

    private static class Holder {
        LinearLayout container;
        final List<Runnable> timers = new ArrayList<Runnable>();
    }

    public static void show(final Activity activity, final String msg) {
        show(activity, msg, false);
    }
    public static void showLong(final Activity activity, final String msg) {
        show(activity, msg, true);
    }

    public static void show(final Activity activity, final String msg,
                            final boolean longDuration) {
        if (activity == null || msg == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            activity.runOnUiThread(new Runnable() {
                public void run() { show(activity, msg, longDuration); }
            });
            return;
        }
        // 終了済みActivityには表示しない（クラッシュ防止）
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (activity.getWindow() == null
                || activity.getWindow().getDecorView() == null) return;
        final float density = activity.getResources().getDisplayMetrics().density;
        final Holder holder = holder(activity, density);

        // スタック上限を超えたら一番古いものを即消す
        while (holder.container.getChildCount() >= MAX_STACK) {
            View oldest = holder.container.getChildAt(0);
            holder.container.removeView(oldest);
        }

        LinearLayout toast = new LinearLayout(activity);
        toast.setOrientation(LinearLayout.HORIZONTAL);
        toast.setGravity(Gravity.CENTER_VERTICAL);
        int padH = dp(density, 16), padV = dp(density, 10);
        toast.setPadding(padH, padV, padH, padV);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xE616384F); // アイコン濃紺のパネル色（半透明）
        bg.setCornerRadius(dp(density, 24));
        bg.setStroke(dp(density, 1), 0xFFFFCC33); // アイコンの黄色
        toast.setBackground(bg);
        toast.setElevation(dp(density, 6));

        int iconId = activity.getResources().getIdentifier(
            "ic_logo", "drawable", activity.getPackageName());
        if (iconId != 0) {
            ImageView icon = new ImageView(activity);
            icon.setImageResource(iconId);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(
                dp(density, 24), dp(density, 24));
            ip.rightMargin = dp(density, 10);
            toast.addView(icon, ip);
        }
        TextView text = new TextView(activity);
        text.setText(msg);
        text.setTextColor(Color.WHITE);
        text.setTextSize(14);
        text.setMaxWidth(dp(density, 320));
        toast.addView(text, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.bottomMargin = dp(density, 8);
        holder.container.addView(toast, lp);

        // 上からスライドダウン＋フェードイン
        toast.setTranslationY(-dp(density, 80));
        toast.setAlpha(0f);
        toast.animate().translationY(0).alpha(1f).setDuration(260)
            .setInterpolator(new DecelerateInterpolator()).start();

        final Runnable dismiss = new Runnable() {
            public void run() { dismiss(holder, toast, density); }
        };
        holder.timers.add(dismiss);
        handler.postDelayed(dismiss, longDuration ? 4500 : 2500);
        // タップで早めに消す
        toast.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                handler.removeCallbacks(dismiss);
                dismiss(holder, toast, density);
            }
        });
    }

    private static void dismiss(final Holder holder, final View toast,
                                final float density) {
        if (toast.getParent() == null) return;
        if (Boolean.TRUE.equals(toast.getTag())) return; // 二重消去防止
        toast.setTag(Boolean.TRUE);
        toast.animate().translationY(-dp(density, 40)).alpha(0f)
            .setDuration(280).setInterpolator(new DecelerateInterpolator())
            .withEndAction(new Runnable() {
                public void run() {
                    holder.container.removeView(toast);
                    if (holder.container.getChildCount() == 0
                            && holder.container.getParent() != null)
                        ((ViewGroup) holder.container.getParent())
                            .removeView(holder.container);
                }
            }).start();
    }

    private static Holder holder(final Activity activity, float density) {
        ViewGroup decor = (ViewGroup) activity.getWindow().getDecorView();
        for (int i = 0; i < decor.getChildCount(); i++) {
            Object tag = decor.getChildAt(i).getTag();
            if (tag instanceof Holder) return (Holder) tag;
        }
        final Holder holder = new Holder();
        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        // 消えたトーストの下のものがなめらかに詰まる
        container.setLayoutTransition(new LayoutTransition());
        holder.container = container;
        container.setTag(holder);
        // Activity終了（デタッチ）時にタイマーを全解除してリークを防ぐ
        container.addOnAttachStateChangeListener(
            new View.OnAttachStateChangeListener() {
                public void onViewAttachedToWindow(View v) {}
                public void onViewDetachedFromWindow(View v) {
                    for (Runnable r : holder.timers)
                        handler.removeCallbacks(r);
                    holder.timers.clear();
                }
            });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        // メニューバー（アイコン）の下に出して、アイコン連打を邪魔しない
        lp.topMargin = dp(density, 52);
        lp.leftMargin = dp(density, 16);
        lp.rightMargin = dp(density, 16);
        decor.addView(container, lp);
        return holder;
    }

    private static int dp(float density, int v) {
        return (int) (v * density + 0.5f);
    }
}
