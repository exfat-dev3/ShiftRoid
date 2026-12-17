package jp.kurowa.shiftroid;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.SubMenu;
import android.widget.PopupMenu;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final int REQ_OPEN_AUDIO = 1;
    private static final int REQ_OPEN_PROJECT = 2;
    private static final int REQ_CREATE_WAV = 3;
    private static final int REQ_CREATE_PROJECT = 4;
    private static final int REQ_RECORD_PERM = 5;

    // Shiftroidアイコンの配色（res/values/colors.xml・ic_launcher_foreground.xml）
    private static final int NAVY = 0xFF0E2A3F;      // アイコン背景の濃紺
    private static final int PANEL = 0xFF16384F;     // 濃紺のパネル
    private static final int PANEL2 = 0xFF122F45;
    private static final int BTN_BG = 0xFF1D4258;
    private static final int YELLOW = 0xFFFFCC33;    // アイコンのピッチカーブ
    private static final int SKY = 0xFF7FD4E8;       // アイコンの波形
    private static final int ORANGE = 0xFFFF8C42;    // 小さなアクセント
    private static final int TEXT = 0xFFF0F6FA;
    private static final int SUB = 0xFFA9C6D8;

    private PitchView pitchView;
    private TextView statusView;
    private Button playButton, recordButton, snapButton;
    private Button[] toolButtons = new Button[5];
    private TextView timeLabel;
    private Button origButton, convButton;
    private final Handler ui = new Handler(Looper.getMainLooper());

    // 状態
    private float[] samples;
    private int sampleRate = 44100;
    private Analysis analysis;
    private Params params = new Params();
    private String projectName = "無題";
    private float[] rendered;
    private boolean renderDirty = true;
    // 未保存編集の判定（自動保存・WAV書き出しでは解消しない。プロジェクト保存で解消）
    private final DirtyTracker dirtyTracker = new DirtyTracker();
    private boolean playConverted = true;
    private final ArrayDeque<EditState> undoStack = new ArrayDeque<EditState>();
    private final ArrayDeque<EditState> redoStack = new ArrayDeque<EditState>();
    private boolean devMode = false;
    private boolean debugOverlayPref = false;
    private int titleTaps = 0;
    private long lastTitleTapMs = 0;
    private ImageView logoIcon;
    private long lastRenderMs = -1;
    private long lastAnalysisMs = -1;
    private SharedPreferences prefs;

    // 自動保存（リサイズ・再生成・プロセス終了対策）
    private int loadGeneration = 0;        // 明示操作が復元より優先されるよう世代管理
    private long autosaveVersion = 0;      // 古い自動保存の書き込みが新しい状態を上書きしないよう管理
    private boolean autosavePending = false;
    private long lastAutosaveMs = 0;
    private long autosaveBytes = 0;
    private final Runnable autosaveRunnable = new Runnable() {
        public void run() { writeAutosaveAsync(); }
    };

    // 再生
    private volatile boolean playing = false;
    private volatile int playedFrames = 0;
    private double seekTime = 0;          // 再生位置（入力音声の時刻・秒）
    private volatile double currentPlayTime = 0;
    private AudioTrack track;
    private Thread playThread;

    // 録音
    private volatile boolean recording = false;
    private Thread recordThread;
    private final ArrayList<short[]> recordChunks = new ArrayList<short[]>();

    private float[] pendingExport;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = getSharedPreferences("shiftroid", MODE_PRIVATE);
        devMode = prefs.getBoolean("devMode", false);
        debugOverlayPref = prefs.getBoolean("debugOverlay", false);
        buildUi();
        applyDebugOverlay();
        // 前回の編集状態（自動保存）があれば復元、無ければ空の状態で開く。
        // configChangesでリサイズ再生成自体は防いでいるが、再生成・
        // プロセス終了が起きてもここで編集が戻る。
        restoreAutosaveOrEmpty();
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // リサイズ/回転では再生成されずここに来る。表示状態はそのまま維持。
        if (pitchView != null) pitchView.invalidate();
    }

    @Override protected void onPause() {
        super.onPause();
        // 保留中の自動保存があれば即書き出す（プロセス終了対策）
        if (autosavePending) {
            ui.removeCallbacks(autosaveRunnable);
            writeAutosaveSync();
        }
    }

    // ---------- UI構築 ----------
    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private GradientDrawable roundBg(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private Button btn(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(TEXT);
        b.setTextSize(14);
        b.setAllCaps(false);
        b.setBackground(roundBg(BTN_BG, 14));
        b.setPadding(dp(12), dp(4), dp(12), dp(4));
        b.setMinHeight(dp(36));
        b.setMinimumHeight(dp(36));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(3), dp(3), dp(3), dp(3));
        b.setLayoutParams(lp);
        b.setOnClickListener(l);
        return b;
    }

    private void highlight(Button b, boolean on) {
        b.setBackground(roundBg(on ? YELLOW : BTN_BG, 14));
        b.setTextColor(on ? NAVY : TEXT);
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private TextView menuLabel(String name, final int index) {
        TextView v = new TextView(this);
        v.setText(name);
        v.setTextColor(Color.WHITE);
        v.setTextSize(15);
        v.setPadding(dp(10), dp(10), dp(10), dp(10));
        v.setOnClickListener(new View.OnClickListener() {
            public void onClick(View anchor) { showMenu(index, anchor); }
        });
        return v;
    }

    private void showMenu(int index, View anchor) {
        PopupMenu popup = new PopupMenu(this, anchor);
        Menu m = popup.getMenu();
        if (index == 0) {          // ファイル
            m.add(0, 1, 0, "音声を開く");
            m.add(0, 2, 1, recording ? "録音停止" : "録音");
            m.add(0, 4, 2, "プロジェクト保存");
            m.add(0, 5, 3, "プロジェクト読込");
            m.add(0, 6, 4, "WAV書き出し");
        } else if (index == 1) {   // 編集
            MenuItem undoItem = m.add(0, 10, 0, "元に戻す");
            undoItem.setEnabled(!undoStack.isEmpty());
            MenuItem redoItem = m.add(0, 11, 1, "やり直す");
            redoItem.setEnabled(!redoStack.isEmpty());
            m.add(0, 12, 2, "全部リセット");
            MenuItem snapItem = m.add(0, 13, 3, "音程スナップ");
            snapItem.setCheckable(true);
            snapItem.setChecked(pitchView.snap);
        } else if (index == 2) {   // ツール
            String[] names = {"ピッチペン", "直線", "ポイント", "リセット筆", "スクロール"};
            int[] toolIds = {PitchView.TOOL_PEN, PitchView.TOOL_LINE,
                PitchView.TOOL_POINT, PitchView.TOOL_ERASE, PitchView.TOOL_SCROLL};
            for (int i = 0; i < names.length; i++) {
                MenuItem it = m.add(0, 20 + i, i, names[i]);
                it.setCheckable(true);
                it.setChecked(pitchView.tool == toolIds[i]);
            }
            MenuItem snapItem = m.add(0, 13, 5, "音程スナップ");
            snapItem.setCheckable(true);
            snapItem.setChecked(pitchView.snap);
        } else if (index == 3) {   // ヘルプ
            m.add(0, 30, 0, "使い方");
            m.add(0, 31, 1, "バージョン情報");
        } else {                   // 設定
            m.add(0, 40, 0, "表示範囲を合わせる");
            MenuItem snapItem = m.add(0, 13, 1, "音程スナップ");
            snapItem.setCheckable(true);
            snapItem.setChecked(pitchView.snap);
            m.add(0, 41, 2, "パラメータをリセット");
            if (devMode) {
                SubMenu dev = m.addSubMenu(0, 49, 3, "開発者");
                dev.add(0, 50, 0, "デバッグ情報");
                dev.add(0, 51, 1, "エンジンテスト");
                MenuItem ov = dev.add(0, 52, 2, "ピッチ検出デバッグ表示");
                ov.setCheckable(true);
                ov.setChecked(debugOverlayPref);
                dev.add(0, 53, 3, "自動保存/履歴をクリア");
            }
        }
        popup.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            public boolean onMenuItemClick(MenuItem item) {
                switch (item.getItemId()) {
                    case 1: openAudio(); return true;
                    case 2: toggleRecord(); return true;
                    case 4: createDoc(REQ_CREATE_PROJECT, projectName + ".shd"); return true;
                    case 5: openDoc(REQ_OPEN_PROJECT); return true;
                    case 6: exportWav(); return true;
                    case 10: undo(); return true;
                    case 11: redo(); return true;
                    case 12: resetAllCurve(); return true;
                    case 13: setSnap(!pitchView.snap); return true;
                    case 20: setTool(PitchView.TOOL_PEN, true); return true;
                    case 21: setTool(PitchView.TOOL_LINE, true); return true;
                    case 22: setTool(PitchView.TOOL_POINT, true); return true;
                    case 23: setTool(PitchView.TOOL_ERASE, true); return true;
                    case 24: setTool(PitchView.TOOL_SCROLL, true); return true;
                    case 30: showHelp(); return true;
                    case 31: showVersion(); return true;
                    case 40: pitchView.fitToData(); pitchView.invalidate(); return true;
                    case 41: resetParams(); return true;
                    case 50: showDebugInfo(); return true;
                    case 51: runEngineTest(); return true;
                    case 52: setDebugOverlay(!debugOverlayPref); return true;
                    case 53: clearAutosaveAndHistory(); return true;
                }
                return false;
            }
        });
        popup.show();
    }

    private void resetAllCurve() {
        if (analysis == null) return;
        pushUndo();
        analysis.resetEdited();
        analysis.points.clear();
        markUnsaved();
        pitchView.invalidate();
    }

    private void setSnap(boolean on) {
        pitchView.snap = on;
        scheduleAutosave();
        snapButton.setText(on ? "スナップ ON" : "スナップ OFF");
        highlight(snapButton, on);
    }

    private void resetParams() {
        params = new Params();
        pitchView.params = params;
        syncSlidersFromParams();
        markUnsaved();
        pitchView.invalidate();
    }

    private void showHelp() {
        new AlertDialog.Builder(this)
            .setTitle("使い方")
            .setMessage("音声ファイルを開くか録音すると、自動でピッチ抽出されてカーブが表示されます。\n\n"
                + "グレーの線が元のピッチ、黄色の線が変換後の実効ピッチです。全体ピッチのスライダーを動かすと黄色の線も一緒に動きます。\n\n"
                + "・ピッチペン: なぞった位置の音程に描き換えます\n"
                + "・直線: 始点から終点へドラッグして直線に置き換えます\n"
                + "・ポイント: タップでピッチポイントを追加、ドラッグで移動、長押しで削除。点を選択すると水色のハンドルが出て、引くと曲線を曲げられます。点をダブルタップするとスムーズ（ハンドルあり）⇔コーナー（直線でつながる）を切り替えられます\n"
                + "・リセット筆: なぞった範囲を元のピッチに戻します（範囲内のポイントも消えます）\n"
                + "・スクロール: 表示位置を移動します\n・ピンチ: 2本指を横に開くと時間軸、縦に開くと音程軸をズーム（中心固定）。2本指のまま動かすとパンできます。マウスホイールでもズームできます（Shiftで音程軸、Ctrlで両軸）\n"
                + "・ルーラーをタップ／ドラッグで再生位置を移動できます\n\n"
                + "音程スナップは直線の始点・終点とポイントに効きます（ペンは自由に描けます）。フォルマントはピッチと独立に声質を変えられます。変換後はWAV書き出しやプロジェクト保存（.shd）ができます。\n\n"
                + "編集内容は自動保存され、画面サイズを変えたりアプリを開き直したりしても復元されます。"
                + "プロジェクト保存していない編集がある状態で新しい音声・プロジェクトを読み込んだり録音を始めたりすると、破棄の確認が出ます。")
            .setPositiveButton("OK", null)
            .show();
    }

    private void showVersion() {
        new AlertDialog.Builder(this)
            .setTitle("Shiftroid")
            .setMessage("Shiftroid v1.0\nVocalShifter風ピッチ・フォルマント編集アプリ")
            .setPositiveButton("OK", null)
            .show();
    }

    /** アイコン7回タップで開発者モード切替（隠し機能。3秒空いたら数え直し） */
    private void onLogoTap() {
        long now = System.currentTimeMillis();
        if (now - lastTitleTapMs > 3000) titleTaps = 0;
        lastTitleTapMs = now;
        if (++titleTaps >= 7) {
            titleTaps = 0;
            devMode = !devMode;
            prefs.edit().putBoolean("devMode", devMode).apply();
            applyDebugOverlay();
            updateLogoDevFrame();
            toast(devMode ? "開発者モード ON（設定メニューに「開発者」）"
                          : "開発者モード OFF");
            updateStatus();
        } else if (titleTaps >= 3) {
            toast("開発者モードまであと " + (7 - titleTaps) + " 回");
        }
    }

    /** 開発者モードONのときアイコンに黄色い枠を付ける */
    private void updateLogoDevFrame() {
        if (logoIcon == null) return;
        GradientDrawable d = new GradientDrawable();
        d.setColor(0x00000000);
        d.setCornerRadius(dp(12));
        if (devMode) d.setStroke(dp(2), YELLOW);
        logoIcon.setBackground(d);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(NAVY);

        // 1段目: 濃紺メニューバー（構成はSynDroid風、配色はアイコン色）
        LinearLayout menuBar = new LinearLayout(this);
        menuBar.setOrientation(LinearLayout.HORIZONTAL);
        menuBar.setGravity(Gravity.CENTER_VERTICAL);
        menuBar.setBackgroundColor(NAVY);
        // 文字ロゴの代わりにアプリアイコンを表示。7回タップで開発者モード。
        logoIcon = new ImageView(this);
        int logoId = getResources().getIdentifier("ic_logo", "drawable", getPackageName());
        if (logoId != 0) logoIcon.setImageResource(logoId);
        logoIcon.setContentDescription("Shiftroid");
        logoIcon.setClickable(true);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        logoLp.setMargins(dp(8), dp(4), dp(2), dp(4));
        logoIcon.setLayoutParams(logoLp);
        logoIcon.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { onLogoTap(); }
        });
        updateLogoDevFrame();
        menuBar.addView(logoIcon);
        String[] menus = {"ファイル", "編集", "ツール", "ヘルプ", "設定"};
        for (int i = 0; i < menus.length; i++) menuBar.addView(menuLabel(menus[i], i));
        HorizontalScrollView menuScroll = new HorizontalScrollView(this);
        menuScroll.setBackgroundColor(NAVY);
        menuScroll.setHorizontalScrollBarEnabled(false);
        menuScroll.addView(menuBar);
        root.addView(menuScroll);

        // 2段目: トランスポート（黄色の再生ボタン）
        LinearLayout transport = row();
        transport.setBackgroundColor(PANEL2);
        transport.setPadding(dp(6), dp(4), dp(6), dp(4));
        transport.addView(btn("|◀", new View.OnClickListener() {
            public void onClick(View v) { seekTo(0); }
        }));
        playButton = btn("▶ 再生", new View.OnClickListener() {
            public void onClick(View v) { togglePlay(); }
        });
        playButton.setTextColor(NAVY);
        playButton.setTypeface(Typeface.DEFAULT_BOLD);
        playButton.setTextSize(16);
        playButton.setBackground(roundBg(YELLOW, 24));
        playButton.setPadding(dp(20), dp(6), dp(20), dp(6));
        transport.addView(playButton);
        timeLabel = new TextView(this);
        timeLabel.setText("00:00.000");
        timeLabel.setTypeface(Typeface.MONOSPACE);
        timeLabel.setTextSize(16);
        timeLabel.setTextColor(TEXT);
        timeLabel.setPadding(dp(8), 0, dp(8), 0);
        transport.addView(timeLabel);
        origButton = btn("元音", new View.OnClickListener() {
            public void onClick(View v) { setPlayConverted(false); }
        });
        convButton = btn("変換後", new View.OnClickListener() {
            public void onClick(View v) { setPlayConverted(true); }
        });
        transport.addView(origButton);
        transport.addView(convButton);
        recordButton = btn("● 録音", new View.OnClickListener() {
            public void onClick(View v) { toggleRecord(); }
        });
        recordButton.setTextColor(ORANGE);
        transport.addView(recordButton);
        transport.addView(btn("↩", new View.OnClickListener() {
            public void onClick(View v) { undo(); }
        }));
        transport.addView(btn("↪", new View.OnClickListener() {
            public void onClick(View v) { redo(); }
        }));
        HorizontalScrollView transportScroll = new HorizontalScrollView(this);
        transportScroll.setHorizontalScrollBarEnabled(false);
        transportScroll.addView(transport);
        root.addView(transportScroll);
        setPlayConverted(true);

        // 3段目: ツールバー
        LinearLayout toolBar = new LinearLayout(this);
        toolBar.setOrientation(LinearLayout.HORIZONTAL);
        toolBar.setGravity(Gravity.CENTER_VERTICAL);
        toolBar.setBackgroundColor(PANEL);
        toolBar.setPadding(dp(6), dp(2), dp(6), dp(2));
        String[] tools = {"ピッチペン", "直線", "ポイント", "リセット筆", "スクロール"};
        final int[] toolIds = {PitchView.TOOL_PEN, PitchView.TOOL_LINE,
            PitchView.TOOL_POINT, PitchView.TOOL_ERASE, PitchView.TOOL_SCROLL};
        for (int i = 0; i < tools.length; i++) {
            final int tool = toolIds[i];
            toolButtons[i] = btn(tools[i], new View.OnClickListener() {
                public void onClick(View v) { setTool(tool, true); }
            });
            toolBar.addView(toolButtons[i]);
        }
        snapButton = btn("スナップ OFF", new View.OnClickListener() {
            public void onClick(View v) { setSnap(!pitchView.snap); }
        });
        toolBar.addView(snapButton);
        HorizontalScrollView toolScroll = new HorizontalScrollView(this);
        toolScroll.setBackgroundColor(PANEL);
        toolScroll.setHorizontalScrollBarEnabled(false);
        toolScroll.addView(toolBar);
        root.addView(toolScroll);

        pitchView = new PitchView(this);
        pitchView.params = params;
        pitchView.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        pitchView.listener = new PitchView.Listener() {
            public void onStrokeStart() { pushUndo(); }
            public void onStrokeEnd() { markUnsaved(); }
            public void onSeek(double t) { seekTo(t); }
            public void onViewChanged() { scheduleAutosave(); }
            public void onMessage(String msg) { toast(msg); }
        };
        root.addView(pitchView);
        setTool(PitchView.TOOL_PEN, false);

        // パラメータ
        LinearLayout paramHeader = row();
        paramHeader.setBackgroundColor(PANEL);
        paramHeader.setPadding(dp(10), dp(4), dp(6), dp(4));
        TextView paramTitle = new TextView(this);
        paramTitle.setText("パラメータ");
        paramTitle.setTextColor(YELLOW);
        paramTitle.setTextSize(14);
        paramTitle.setTypeface(Typeface.DEFAULT_BOLD);
        paramHeader.addView(paramTitle);
        root.addView(paramHeader);

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(NAVY);
        panel.setPadding(dp(8), dp(4), dp(8), dp(4));
        addSlider(panel, "全体ピッチ", 240, 120, new SliderListener() {
            public String onChange(int v) {
                params.pitchSemi = (v - 120) / 10.0;
                return fmtSemi(params.pitchSemi);
            }
        });
        addSlider(panel, "フォルマント", 240, 120, new SliderListener() {
            public String onChange(int v) {
                params.formantSemi = (v - 120) / 10.0;
                return fmtSemi(params.formantSemi);
            }
        });
        addSlider(panel, "長さ", 150, 50, new SliderListener() {
            public String onChange(int v) {
                params.stretch = 0.5 + v / 100.0;
                return String.format(Locale.US, "%.2f倍", params.stretch);
            }
        });
        addSlider(panel, "ビブラート深さ", 100, 0, new SliderListener() {
            public String onChange(int v) {
                params.vibDepthSemi = v / 100.0;
                return String.format(Locale.US, "%.2f半音", params.vibDepthSemi);
            }
        });
        addSlider(panel, "ビブラート速さ", 50, 25, new SliderListener() {
            public String onChange(int v) {
                params.vibRateHz = 3.0 + v / 10.0;
                return String.format(Locale.US, "%.1fHz", params.vibRateHz);
            }
        });
        addSlider(panel, "ピッチ補正", 100, 0, new SliderListener() {
            public String onChange(int v) {
                params.correction = v / 100.0;
                return v + "%";
            }
        });
        ScrollView sv = new ScrollView(this);
        sv.addView(panel);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(196)));
        root.addView(sv);

        statusView = new TextView(this);
        statusView.setTextColor(SUB);
        statusView.setTextSize(12);
        statusView.setPadding(dp(12), dp(4), dp(12), dp(8));
        root.addView(statusView);

        setContentView(root);
    }

    private String fmtSemi(double v) {
        return String.format(Locale.US, "%+.1f半音", v);
    }

    private interface SliderListener { String onChange(int v); }
    private final ArrayList<SeekBar> sliders = new ArrayList<SeekBar>();
    private final ArrayList<TextView> sliderValues = new ArrayList<TextView>();
    private final ArrayList<SliderListener> sliderListeners = new ArrayList<SliderListener>();
    private boolean suppressSlider = false;

    private void addSlider(LinearLayout panel, String label, int max, int init,
                           final SliderListener listener) {
        LinearLayout r = row();
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(TEXT);
        tv.setTextSize(13);
        tv.setLayoutParams(new LinearLayout.LayoutParams(dp(104), ViewGroup.LayoutParams.WRAP_CONTENT));
        r.addView(tv);
        SeekBar sb = new SeekBar(this);
        sb.setMax(max);
        sb.setProgress(init);
        sb.setProgressTintList(ColorStateList.valueOf(YELLOW));
        sb.setThumbTintList(ColorStateList.valueOf(YELLOW));
        sb.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(sb);
        final TextView val = new TextView(this);
        val.setTextColor(YELLOW);
        val.setTextSize(13);
        val.setGravity(Gravity.END);
        val.setLayoutParams(new LinearLayout.LayoutParams(dp(72), ViewGroup.LayoutParams.WRAP_CONTENT));
        r.addView(val);
        sliders.add(sb); sliderValues.add(val); sliderListeners.add(listener);
        val.setText(listener.onChange(init));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                val.setText(listener.onChange(progress));
                if (fromUser && !suppressSlider) markUnsaved();
                if (pitchView != null) pitchView.invalidate();
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { }
        });
        panel.addView(r);
    }

    private void syncSlidersFromParams() {
        suppressSlider = true;
        int[] vals = {
            (int) Math.round(params.pitchSemi * 10) + 120,
            (int) Math.round(params.formantSemi * 10) + 120,
            (int) Math.round((params.stretch - 0.5) * 100),
            (int) Math.round(params.vibDepthSemi * 100),
            (int) Math.round((params.vibRateHz - 3.0) * 10),
            (int) Math.round(params.correction * 100),
        };
        for (int i = 0; i < sliders.size() && i < vals.length; i++) {
            sliders.get(i).setProgress(Math.max(0, Math.min(sliders.get(i).getMax(), vals[i])));
        }
        suppressSlider = false;
        if (pitchView != null) pitchView.invalidate();
    }

    private void setTool(int tool, boolean announce) {
        pitchView.tool = tool;
        scheduleAutosave();
        int[] toolIds = {PitchView.TOOL_PEN, PitchView.TOOL_LINE,
            PitchView.TOOL_POINT, PitchView.TOOL_ERASE, PitchView.TOOL_SCROLL};
        for (int i = 0; i < toolButtons.length && i < toolIds.length; i++) {
            if (toolButtons[i] != null) highlight(toolButtons[i], toolIds[i] == tool);
        }
        if (announce && tool == PitchView.TOOL_POINT) {
            toast("ポイント: タップで追加、ドラッグで移動、ハンドルで曲げる、ダブルタップでスムーズ/コーナー、長押しで削除");
        }
    }
    private void setPlayConverted(boolean conv) {
        playConverted = conv;
        scheduleAutosave();
        highlight(origButton, !conv);
        highlight(convButton, conv);
    }
    private void markDirty() { renderDirty = true; scheduleAutosave(); }

    /** 編集が起きた（未保存になる）。レンダリング無効化＋自動保存も兼ねる。 */
    private void markUnsaved() {
        dirtyTracker.markEdited();
        markDirty();
        updateStatus();
    }

    /**
     * 未保存編集があるときだけ破棄確認ダイアログを出し、OKなら action を実行。
     * キャンセル時は現在の状態を一切変えない。未保存が無ければ即実行。
     */
    private void confirmDiscard(String message, String positiveLabel, final Runnable action) {
        if (!dirtyTracker.needsConfirm(samples != null && analysis != null)) {
            action.run();
            return;
        }
        final AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle("未保存の編集があります")
            .setMessage(message)
            .setPositiveButton(positiveLabel, (d, w) -> action.run())
            .setNegativeButton("キャンセル", null)
            .create();
        dialog.show();
        styleConfirmDialog(dialog);
    }

    /** 確認ダイアログを濃紺＋黄色の配色に合わせる。 */
    private void styleConfirmDialog(AlertDialog dialog) {
        if (dialog.getWindow() != null) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(NAVY);
            bg.setCornerRadius(dp(16));
            bg.setStroke(dp(1), YELLOW);
            dialog.getWindow().setBackgroundDrawable(bg);
        }
        int titleId = getResources().getIdentifier("alertTitle", "id", "android");
        View title = titleId != 0 ? dialog.findViewById(titleId) : null;
        if (title instanceof TextView) ((TextView) title).setTextColor(YELLOW);
        TextView msg = (TextView) dialog.findViewById(android.R.id.message);
        if (msg != null) msg.setTextColor(TEXT);
        Button pos = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (pos != null) {
            pos.setTextColor(YELLOW);
            pos.setTypeface(Typeface.DEFAULT_BOLD);
        }
        Button neg = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        if (neg != null) neg.setTextColor(SKY);
    }

    /** 新しい音声への置き換え時に、前の編集・履歴・パラメータを破棄して初期化。 */
    private void discardEditsForNewAudio() {
        undoStack.clear();
        redoStack.clear();
        params = new Params();
        pitchView.params = params;
        syncSlidersFromParams();
        rendered = null;
        renderDirty = true;
        dirtyTracker.markClean();
        // ツール選択・スナップ・開発者モード等の設定は維持する
    }

    private void toast(String s) { AppToast.show(this, s); }

    private void updateStatus() {
        if (statusView == null) return;
        if (analysis == null || samples == null) {
            statusView.setText("ファイルを開くか、録音してください");
            return;
        }
        double dur = (double) samples.length / sampleRate;
        String s = String.format(Locale.US, "%s%s / %.1f秒 / 有声フレーム %d%%",
            projectName, dirtyTracker.isDirty() ? " ●未保存" : "", dur,
            analysis.frames() > 0
                ? analysis.voicedCount() * 100 / analysis.frames() : 0);
        if (devMode) {
            s += String.format(Locale.US, " [dev sr=%d frames=%d hop=%d 解析=%dms render=%dms 自動保存=%s]",
                sampleRate, analysis.frames(), analysis.hop, lastAnalysisMs, lastRenderMs,
                lastAutosaveMs > 0 ? "済" : "未");
        }
        statusView.setText(s);
    }

    // ---------- Undo/Redo ----------
    private void pushUndo() {
        if (analysis == null) return;
        undoStack.push(EditState.capture(analysis));
        while (undoStack.size() > 50) undoStack.removeLast();
        redoStack.clear();
    }
    private void undo() {
        if (analysis == null || undoStack.isEmpty()) return;
        redoStack.push(EditState.capture(analysis));
        undoStack.pop().applyTo(analysis);
        markUnsaved(); pitchView.invalidate();
    }
    private void redo() {
        if (analysis == null || redoStack.isEmpty()) return;
        undoStack.push(EditState.capture(analysis));
        redoStack.pop().applyTo(analysis);
        markUnsaved(); pitchView.invalidate();
    }

    // ---------- 進捗付きバックグラウンド処理 ----------
    private interface Work { Object run(Progress p) throws Exception; }
    private interface Done { void done(Object result, Exception error); }

    private void runWithProgress(final String title, final Work work, final Done done) {
        final boolean[] cancelled = {false};
        final boolean[] finished = {false};
        final ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setPadding(dp(24), dp(16), dp(24), dp(8));
        final AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle(title)
            .setView(bar)
            .setCancelable(false)
            .setNegativeButton("キャンセル", (d, w) -> cancelled[0] = true)
            .create();
        // 短い処理ではダイアログを出さない
        ui.postDelayed(new Runnable() {
            public void run() { if (!finished[0] && !isFinishing()) dialog.show(); }
        }, 300);

        final Progress prog = new Progress() {
            public boolean onProgress(final double f) {
                ui.post(new Runnable() {
                    public void run() { bar.setProgress((int) (f * 1000)); }
                });
                return !cancelled[0];
            }
        };
        new Thread(new Runnable() {
            public void run() {
                Object result = null;
                Exception error = null;
                try { result = work.run(prog); }
                catch (Exception e) { error = e; }
                finished[0] = true;
                final Object r = result;
                final Exception err = error;
                final boolean wasCancelled = cancelled[0];
                ui.post(new Runnable() {
                    public void run() {
                        if (dialog.isShowing()) dialog.dismiss();
                        if (wasCancelled) toast("キャンセルしました");
                        done.done(wasCancelled ? null : r, err);
                    }
                });
            }
        }).start();
    }

    // ---------- 音声読み込み（自動でピッチ解析） ----------
    private void loadAudio(final float[] newSamples, final int sr, final String name) {
        stopPlayback();
        loadGeneration++;
        final long t0 = System.currentTimeMillis();
        runWithProgress("ピッチを解析しています", new Work() {
            public Object run(Progress p) {
                return Pitch.analyze(newSamples, sr, p);
            }
        }, new Done() {
            public void done(Object result, Exception error) {
                if (error != null) { toast("解析に失敗しました: " + error.getMessage()); return; }
                if (result == null) return; // キャンセル
                samples = newSamples;
                sampleRate = sr;
                analysis = (Analysis) result;
                projectName = name;
                lastAnalysisMs = System.currentTimeMillis() - t0;
                // 前の編集・ポイント・履歴・パラメータを破棄して未編集状態に
                discardEditsForNewAudio();
                pitchView.setData(samples, sampleRate, analysis);
                seekTime = 0; currentPlayTime = 0; updateTimeLabel(0);
                updateStatus();
                scheduleAutosave();
            }
        });
    }

    private void openAudio() {
        loadGeneration++;   // 明示操作を自動保存復元より優先
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("audio/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
            "audio/*", "audio/wav", "audio/x-wav", "audio/mpeg", "audio/mp4",
            "audio/ogg", "audio/flac", "audio/x-flac"});
        startActivityForResult(i, REQ_OPEN_AUDIO);
    }
    private void openDoc(int req) {
        loadGeneration++;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, req);
    }
    private void createDoc(int req, String name) {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(req == REQ_CREATE_WAV ? "audio/wav" : "application/octet-stream");
        i.putExtra(Intent.EXTRA_TITLE, name);
        startActivityForResult(i, req);
    }

    private String displayName(Uri uri) {
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, null, null, null, null);
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) return c.getString(idx);
            }
        } catch (Exception e) { /* 無視 */ }
        finally { if (c != null) c.close(); }
        String seg = uri.getLastPathSegment();
        return seg != null ? seg : "音声";
    }

    private void handleOpenAudio(final Uri uri) {
        final String name = displayName(uri);
        stopPlayback();
        loadGeneration++;
        final long t0 = System.currentTimeMillis();
        runWithProgress("読み込んでピッチを解析しています", new Work() {
            public Object run(Progress p) throws Exception {
                Wav.Data data;
                String lower = name.toLowerCase(Locale.US);
                if (lower.endsWith(".wav")) {
                    InputStream is = getContentResolver().openInputStream(uri);
                    try { data = Wav.read(is); } finally { if (is != null) is.close(); }
                } else {
                    try {
                        data = Decoder.decode(MainActivity.this, uri);
                    } catch (Exception e) {
                        // WAVなのに拡張子が違う場合の保険
                        InputStream is = getContentResolver().openInputStream(uri);
                        try { data = Wav.read(is); } finally { if (is != null) is.close(); }
                    }
                }
                if (data.samples.length == 0) throw new Exception("音声データが空です");
                Analysis a = Pitch.analyze(data.samples, data.sampleRate, p);
                return new Object[]{data, a};
            }
        }, new Done() {
            public void done(Object result, Exception error) {
                if (error != null) { toast("読み込みに失敗しました: " + error.getMessage()); return; }
                if (result == null) return;
                Object[] pair = (Object[]) result;
                Wav.Data data = (Wav.Data) pair[0];
                samples = data.samples;
                sampleRate = data.sampleRate;
                analysis = (Analysis) pair[1];
                projectName = name.replaceAll("\\.[^.]+$", "");
                lastAnalysisMs = System.currentTimeMillis() - t0;
                // 前の編集・ポイント・履歴・パラメータを破棄して未編集状態に
                discardEditsForNewAudio();
                pitchView.setData(samples, sampleRate, analysis);
                seekTime = 0; currentPlayTime = 0; updateTimeLabel(0);
                updateStatus();
                scheduleAutosave();
                toast("ピッチ解析が完了しました");
            }
        });
    }

    private void handleOpenProject(final Uri uri) {
        stopPlayback();
        loadGeneration++;
        runWithProgress("プロジェクトを読み込んでいます", new Work() {
            public Object run(Progress p) throws Exception {
                InputStream is = getContentResolver().openInputStream(uri);
                try { return Project.load(is); } finally { if (is != null) is.close(); }
            }
        }, new Done() {
            public void done(Object result, Exception error) {
                if (error != null) { toast("読み込みに失敗しました: " + error.getMessage()); return; }
                if (result == null) return;
                applyProject((Project) result, false);  // 明示読込は保存済み＝未編集
                scheduleAutosave();
            }
        });
    }

    @Override protected void onActivityResult(int req, int resultCode, Intent data) {
        super.onActivityResult(req, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        switch (req) {
            case REQ_OPEN_AUDIO:
                // ファイル選択後・適用前に、未保存編集があれば破棄確認
                confirmDiscard("「" + displayName(uri)
                        + "」を読み込むと、現在の編集は破棄されます。",
                    "破棄して読み込む",
                    new Runnable() { public void run() { handleOpenAudio(uri); } });
                break;
            case REQ_OPEN_PROJECT:
                confirmDiscard("「" + displayName(uri)
                        + "」を読み込むと、現在の編集は破棄されます。",
                    "破棄して読み込む",
                    new Runnable() { public void run() { handleOpenProject(uri); } });
                break;
            case REQ_CREATE_WAV: {
                final float[] out = pendingExport;
                if (out == null) return;
                new Thread(new Runnable() {
                    public void run() {
                        try {
                            OutputStream os = getContentResolver().openOutputStream(uri);
                            Wav.writeTo(os, out, sampleRate);
                            os.close();
                            ui.post(new Runnable() {
                                public void run() { toast("WAVを書き出しました"); }
                            });
                        } catch (final Exception e) {
                            ui.post(new Runnable() {
                                public void run() { toast("書き出しに失敗しました: " + e.getMessage()); }
                            });
                        }
                    }
                }).start();
                break;
            }
            case REQ_CREATE_PROJECT: {
                if (samples == null || analysis == null) return;
                final Project pr = snapshotProject();
                final long savedSeq = dirtyTracker.seq();
                new Thread(new Runnable() {
                    public void run() {
                        try {
                            OutputStream os = getContentResolver().openOutputStream(uri);
                            pr.save(os);
                            os.close();
                            ui.post(new Runnable() {
                                public void run() {
                                    // 保存中に追加編集が無ければ未保存を解消し、
                                    // 自動保存側のフラグも合わせて更新する
                                    if (dirtyTracker.markSavedIfUnchanged(savedSeq)) {
                                        scheduleAutosave();
                                        updateStatus();
                                    }
                                    toast("プロジェクトを保存しました");
                                }
                            });
                        } catch (final Exception e) {
                            ui.post(new Runnable() {
                                public void run() { toast("保存に失敗しました: " + e.getMessage()); }
                            });
                        }
                    }
                }).start();
                break;
            }
        }
    }

    // ---------- レンダリング（キャッシュ付き） ----------
    private interface RenderDone { void done(float[] out); }

    private void ensureRendered(final RenderDone cb) {
        if (!renderDirty && rendered != null) { cb.done(rendered); return; }
        if (samples == null || analysis == null) { cb.done(null); return; }
        final float[] in = samples;
        final Analysis a = analysis;
        final Params p = params.copy();
        final long t0 = System.currentTimeMillis();
        runWithProgress("変換しています", new Work() {
            public Object run(Progress prog) {
                return Shifter.render(in, a, p, prog);
            }
        }, new Done() {
            public void done(Object result, Exception error) {
                if (error != null) { toast("変換に失敗しました: " + error.getMessage()); cb.done(null); return; }
                if (result == null) { cb.done(null); return; }
                rendered = (float[]) result;
                renderDirty = false;
                lastRenderMs = System.currentTimeMillis() - t0;
                updateStatus();
                cb.done(rendered);
            }
        });
    }

    private void exportWav() {
        if (samples == null || analysis == null) {
            toast("ファイルを開くか、録音してください");
            return;
        }
        ensureRendered(new RenderDone() {
            public void done(float[] out) {
                if (out == null) return;
                pendingExport = out;
                createDoc(REQ_CREATE_WAV, projectName + "_shiftroid.wav");
            }
        });
    }

    // ---------- 再生 ----------
    private void updateTimeLabel(double t) {
        if (timeLabel == null) return;
        int ms = (int) Math.round(t * 1000);
        timeLabel.setText(String.format(Locale.US, "%02d:%02d.%03d",
            ms / 60000, (ms / 1000) % 60, ms % 1000));
    }

    /** ルーラー／先頭ボタンからのシーク。再生中ならその位置から再生し直す。 */
    private void seekTo(double t) {
        double dur = samples != null ? (double) samples.length / sampleRate : 0;
        seekTime = Math.max(0, Math.min(dur, t));
        currentPlayTime = seekTime;
        scheduleAutosave();
        if (pitchView != null) pitchView.setPlayhead(seekTime);
        updateTimeLabel(seekTime);
        if (playing) {
            stopPlayback();
            startCurrentPlayback();
        }
    }

    private void togglePlay() {
        if (playing) {
            seekTime = currentPlayTime;   // 止めた位置から再開できるように
            stopPlayback();
            return;
        }
        if (samples == null) { toast("ファイルを開くか、録音してください"); return; }
        startCurrentPlayback();
    }

    private void startCurrentPlayback() {
        if (playConverted) {
            ensureRendered(new RenderDone() {
                public void done(float[] out) { if (out != null) startPlayback(out, true); }
            });
        } else {
            startPlayback(samples, false);
        }
    }

    private void startPlayback(final float[] data, final boolean converted) {
        stopPlayback();
        int minBuf = AudioTrack.getMinBufferSize(sampleRate,
            AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        track = new AudioTrack(AudioManager.STREAM_MUSIC, sampleRate,
            AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
            Math.max(minBuf, 8192), AudioTrack.MODE_STREAM);
        playing = true;
        final int startFrame = Math.max(0, Math.min(data.length - 1,
            (int) Math.round(seekTime * (converted ? params.stretch : 1.0) * sampleRate)));
        playedFrames = startFrame;
        currentPlayTime = seekTime;
        playButton.setText("■ 停止");
        track.play();
        playThread = new Thread(new Runnable() {
            public void run() {
                short[] buf = new short[2048];
                int pos = startFrame;
                while (playing && pos < data.length) {
                    int n = Math.min(buf.length, data.length - pos);
                    for (int i = 0; i < n; i++) {
                        buf[i] = (short) (Math.max(-1f, Math.min(1f, data[pos + i])) * 32767f);
                    }
                    int written = track.write(buf, 0, n);
                    if (written <= 0) break;
                    pos += written;
                    playedFrames = pos;
                }
                // 再生し終わるまで待つ
                if (playing) {
                    try { Thread.sleep((long) (buf.length * 1000.0 / sampleRate) + 100); }
                    catch (InterruptedException e) { /* 無視 */ }
                }
                ui.post(new Runnable() {
                    public void run() {
                        if (playing) {
                            stopPlayback();
                            seekTime = 0; currentPlayTime = 0;
                            pitchView.setPlayhead(0);
                            updateTimeLabel(0);
                        }
                    }
                });
            }
        });
        playThread.start();
        final Runnable ticker = new Runnable() {
            public void run() {
                if (!playing) return;
                double t = (double) playedFrames / sampleRate;
                if (converted) t /= params.stretch;
                currentPlayTime = t;
                pitchView.setPlayhead(t);
                updateTimeLabel(t);
                ui.postDelayed(this, 50);
            }
        };
        ui.post(ticker);
    }

    private void stopPlayback() {
        playing = false;
        if (track != null) {
            try { track.stop(); } catch (Exception e) { /* 無視 */ }
            track.release();
            track = null;
        }
        if (playButton != null) playButton.setText("▶ 再生");
        // 再生ヘッドは現在位置に残す（SynDroid風）
    }

    // ---------- 録音 ----------
    private void toggleRecord() {
        if (recording) { stopRecord(); return; }
        // 録音で現在の音声が置き換わるため、未保存編集があれば先に破棄確認
        confirmDiscard("録音を開始すると、現在の編集は破棄されます。",
            "破棄して録音",
            new Runnable() {
                public void run() {
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                            != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},
                            REQ_RECORD_PERM);
                        return;
                    }
                    startRecord();
                }
            });
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(req, perms, grants);
        if (req == REQ_RECORD_PERM && grants.length > 0
                && grants[0] == PackageManager.PERMISSION_GRANTED) {
            startRecord();
        } else if (req == REQ_RECORD_PERM) {
            toast("録音にはマイク権限が必要です");
        }
    }

    private void startRecord() {
        stopPlayback();
        final int sr = 44100;
        int minBuf = AudioRecord.getMinBufferSize(sr,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        final AudioRecord rec = new AudioRecord(MediaRecorder.AudioSource.MIC, sr,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            Math.max(minBuf, 8192));
        if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
            toast("マイクを初期化できませんでした");
            rec.release();
            return;
        }
        recordChunks.clear();
        recording = true;
        recordButton.setText("■ 録音停止");
        statusView.setText("録音中… もう一度押すと停止して自動でピッチ解析します");
        rec.startRecording();
        recordThread = new Thread(new Runnable() {
            public void run() {
                short[] buf = new short[2048];
                int total = 0;
                while (recording && total < sr * 120) {
                    int n = rec.read(buf, 0, buf.length);
                    if (n > 0) {
                        short[] copy = new short[n];
                        System.arraycopy(buf, 0, copy, 0, n);
                        synchronized (recordChunks) { recordChunks.add(copy); }
                        total += n;
                    }
                }
                rec.stop();
                rec.release();
            }
        });
        recordThread.start();
    }

    private void stopRecord() {
        recording = false;
        recordButton.setText("● 録音");
        // 録音スレッドの終了を待ってから解析へ
        new Thread(new Runnable() {
            public void run() {
                try { if (recordThread != null) recordThread.join(2000); }
                catch (InterruptedException e) { /* 無視 */ }
                int total = 0;
                synchronized (recordChunks) {
                    for (short[] c : recordChunks) total += c.length;
                }
                final float[] data = new float[total];
                int pos = 0;
                synchronized (recordChunks) {
                    for (short[] c : recordChunks) {
                        for (short s : c) data[pos++] = s / 32768f;
                    }
                }
                ui.post(new Runnable() {
                    public void run() {
                        if (data.length < 4410) { toast("録音が短すぎます"); updateStatus(); return; }
                        loadAudio(data, 44100, "録音");
                    }
                });
            }
        }).start();
    }


    // ---------- 自動保存 / 復元（リサイズ・再生成・プロセス終了対策） ----------
    private File autosaveFile() { return new File(getFilesDir(), "autosave.shd"); }

    /** 現在の編集状態のスナップショット（音声・カーブ・パラメータ・履歴・表示状態）。 */
    private Project snapshotProject() {
        Project pr = new Project();
        pr.name = projectName;
        pr.samples = samples;
        pr.sampleRate = sampleRate;
        Analysis a = new Analysis();
        a.sampleRate = analysis.sampleRate;
        a.hop = analysis.hop;
        a.origMidi = analysis.origMidi.clone();
        a.editedMidi = analysis.editedMidi.clone();
        a.voiced = analysis.voiced.clone();
        a.rms = analysis.rms != null ? analysis.rms.clone() : new float[analysis.frames()];
        a.confidence = analysis.confidence != null
            ? analysis.confidence.clone() : new float[analysis.frames()];
        a.points = PitchPoint.copyList(analysis.points);
        pr.analysis = a;
        pr.params = params.copy();
        pr.unsaved = dirtyTracker.isDirty();
        pr.snap = pitchView.snap;
        pr.tool = pitchView.tool;
        pr.playConverted = playConverted;
        pr.seekTime = playing ? currentPlayTime : seekTime;
        pr.scrollTime = pitchView.getScrollTime();
        pr.topMidi = pitchView.getTopMidi();
        pr.pxPerSec = pitchView.getPxPerSec();
        pr.pxPerSemi = pitchView.getPxPerSemi();
        pr.analysisMs = lastAnalysisMs;
        int n = 0;
        for (EditState u : undoStack) { if (n++ >= 20) break; pr.undoStack.add(u.copy()); }
        n = 0;
        for (EditState r : redoStack) { if (n++ >= 20) break; pr.redoStack.add(r.copy()); }
        return pr;
    }

    /**
     * プロジェクト/自動保存の状態を画面へ反映（表示範囲・履歴・再生位置含む）。
     * restoreUnsaved=true（自動保存復元）なら未保存フラグを引き継ぎ、
     * false（明示的なプロジェクト読込）なら保存済みとして未編集にする。
     */
    private void applyProject(Project pr, boolean restoreUnsaved) {
        dirtyTracker.restore(restoreUnsaved && pr.unsaved);
        samples = pr.samples;
        sampleRate = pr.sampleRate;
        analysis = pr.analysis;
        params = pr.params;
        pitchView.params = params;
        projectName = pr.name;
        lastAnalysisMs = pr.analysisMs;
        undoStack.clear(); redoStack.clear();
        // 保存時は新しい順。古い順に積み直すと元の並びに戻る
        for (int i = pr.undoStack.size() - 1; i >= 0; i--) undoStack.push(pr.undoStack.get(i));
        for (int i = pr.redoStack.size() - 1; i >= 0; i--) redoStack.push(pr.redoStack.get(i));
        syncSlidersFromParams();
        renderDirty = true;
        pitchView.setData(samples, sampleRate, analysis, false);
        pitchView.setViewState(pr.scrollTime, pr.topMidi, pr.pxPerSec, pr.pxPerSemi);
        setSnap(pr.snap);
        setTool(Math.max(0, Math.min(4, pr.tool)), false);
        setPlayConverted(pr.playConverted);
        double dur = samples != null ? (double) samples.length / sampleRate : 0;
        seekTime = Math.max(0, Math.min(dur, pr.seekTime));
        currentPlayTime = seekTime;
        pitchView.setPlayhead(seekTime);
        updateTimeLabel(seekTime);
        updateStatus();
    }

    /** 編集のたびに呼ぶ。500msデバウンスして内部ストレージへ自動保存。 */
    private void scheduleAutosave() {
        if (samples == null || analysis == null || pitchView == null) return;
        autosavePending = true;
        autosaveVersion++;
        ui.removeCallbacks(autosaveRunnable);
        ui.postDelayed(autosaveRunnable, 500);
    }

    private void writeAutosaveAsync() {
        if (samples == null || analysis == null) { autosavePending = false; return; }
        final Project snap = snapshotProject();
        final long version = autosaveVersion;
        autosavePending = false;
        new Thread(new Runnable() {
            public void run() {
                try {
                    File tmp = new File(getFilesDir(), "autosave.shd.tmp");
                    FileOutputStream os = new FileOutputStream(tmp);
                    snap.save(os);
                    os.close();
                    // 書き込み中に新しい状態（読み込み・保存等）が来ていたら、
                    // 古いスナップショットで上書きしない（新しい自動保存が後で書く）
                    if (version != autosaveVersion) {
                        //noinspection ResultOfMethodCallIgnored
                        tmp.delete();
                        return;
                    }
                    if (tmp.renameTo(autosaveFile())) {
                        lastAutosaveMs = System.currentTimeMillis();
                        autosaveBytes = autosaveFile().length();
                    }
                } catch (Exception e) { /* 自動保存失敗は致命的でない */ }
            }
        }).start();
    }

    private void writeAutosaveSync() {
        autosaveVersion++;   // 書き込み中の古い自動保存を無効化
        if (samples == null || analysis == null) { autosavePending = false; return; }
        try {
            Project snap = snapshotProject();
            File tmp = new File(getFilesDir(), "autosave.shd.tmp");
            FileOutputStream os = new FileOutputStream(tmp);
            snap.save(os);
            os.close();
            if (tmp.renameTo(autosaveFile())) {
                lastAutosaveMs = System.currentTimeMillis();
                autosaveBytes = autosaveFile().length();
            }
        } catch (Exception e) { /* 無視 */ }
        autosavePending = false;
    }

    private void restoreAutosaveOrEmpty() {
        final File f = autosaveFile();
        if (!f.exists() || f.length() == 0) {
            updateStatus();   // 空の状態（案内表示）
            return;
        }
        final int gen = loadGeneration;
        statusView.setText("前回の編集状態を復元しています…");
        new Thread(new Runnable() {
            public void run() {
                Project pr = null;
                try {
                    FileInputStream is = new FileInputStream(f);
                    pr = Project.load(is);
                    is.close();
                } catch (Exception e) { pr = null; }
                final Project result = pr;
                ui.post(new Runnable() {
                    public void run() {
                        if (gen != loadGeneration) return; // 明示操作が優先
                        if (result != null && result.samples != null
                                && result.samples.length > 0) {
                            lastAutosaveMs = f.lastModified();
                            autosaveBytes = f.length();
                            applyProject(result, true);   // 自動保存復元は未保存フラグを引き継ぐ
                            toast("前回の編集状態を復元しました");
                        } else {
                            updateStatus();   // 復元失敗時は空の状態
                        }
                    }
                });
            }
        }).start();
    }

    private void clearAutosaveAndHistory() {
        ui.removeCallbacks(autosaveRunnable);
        autosavePending = false;
        autosaveVersion++;   // 書き込み中の自動保存が復活しないように
        //noinspection ResultOfMethodCallIgnored
        autosaveFile().delete();
        //noinspection ResultOfMethodCallIgnored
        new File(getFilesDir(), "autosave.shd.tmp").delete();
        undoStack.clear();
        redoStack.clear();
        lastAutosaveMs = 0;
        autosaveBytes = 0;
        updateStatus();
        toast("自動保存と履歴をクリアしました（次の編集からまた自動保存されます）");
    }

    // ---------- 開発者モード ----------
    private void applyDebugOverlay() {
        if (pitchView != null) {
            pitchView.debugOverlay = devMode && debugOverlayPref;
            pitchView.invalidate();
        }
    }

    private void setDebugOverlay(boolean on) {
        debugOverlayPref = on;
        prefs.edit().putBoolean("debugOverlay", on).apply();
        applyDebugOverlay();
        toast(on ? "ピッチ検出デバッグ表示 ON" : "ピッチ検出デバッグ表示 OFF");
    }

    private void showDebugInfo() {
        StringBuilder sb = new StringBuilder();
        sb.append("Shiftroid v1.0 (versionCode 8)\n");
        if (samples != null && analysis != null) {
            sb.append(String.format(Locale.US,
                "音声: %s\nサンプルレート: %d Hz\n長さ: %.2f 秒 (%d samples)\n"
                + "フレーム数: %d (hop %d)\n有声率: %d%% (%d/%d)\n解析時間: %s\n",
                projectName, sampleRate, (double) samples.length / sampleRate,
                samples.length, analysis.frames(), analysis.hop,
                analysis.frames() > 0 ? analysis.voicedCount() * 100 / analysis.frames() : 0,
                analysis.voicedCount(), analysis.frames(),
                lastAnalysisMs >= 0 ? lastAnalysisMs + " ms" : "不明（復元）"));
        } else {
            sb.append("音声: 未読み込み\n");
        }
        sb.append(String.format(Locale.US,
            "レンダリング: %s (最終 %s)\n",
            renderDirty ? "未変換（dirty）"
                : "キャッシュ済み " + (rendered != null ? rendered.length + " samples" : ""),
            lastRenderMs >= 0 ? lastRenderMs + " ms" : "-"));
        sb.append(String.format(Locale.US,
            "パラメータ: ピッチ %+.1f / フォルマント %+.1f / 長さ %.2f倍\n"
            + "  ビブラート深さ %.2f 速さ %.1fHz / 補正 %.0f%%\n",
            params.pitchSemi, params.formantSemi, params.stretch,
            params.vibDepthSemi, params.vibRateHz, params.correction * 100));
        sb.append(String.format(Locale.US,
            "ツール: %d / スナップ: %s / 再生: %s %.2f秒\nUndo %d件 / Redo %d件\n",
            pitchView.tool, pitchView.snap ? "ON" : "OFF",
            playConverted ? "変換後" : "元音", seekTime,
            undoStack.size(), redoStack.size()));
        File f = autosaveFile();
        sb.append(String.format(Locale.US, "自動保存: %s%s\n未保存編集: %s",
            f.exists() ? "あり " + f.length() + " bytes" : "なし",
            autosavePending ? "（保存待ち）" : "",
            dirtyTracker.isDirty() ? "あり" : "なし"));
        new AlertDialog.Builder(this)
            .setTitle("デバッグ情報")
            .setMessage(sb.toString())
            .setPositiveButton("OK", null)
            .show();
    }

    private void runEngineTest() {
        runWithProgress("エンジンテスト中", new Work() {
            public Object run(Progress p) {
                int sr = 44100;
                float[] vowel = Pitch.synthVowel(220, 1.0, sr);
                long t0 = System.currentTimeMillis();
                Analysis a = Pitch.analyze(vowel, sr, p);
                long tAnalyze = System.currentTimeMillis() - t0;
                double f0 = Pitch.estimateF0(vowel, sr);
                Params pp = new Params();
                pp.pitchSemi = 12;
                t0 = System.currentTimeMillis();
                float[] up = Shifter.render(vowel, a, pp, p);
                long tRender = System.currentTimeMillis() - t0;
                double fUp = up != null ? Pitch.estimateF0(up, sr) : Double.NaN;
                double cents = 1200 * Math.log(fUp / 440.0) / Math.log(2);
                return String.format(Locale.US,
                    "合成母音 220Hz\n検出: %.1f Hz（誤差 %+.1f cent）\n"
                    + "+12半音変換後: %.1f Hz（目標440、誤差 %+.1f cent）\n"
                    + "有声フレーム: %d/%d\n解析: %d ms / 変換: %d ms",
                    f0, 1200 * Math.log(f0 / 220.0) / Math.log(2),
                    fUp, cents, a.voicedCount(), a.frames(), tAnalyze, tRender);
            }
        }, new Done() {
            public void done(Object result, Exception error) {
                if (error != null) { toast("テスト失敗: " + error.getMessage()); return; }
                if (result == null) return;
                new AlertDialog.Builder(MainActivity.this)
                    .setTitle("エンジンテスト結果")
                    .setMessage((String) result)
                    .setPositiveButton("OK", null)
                    .show();
            }
        });
    }

    @Override protected void onDestroy() {
        stopPlayback();
        recording = false;
        super.onDestroy();
    }
}
