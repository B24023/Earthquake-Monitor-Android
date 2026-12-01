package jp.earthquakemonitor.app;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

final class TsunamiAlertView extends ScrollView {
    private final LinearLayout content;

    TsunamiAlertView(Context context, String region, TsunamiBulletins.Alert alert, boolean stale, boolean demo,
                     Runnable close, Runnable source) {
        super(context);
        setFillViewport(true);
        setBackgroundColor(0xff151217);
        content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(20), dp(20), dp(24));
        addView(content, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        int color = color(alert.level);
        int ink = ink(alert.level);
        TextView header = text(demo ? "表示テスト・実際の発表ではありません" : "登録地域の津波情報", 15, 0xfff5e9ed, true);
        add(content, header, 0);

        LinearLayout hero = new LinearLayout(context);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setPadding(dp(16), dp(14), dp(16), dp(16));
        hero.setBackground(background(color));
        add(content, hero, 12);
        add(hero, text(alert.level.label, 24, ink, true), 0);
        TextView headline = text(alert.level.headline, 56, ink, true);
        headline.setMaxLines(2);
        headline.setAutoSizeTextTypeUniformWithConfiguration(22, 56, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        headline.setMinHeight(dp(72));
        headline.setGravity(Gravity.CENTER_VERTICAL);
        if (android.os.Build.VERSION.SDK_INT >= 28) headline.setAccessibilityHeading(true);
        add(hero, headline, 1);

        add(content, text(region, 26, Color.WHITE, true), 16);
        add(content, text(alert.level.action, 22, Color.WHITE, true), 10);
        add(content, text(alert.level.followup, 16, 0xffefe3ea, false), 8);

        if (!alert.height.isEmpty() || !alert.firstWave.isEmpty()) {
            LinearLayout metrics = new LinearLayout(context);
            metrics.setOrientation(LinearLayout.VERTICAL);
            metrics.setBackground(background(0xff302830));
            metrics.setPadding(dp(14), dp(10), dp(14), dp(12));
            add(content, metrics, 18);
            if (!alert.height.isEmpty()) addMetric(metrics, "予想される高さ", alert.height, 0);
            if (!alert.firstWave.isEmpty()) addMetric(metrics, "第1波の到達予想", alert.firstWave,
                    alert.height.isEmpty() ? 0 : 10);
        }
        if (!demo) {
            add(content, text("気象庁発表 " + TsunamiBulletins.formatTime(alert.issuedAt), 14, 0xffd9cbd4, false), 18);
            if (stale) {
                add(content, text("最新情報を確認できません。前回取得した発表を表示しています。",
                        15, 0xffffd16c, true), 6);
            }
            addAction("気象庁の津波情報を開く", Color.WHITE, 0xff463541, source);
        }
        addAction(demo ? "表示テストを終了" : "警告を閉じる", Color.WHITE, 0xff302830, close);
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            setAccessibilityPaneTitle(demo ? "津波警報の表示テスト" : alert.level.label + " " + region);
        }
    }

    static int color(TsunamiBulletins.Level level) {
        switch (level) {
            case ADVISORY: return 0xffffd55c;
            case MAJOR: return 0xff81186c;
            default: return 0xffbf202b;
        }
    }

    static int ink(TsunamiBulletins.Level level) {
        return level == TsunamiBulletins.Level.ADVISORY ? 0xff241600 : Color.WHITE;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(getContext());
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private void addMetric(LinearLayout panel, String title, String value, int margin) {
        add(panel, text(title, 13, 0xffe6d7df, false), margin);
        add(panel, text(value, 24, Color.WHITE, true), 1);
    }

    private void addAction(String label, int foreground, int background, Runnable action) {
        android.widget.Button button = new android.widget.Button(getContext());
        button.setAllCaps(false);
        button.setText(label);
        button.setTextColor(foreground);
        button.setTextSize(16);
        button.setMinHeight(dp(48));
        button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(background));
        button.setOnClickListener(view -> action.run());
        add(content, button, 10);
    }

    private void add(LinearLayout parent, View child, int margin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(margin);
        parent.addView(child, params);
    }

    private GradientDrawable background(int color) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(8));
        return background;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
