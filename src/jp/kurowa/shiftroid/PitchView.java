package jp.kurowa.shiftroid;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

/**
 * ピアノロール風ピッチカーブ編集ビュー（構成はSynDroid風: 左端ピアノ鍵盤・
 * ルーラー。配色はShiftroidアイコンの濃紺＋黄色＋水色）。編集後カーブは実効ピッチ（全体ピッチ・ピッチ補正・ビブラート
 * 適用後）で描画し、ペン／直線でなぞった位置＝実効ピッチになるよう
 * CurveEdit で内部値へ逆算して保存する。
 */
public class PitchView extends View {
    public static final int TOOL_PEN = 0;
    public static final int TOOL_LINE = 1;
    public static final int TOOL_ERASE = 2;
    public static final int TOOL_SCROLL = 3;
    public static final int TOOL_POINT = 4;

    public interface Listener {
        void onStrokeStart();
        void onStrokeEnd();
        void onSeek(double timeSec);
        void onViewChanged();   // スクロール/ズーム確定（自動保存用）
        void onMessage(String msg);   // カスタムトースト表示用
    }

    // Shiftroidアイコンの配色（濃紺背景・黄色カーブ・水色波形）
    private static final int NAVY = 0xFF0E2A3F;
    private static final int YELLOW = 0xFFFFCC33;
    private static final int SKY = 0xFF7FD4E8;
    private static final int GRID = 0xFF3D6B8A;
    private static final int ORANGE = 0xFFFF8C42;
    private static final int RULER_BG = 0xFF16384F;
    private static final int RULER_CORNER = 0xFF1D4258;

    private float[] samples;
    private int sampleRate = 44100;
    private Analysis analysis;
    public int tool = TOOL_PEN;
    public boolean snap = false;
    public boolean debugOverlay = false;   // 開発者モード: 有声/無声・信頼度表示
    public Listener listener;
    /** 実効ピッチ表示・編集逆算に使う現在のパラメータ（Activityと共有） */
    public Params params = new Params();

    // 表示状態
    private double pxPerSec = 120;
    private double pxPerSemi = 14;
    private double scrollTime = 0;   // 左端の時刻（秒）
    private double topMidi = 84;     // ルーラー直下のMIDI
    private double playheadTime = 0;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final String[] NOTE_NAMES = {"C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"};

    public PitchView(Context c) { super(c); setFocusable(true); }

    private float dp(float v) { return v * getResources().getDisplayMetrics().density; }
    private float gutter() { return dp(52); }   // SynDroidの鍵盤幅
    private float rulerH() { return dp(40); }   // SynDroidのルーラー高さ

    public void setData(float[] samples, int sr, Analysis a) {
        setData(samples, sr, a, true);
    }

    /** fit=false のとき表示範囲（スクロール/ズーム）を維持する（自動保存復元用）。 */
    public void setData(float[] samples, int sr, Analysis a, boolean fit) {
        this.samples = samples;
        this.sampleRate = sr;
        this.analysis = a;
        selectedPoint = null;
        dragPoint = null;
        handlePoint = null;
        lastTapPoint = null;
        if (fit) {
            playheadTime = 0;
            fitToData();
        } else {
            pendingFit = false;
        }
        invalidate();
    }

    // ---- 表示状態の保存/復元（リサイズ・再生成対策） ----
    public double getScrollTime() { return scrollTime; }
    public double getTopMidi() { return topMidi; }
    public double getPxPerSec() { return pxPerSec; }
    public double getPxPerSemi() { return pxPerSemi; }
    public void setViewState(double scroll, double top, double pxSec, double pxSemi) {
        scrollTime = scroll;
        topMidi = top;
        if (pxSec > 0) pxPerSec = ZoomMath.clampPxPerSec(pxSec);
        if (pxSemi > 0) pxPerSemi = ZoomMath.clampPxPerSemi(pxSemi);
        pendingFit = false;
        clampScroll();
        invalidate();
    }

    public void fitToData() {
        if (analysis == null || samples == null || getWidth() == 0) {
            pendingFit = true;
            return;
        }
        double dur = (double) samples.length / sampleRate;
        pxPerSec = ZoomMath.clampPxPerSec((getWidth() - gutter()) / Math.max(0.5, dur));
        // 元ピッチと実効ピッチの両方が収まる範囲に合わせる
        double lo = 127, hi = 0;
        for (int i = 0; i < analysis.frames(); i++) {
            if (analysis.voiced[i] && !Float.isNaN(analysis.origMidi[i])) {
                lo = Math.min(lo, analysis.origMidi[i]);
                hi = Math.max(hi, analysis.origMidi[i]);
                double eff = CurveEdit.effectiveMidi(analysis.editedAtFrame(i), params,
                    analysis.frameTime(i));
                if (!Double.isNaN(eff)) {
                    lo = Math.min(lo, eff);
                    hi = Math.max(hi, eff);
                }
            }
        }
        if (hi <= lo) { lo = 48; hi = 72; }
        double range = Math.max(18, (hi - lo) + 8);
        pxPerSemi = ZoomMath.clampPxPerSemi((getHeight() - rulerH()) / range);
        topMidi = hi + 4;
        scrollTime = 0;
        pendingFit = false;
    }
    private boolean pendingFit = false;

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (pendingFit) fitToData();
    }

    public void setPlayhead(double t) { playheadTime = Math.max(0, t); invalidate(); }
    public double getPlayhead() { return playheadTime; }

    /** 秒グリッド/ラベルの間隔（間隔が56dp以上になる最小の刻み）。 */
    private double secStep() {
        double[] steps = {0.1, 0.2, 0.5, 1, 2, 5, 10, 15, 30, 60, 120, 300};
        for (double st : steps) if (pxPerSec * st >= dp(56)) return st;
        return 300;
    }

    private double[] viewState() {
        return new double[]{scrollTime, topMidi, pxPerSec, pxPerSemi};
    }
    private void applyViewState(double[] v) {
        scrollTime = v[0]; topMidi = v[1]; pxPerSec = v[2]; pxPerSemi = v[3];
        clampScroll();
        invalidate();
    }

    private double xToTime(float x) { return scrollTime + (x - gutter()) / pxPerSec; }
    private float timeToX(double t) { return (float) (gutter() + (t - scrollTime) * pxPerSec); }
    private double yToMidi(float y) { return topMidi - (y - rulerH()) / pxPerSemi; }
    private float midiToY(double m) { return (float) (rulerH() + (topMidi - m) * pxPerSemi); }

    private static boolean isBlack(int m) {
        int pc = ((m % 12) + 12) % 12;
        return pc == 1 || pc == 3 || pc == 6 || pc == 8 || pc == 10;
    }

    @Override protected void onDraw(Canvas cv) {
        int w = getWidth(), h = getHeight();
        float kb = gutter(), rh = rulerH();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(NAVY);
        cv.drawRect(0, 0, w, h, paint);

        int midiTop = (int) Math.ceil(topMidi);
        int midiBottom = (int) Math.floor(yToMidi(h));

        // ロール本体: 黒鍵行を暗く
        for (int m = midiBottom; m <= midiTop; m++) {
            if (!isBlack(m)) continue;
            float y = midiToY(m);
            paint.setColor(Color.argb(70, 0, 0, 0));
            cv.drawRect(kb, Math.max(rh, y - (float) pxPerSemi / 2),
                w, y + (float) pxPerSemi / 2, paint);
        }
        // 横グリッド（Cの線は少し濃く）
        for (int m = midiBottom; m <= midiTop; m++) {
            float y = midiToY(m);
            int pc = ((m % 12) + 12) % 12;
            paint.setColor(pc == 0 ? Color.argb(170, 127, 212, 232) : Color.argb(90, 61, 107, 138));
            paint.setStrokeWidth(pc == 0 ? 1.6f : 1f);
            cv.drawLine(kb, y, w, y, paint);
        }

        if (samples == null || analysis == null) {
            paint.setColor(SKY);
            paint.setTextSize(dp(15));
            cv.drawText("ファイルを開くか、録音してください", kb + dp(16), h / 2f, paint);
        } else {
            drawWaveform(cv, w, h);
            drawSecondGrid(cv, w, h);
            // 元カーブ（グレー）と実効カーブ（黄色）
            drawCurve(cv, false, Color.argb(190, 169, 198, 216), dp(1.6f));
            drawCurve(cv, true, YELLOW, dp(2.6f));
            drawPoints(cv);
            drawLinePreview(cv);
            if (debugOverlay) drawDebugOverlay(cv, w, h);
        }

        // 再生ヘッド（オレンジ、停止中も表示）
        float phx = timeToX(playheadTime);
        if (phx >= kb && phx <= w) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(ORANGE);
            paint.setStrokeWidth(dp(2));
            cv.drawLine(phx, rh, phx, h, paint);
        }

        drawKeyboard(cv, h, midiTop, midiBottom);
        drawRuler(cv, w, phx);
    }

    /** 開発者表示: 有声=緑/無声=赤の帯＋下部に信頼度バー。 */
    private void drawDebugOverlay(Canvas cv, int w, int h) {
        float kb = gutter(), rh = rulerH();
        float stripH = dp(40);
        float stripTop = h - stripH;
        paint.setStyle(Paint.Style.FILL);
        for (int i = 0; i < analysis.frames(); i++) {
            float x0 = timeToX(analysis.frameTime(i));
            float x1 = timeToX(analysis.frameTime(i + 1));
            if (x1 < kb || x0 > w) continue;
            x0 = Math.max(kb, x0);
            // 全高の薄い帯
            paint.setColor(analysis.voiced[i]
                ? Color.argb(22, 80, 220, 120) : Color.argb(22, 255, 90, 90));
            cv.drawRect(x0, rh, Math.max(x0 + 1, x1), stripTop, paint);
            // 信頼度バー（下部ストリップ）
            float conf = analysis.confidence != null && i < analysis.confidence.length
                ? analysis.confidence[i] : (analysis.voiced[i] ? 1f : 0f);
            paint.setColor(analysis.voiced[i] ? SKY : Color.argb(160, 255, 120, 120));
            float barH = Math.max(1, conf * (stripH - dp(14)));
            cv.drawRect(x0, h - barH, Math.max(x0 + 1, x1 - 0.5f), h, paint);
        }
        paint.setColor(Color.argb(200, 14, 42, 63));
        cv.drawRect(kb, stripTop, kb + dp(196), stripTop + dp(16), paint);
        paint.setColor(YELLOW);
        paint.setTextSize(dp(11));
        cv.drawText("dev: 有声=緑 無声=赤 下=信頼度", kb + dp(6), stripTop + dp(12), paint);
    }

    private void drawWaveform(Canvas cv, int w, int h) {
        paint.setColor(Color.argb(70, 127, 212, 232));
        paint.setStrokeWidth(1f);
        double dur = (double) samples.length / sampleRate;
        for (float x = gutter(); x < w; x += 2) {
            double t0 = xToTime(x), t1 = xToTime(x + 2);
            if (t1 < 0 || t0 > dur) continue;
            int s0 = Math.max(0, (int) (t0 * sampleRate));
            int s1 = Math.min(samples.length, Math.max(s0 + 1, (int) (t1 * sampleRate)));
            float mn = 0, mx = 0;
            int step = Math.max(1, (s1 - s0) / 64);
            for (int i = s0; i < s1; i += step) {
                mn = Math.min(mn, samples[i]); mx = Math.max(mx, samples[i]);
            }
            float cy = rulerH() + (h - rulerH()) / 2f, amp = (h - rulerH()) * 0.42f;
            cv.drawLine(x, cy - mx * amp, x, cy - mn * amp, paint);
        }
    }

    private void drawSecondGrid(Canvas cv, int w, int h) {
        double secStep = secStep();
        for (double t = Math.floor(scrollTime / secStep) * secStep; t < xToTime(w); t += secStep) {
            if (t < 0) continue;
            float x = timeToX(t);
            paint.setColor(Color.argb(45, 127, 212, 232));
            paint.setStrokeWidth(1f);
            cv.drawLine(x, rulerH(), x, h, paint);
        }
    }

    /** effective=true なら実効ピッチ（全体ピッチ等適用後）、false なら元ピッチ。 */
    private void drawCurve(Canvas cv, boolean effective, int color, float width) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(color);
        paint.setStrokeWidth(width);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setPathEffect(null);
        Path path = new Path();
        boolean pen = false;
        for (int i = 0; i < analysis.frames(); i++) {
            double raw = effective ? analysis.editedAtFrame(i) : analysis.origMidi[i];
            if (!analysis.voiced[i] || Double.isNaN(raw)) { pen = false; continue; }
            double midi = effective
                ? CurveEdit.effectiveMidi(raw, params, analysis.frameTime(i)) : raw;
            float x = timeToX(analysis.frameTime(i));
            float y = midiToY(midi);
            if (x < gutter() - 20 || x > getWidth() + 20
                    || y < rulerH() - dp(30) || y > getHeight() + dp(30)) {
                pen = false; continue;
            }
            if (!pen) { path.moveTo(x, y); pen = true; }
            else path.lineTo(x, y);
        }
        cv.save();
        cv.clipRect(gutter(), rulerH(), getWidth(), getHeight());
        cv.drawPath(path, paint);
        cv.restore();
        paint.setStyle(Paint.Style.FILL);
    }

    /** 点の画面座標（実効ピッチ位置）。 */
    private float pointX(PitchPoint pt) {
        return timeToX(analysis.frameTime(pt.frame));
    }
    private float pointY(PitchPoint pt) {
        double eff = CurveEdit.effectiveMidi(pt.midi, params,
            analysis.frameTime(pt.frame));
        return midiToY(eff);
    }
    /** ハンドル端の画面座標。side=+1 が右、-1 が左（左右対称）。 */
    private float handleX(PitchPoint pt, int side) {
        double frame = pt.frame + side * pt.handleDx;
        return timeToX(frame * analysis.hop / (double) sampleRate);
    }
    private float handleY(PitchPoint pt, int side) {
        double eff = CurveEdit.effectiveMidi(pt.midi, params,
            analysis.frameTime(pt.frame));
        return midiToY(eff + side * pt.handleDy);
    }

    /**
     * ピッチポイント（スムーズ=黄色い丸、コーナー=黄色い四角。
     * ドラッグ中はオレンジで大きく）。ポイントモードで選択中の
     * スムーズな点には、ベクター編集風の方向線＋ひし形ハンドルを
     * 水色で表示する（黄色いピッチ線と区別できる色）。
     */
    private void drawPoints(Canvas cv) {
        if (analysis.points == null || analysis.points.isEmpty()) {
            selectedPoint = null;
            return;
        }
        if (selectedPoint != null && !analysis.points.contains(selectedPoint)) {
            selectedPoint = null;   // 削除・焼き込み・リセット後
        }
        cv.save();
        cv.clipRect(gutter(), rulerH(), getWidth(), getHeight());

        // 選択中スムーズ点の方向線＋ひし形ハンドル（点より先に描く）
        if (tool == TOOL_POINT && selectedPoint != null && selectedPoint.smooth) {
            PitchPoint pt = selectedPoint;
            float lx = handleX(pt, -1), ly = handleY(pt, -1);
            float rx = handleX(pt, 1), ry = handleY(pt, 1);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(SKY);
            paint.setStrokeWidth(dp(2));
            paint.setPathEffect(null);
            cv.drawLine(lx, ly, rx, ry, paint);
            drawHandleDiamond(cv, lx, ly, handlePoint == pt && handleSide < 0);
            drawHandleDiamond(cv, rx, ry, handlePoint == pt && handleSide > 0);
        }

        for (PitchPoint pt : analysis.points) {
            float x = pointX(pt);
            float y = pointY(pt);
            boolean active = (pt == dragPoint || pt == handlePoint);
            boolean selected = (pt == selectedPoint && tool == TOOL_POINT);
            float r = dp(active ? 10 : 8);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(active ? ORANGE : YELLOW);
            if (pt.smooth) {
                cv.drawCircle(x, y, r, paint);
            } else {
                cv.drawRect(x - r, y - r, x + r, y + r, paint);
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(selected ? SKY : Color.WHITE);
            paint.setStrokeWidth(dp(selected ? 3 : 2));
            if (pt.smooth) {
                cv.drawCircle(x, y, r, paint);
            } else {
                cv.drawRect(x - r, y - r, x + r, y + r, paint);
            }
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(NAVY);
            cv.drawCircle(x, y, dp(2.5f), paint);
        }
        cv.restore();
    }

    /** ハンドル端のひし形（水色塗り＋白枠、ドラッグ中はオレンジ）。 */
    private void drawHandleDiamond(Canvas cv, float x, float y, boolean active) {
        float r = dp(active ? 9 : 7);
        Path diamond = new Path();
        diamond.moveTo(x, y - r);
        diamond.lineTo(x + r, y);
        diamond.lineTo(x, y + r);
        diamond.lineTo(x - r, y);
        diamond.close();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(active ? ORANGE : SKY);
        cv.drawPath(diamond, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(Color.WHITE);
        paint.setStrokeWidth(dp(1.6f));
        cv.drawPath(diamond, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private void drawLinePreview(Canvas cv) {
        if (!lineActive) return;
        float x0 = timeToX(analysis.frameTime(lineStartFrame));
        float y0 = midiToY(lineStartMidi);
        float x1 = timeToX(analysis.frameTime(lineCurFrame));
        float y1 = midiToY(lineCurMidi);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(ORANGE);
        paint.setStrokeWidth(dp(2.5f));
        paint.setPathEffect(new DashPathEffect(new float[]{dp(8), dp(5)}, 0));
        cv.save();
        cv.clipRect(gutter(), rulerH(), getWidth(), getHeight());
        cv.drawLine(x0, y0, x1, y1, paint);
        cv.restore();
        paint.setPathEffect(null);
        paint.setStyle(Paint.Style.FILL);
        cv.drawCircle(x0, y0, dp(4), paint);
        cv.drawCircle(x1, y1, dp(4), paint);
        // 始点・終点の音名
        paint.setTextSize(dp(12));
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        cv.drawText(noteName(lineStartMidi), x0 + dp(6), y0 - dp(6), paint);
        cv.drawText(noteName(lineCurMidi), x1 + dp(6), y1 - dp(6), paint);
        paint.setTypeface(Typeface.DEFAULT);
    }

    private String noteName(double midi) {
        int m = (int) Math.round(midi);
        return NOTE_NAMES[((m % 12) + 12) % 12] + (m / 12 - 1);
    }

    private void drawKeyboard(Canvas cv, int h, int midiTop, int midiBottom) {
        float kb = gutter(), rh = rulerH();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFFE8F1F6);
        cv.drawRect(0, rh, kb, h, paint);
        for (int m = midiBottom; m <= midiTop; m++) {
            float y = midiToY(m);
            float half = (float) pxPerSemi / 2;
            if (y + half < rh || y - half > h) continue;
            if (isBlack(m)) {
                paint.setColor(0xFF22303A);
                cv.drawRect(0, Math.max(rh, y - half), kb * 0.62f, y + half, paint);
            } else {
                paint.setColor(0xFFB9CBD6);
                paint.setStrokeWidth(1f);
                cv.drawLine(0, y + half, kb, y + half, paint);
                boolean isC = ((m % 12) + 12) % 12 == 0;
                if (isC || pxPerSemi > dp(16)) {
                    paint.setColor(isC ? 0xFF8A6D00 : 0xFF5A7182);
                    paint.setTextSize(Math.min(dp(11), (float) pxPerSemi * 0.62f));
                    paint.setTypeface(isC ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                    String name = NOTE_NAMES[((m % 12) + 12) % 12] + (m / 12 - 1);
                    float tw = paint.measureText(name);
                    cv.drawText(name, kb - tw - dp(4), y + paint.getTextSize() * 0.36f, paint);
                    paint.setTypeface(Typeface.DEFAULT);
                }
            }
        }
        paint.setColor(GRID);
        paint.setStrokeWidth(2f);
        cv.drawLine(kb, rh, kb, h, paint);
    }

    private void drawRuler(Canvas cv, int w, float phx) {
        float kb = gutter(), rh = rulerH();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(RULER_BG);
        cv.drawRect(0, 0, w, rh, paint);
        paint.setColor(RULER_CORNER);
        cv.drawRect(0, 0, kb, rh, paint);
        double secStep = secStep();
        paint.setTextSize(dp(12));
        for (double t = Math.floor(scrollTime / secStep) * secStep; t < xToTime(w); t += secStep) {
            if (t < 0) continue;
            float x = timeToX(t);
            if (x < kb) continue;
            boolean major = Math.abs(t - Math.round(t)) < 1e-9;
            paint.setColor(major ? SKY : GRID);
            paint.setStrokeWidth(major ? 2f : 1f);
            cv.drawLine(x, major ? rh * 0.35f : rh * 0.65f, x, rh, paint);
            if (major) {
                paint.setColor(YELLOW);
                cv.drawText(String.format(java.util.Locale.US, "%.0fs", t),
                    x + dp(4), rh * 0.42f, paint);
            }
        }
        paint.setColor(GRID);
        paint.setStrokeWidth(1f);
        cv.drawLine(0, rh, w, rh, paint);
        // 再生ヘッド三角マーカー
        if (phx >= kb - dp(8) && phx <= w + dp(8)) {
            Path tri = new Path();
            tri.moveTo(phx - dp(8), rh - dp(14));
            tri.lineTo(phx + dp(8), rh - dp(14));
            tri.lineTo(phx, rh);
            tri.close();
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(ORANGE);
            cv.drawPath(tri, paint);
        }
    }

    // ---- タッチ ----
    private float lastX, lastY;
    private int lastFrame = -1;
    private double lastMidi = -1;   // 実効ピッチ
    private boolean stroking = false;
    private boolean rulerSeeking = false;
    private float pinchSpanX, pinchSpanY, pinchMidX, pinchMidY;
    private boolean pinching = false;
    private boolean pinchConsumed = false;  // ピンチ後、残った指が離れるまで無効化
    private int pinchId0 = -1, pinchId1 = -1;
    private EditState touchSnapshot = null; // 編集開始時の状態（ピンチで中断したら戻す）
    // 直線ツール
    private boolean lineActive = false;
    private int lineStartFrame, lineCurFrame;
    private double lineStartMidi, lineCurMidi;   // 実効ピッチ
    // ピッチポイントツール
    private PitchPoint dragPoint = null;      // 操作中の点
    private PitchPoint selectedPoint = null;  // 選択中の点（ハンドル表示対象）
    private PitchPoint handlePoint = null;    // ハンドル操作中の点
    private int handleSide = 0;               // +1=右ハンドル / -1=左ハンドル
    private boolean handleDragging = false;   // 実際にハンドルを動かし始めたか
    private boolean pointAdded = false;       // このタッチで追加した点か
    private boolean pointDragging = false;    // 実際に動かし始めたか
    private boolean pointUndoPushed = false;  // この操作でUndoを積んだか
    private float pointDownX, pointDownY;
    private PitchPoint lastTapPoint = null;   // ダブルタップ（スムーズ/コーナー切替）用
    private long lastTapMs = 0;
    private final android.os.Handler pointHandler =
        new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable longPressDelete = new Runnable() {
        public void run() {
            if (dragPoint != null && !pointAdded && !pointDragging) {
                if (listener != null) listener.onStrokeStart();
                CurveEdit.removePoint(analysis, dragPoint);
                if (selectedPoint == dragPoint) selectedPoint = null;
                dragPoint = null;
                lastTapPoint = null;
                if (listener != null) {
                    listener.onStrokeEnd();
                    listener.onMessage("ピッチポイントを削除しました");
                }
                invalidate();
            }
        }
    };

    /** 画面座標に近いピッチポイント（なければ null）。 */
    private PitchPoint hitPoint(float x, float y) {
        if (analysis.points == null) return null;
        PitchPoint best = null;
        double bestDist = dp(28);
        for (PitchPoint pt : analysis.points) {
            double d = Math.hypot(x - pointX(pt), y - pointY(pt));
            if (d < bestDist) { bestDist = d; best = pt; }
        }
        return best;
    }

    /**
     * 選択中スムーズ点のハンドル端に当たっているか。
     * 当たれば +1（右）/ -1（左）、外れれば 0。
     */
    private int hitHandle(float x, float y) {
        if (selectedPoint == null || !selectedPoint.smooth
                || analysis.points == null
                || !analysis.points.contains(selectedPoint)) {
            return 0;
        }
        double limit = dp(28);
        double dr = Math.hypot(x - handleX(selectedPoint, 1),
            y - handleY(selectedPoint, 1));
        double dl = Math.hypot(x - handleX(selectedPoint, -1),
            y - handleY(selectedPoint, -1));
        if (dr < limit && dr <= dl) return 1;
        if (dl < limit) return -1;
        return 0;
    }

    private void pointDown(float x, float y) {
        pointDownX = x; pointDownY = y;
        pointDragging = false;
        handleDragging = false;
        pointUndoPushed = false;
        // 選択中点のハンドル端を掴んだらハンドル操作（点本体より優先。
        // ただしハンドルが点に近すぎる場合は点のドラッグを優先する）
        int side = hitHandle(x, y);
        if (side != 0
                && Math.hypot(handleX(selectedPoint, side) - pointX(selectedPoint),
                    handleY(selectedPoint, side) - pointY(selectedPoint)) > dp(14)) {
            handlePoint = selectedPoint;
            handleSide = side;
            dragPoint = null;
            pointAdded = false;
            lastTapPoint = null;
            invalidate();
            return;
        }
        PitchPoint hit = hitPoint(x, y);
        long now = System.currentTimeMillis();
        if (hit != null && hit == lastTapPoint && now - lastTapMs < 400) {
            // ダブルタップでスムーズ⇔コーナー切替（削除は長押しに一本化）
            if (listener != null) listener.onStrokeStart();
            boolean smooth = CurveEdit.toggleSmooth(analysis, hit);
            selectedPoint = hit;
            lastTapPoint = null;
            dragPoint = null;
            pointAdded = false;
            if (listener != null) {
                listener.onStrokeEnd();
                listener.onMessage(smooth
                    ? "スムーズポイント（ハンドルで曲げられます）"
                    : "コーナーポイント（直線でつながります）");
            }
            invalidate();
            return;
        }
        if (hit != null) {
            dragPoint = hit;
            selectedPoint = hit;
            pointAdded = false;
            // 長押し（550ms）で削除
            pointHandler.postDelayed(longPressDelete, 550);
        } else {
            // 空いている場所: 点を追加（そのままドラッグで移動も可）
            if (listener != null) listener.onStrokeStart();
            pointUndoPushed = true;
            dragPoint = CurveEdit.addPoint(analysis, frameAt(x), midiAt(y), params);
            selectedPoint = dragPoint;
            pointAdded = true;
            lastTapPoint = null;
        }
        invalidate();
    }

    private void pointMove(float x, float y) {
        if (handlePoint != null) {
            // ハンドルドラッグ: 指の位置から右ハンドルのベクトルを逆算する
            // （左ハンドルを引いた場合は点対称に右へ換算。反対側も連動）
            if (!handleDragging
                    && Math.hypot(x - pointDownX, y - pointDownY) < dp(6)) {
                return;
            }
            if (!handleDragging) {
                handleDragging = true;
                if (!pointUndoPushed) {
                    if (listener != null) listener.onStrokeStart();
                    pointUndoPushed = true;
                }
            }
            double fingerFrame = xToTime(x) * sampleRate / analysis.hop;
            double fingerMidi = clamp(yToMidi(y), 24, 96);   // 実効ピッチ、スナップなし
            double eff = CurveEdit.effectiveMidi(handlePoint.midi, params,
                analysis.frameTime(handlePoint.frame));
            double dx = handleSide * (fingerFrame - handlePoint.frame);
            double dy = handleSide * (fingerMidi - eff);
            CurveEdit.setHandle(analysis, handlePoint, dx, dy);
            invalidate();
            return;
        }
        if (dragPoint == null) return;
        if (!pointDragging
                && Math.hypot(x - pointDownX, y - pointDownY) < dp(6)) {
            return;
        }
        if (!pointDragging) {
            pointDragging = true;
            pointHandler.removeCallbacks(longPressDelete);
            if (!pointUndoPushed) {
                // 既存点の移動: 動かし始めた時点で1回だけUndoを積む
                if (listener != null) listener.onStrokeStart();
                pointUndoPushed = true;
            }
        }
        CurveEdit.movePoint(analysis, dragPoint, frameAt(x), midiAt(y), params);
        invalidate();
    }

    private void pointUp(boolean cancelled) {
        pointHandler.removeCallbacks(longPressDelete);
        if (handlePoint != null) {
            boolean changed = handleDragging;
            handlePoint = null;
            handleSide = 0;
            handleDragging = false;
            pointUndoPushed = false;
            lastTapPoint = null;
            if (changed && listener != null) listener.onStrokeEnd();
            invalidate();
            return;
        }
        if (dragPoint == null) return;
        boolean changed = pointAdded || pointDragging;
        if (!cancelled && !changed) {
            // 既存点をタップしただけ: ダブルタップ判定用に覚える
            lastTapPoint = dragPoint;
            lastTapMs = System.currentTimeMillis();
        } else {
            lastTapPoint = null;
        }
        dragPoint = null;
        pointAdded = false;
        pointDragging = false;
        pointUndoPushed = false;
        if (changed && listener != null) listener.onStrokeEnd();
        invalidate();
    }

    private int frameAt(float x) {
        double t = xToTime(x);
        int f = (int) Math.round(t * sampleRate / analysis.hop);
        return Math.max(0, Math.min(analysis.frames() - 1, f));
    }
    /**
     * 画面y→実効ピッチ。スナップで半音に吸着するのは直線の始点・終点と
     * ピッチポイントだけ。ペンの中間点まで丸めると階段状になるので丸めない。
     */
    private double midiAt(float y, boolean applySnap) {
        double midi = clamp(yToMidi(y), 24, 96);
        if (applySnap && snap) midi = Math.round(midi);
        return midi;
    }
    private double midiAt(float y) { return midiAt(y, true); }

    /** 2本目が触れたら進行中の1本指編集を中断し、編集開始時の状態へ戻す。 */
    private void cancelEditForPinch() {
        pointHandler.removeCallbacks(longPressDelete);
        if (touchSnapshot != null && analysis != null) {
            touchSnapshot.applyTo(analysis);
            selectedPoint = null;
        }
        touchSnapshot = null;
        stroking = false;
        lineActive = false;
        rulerSeeking = false;
        dragPoint = null;
        handlePoint = null;
        handleSide = 0;
        pointAdded = false;
        pointDragging = false;
        handleDragging = false;
        pointUndoPushed = false;
        lastTapPoint = null;
        invalidate();
    }

    private void beginPinch(MotionEvent ev) {
        pinchId0 = ev.getPointerId(0);
        pinchId1 = ev.getPointerId(1);
        pinchSpanX = Math.abs(ev.getX(0) - ev.getX(1));
        pinchSpanY = Math.abs(ev.getY(0) - ev.getY(1));
        pinchMidX = (ev.getX(0) + ev.getX(1)) / 2;
        pinchMidY = (ev.getY(0) + ev.getY(1)) / 2;
    }

    @Override public boolean onTouchEvent(MotionEvent ev) {
        int act = ev.getActionMasked();
        // ---- 2本指ピンチズーム（横=時間軸 / 縦=音程軸、中心固定＋パン） ----
        if (act == MotionEvent.ACTION_POINTER_DOWN && ev.getPointerCount() >= 2) {
            if (!pinching) {
                cancelEditForPinch();
                pinching = true;
                pinchConsumed = true;
            }
            // 3本目以降が触れたら現在の2本で基準を取り直す
            beginPinch(ev);
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            return true;
        }
        if (pinching) {
            if (act == MotionEvent.ACTION_MOVE && ev.getPointerCount() >= 2) {
                int i0 = ev.findPointerIndex(pinchId0);
                int i1 = ev.findPointerIndex(pinchId1);
                if (i0 >= 0 && i1 >= 0) {
                    float spanX = Math.abs(ev.getX(i0) - ev.getX(i1));
                    float spanY = Math.abs(ev.getY(i0) - ev.getY(i1));
                    float midX = (ev.getX(i0) + ev.getX(i1)) / 2;
                    float midY = (ev.getY(i0) + ev.getY(i1)) / 2;
                    applyViewState(ZoomMath.pinch(viewState(), gutter(), rulerH(),
                        pinchMidX, pinchMidY, midX, midY,
                        pinchSpanX, pinchSpanY, spanX, spanY, dp(24)));
                    pinchSpanX = spanX; pinchSpanY = spanY;
                    pinchMidX = midX; pinchMidY = midY;
                }
            } else if (act == MotionEvent.ACTION_POINTER_UP) {
                // 片指が離れたらピンチ終了。残った指は離れるまで無効化
                // （pinchConsumed）して編集が暴発しないようにする
                pinching = false;
                pinchId0 = pinchId1 = -1;
                if (listener != null) listener.onViewChanged();
            } else if (act == MotionEvent.ACTION_UP
                    || act == MotionEvent.ACTION_CANCEL) {
                pinching = false;
                pinchConsumed = false;
                pinchId0 = pinchId1 = -1;
                if (listener != null) listener.onViewChanged();
            }
            return true;
        }
        if (pinchConsumed) {
            if (act == MotionEvent.ACTION_UP
                    || act == MotionEvent.ACTION_CANCEL) {
                pinchConsumed = false;
            }
            return true;
        }
        switch (act) {
            case MotionEvent.ACTION_DOWN:
                lastX = ev.getX(); lastY = ev.getY();
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                if (ev.getY() < rulerH() && ev.getX() > gutter() && samples != null) {
                    rulerSeeking = true;
                    seekToX(ev.getX());
                } else if (analysis != null && ev.getX() > gutter()
                        && tool != TOOL_SCROLL) {
                    // ピンチで中断されたら戻せるよう編集開始時の状態を控える
                    touchSnapshot = EditState.capture(analysis);
                    if (tool == TOOL_POINT) {
                        pointDown(ev.getX(), ev.getY());
                    } else if (tool == TOOL_LINE) {
                        lineActive = true;
                        lineStartFrame = lineCurFrame = frameAt(ev.getX());
                        lineStartMidi = lineCurMidi = midiAt(ev.getY());
                        invalidate();
                    } else {
                        stroking = true;
                        lastFrame = -1;
                        lastMidi = -1;
                        if (listener != null) listener.onStrokeStart();
                        applyTool(ev.getX(), ev.getY());
                    }
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (rulerSeeking) {
                    seekToX(ev.getX());
                } else if (dragPoint != null || handlePoint != null) {
                    pointMove(ev.getX(), ev.getY());
                } else if (lineActive) {
                    lineCurFrame = frameAt(ev.getX());
                    lineCurMidi = midiAt(ev.getY());
                    invalidate();
                } else if (stroking) {
                    applyTool(ev.getX(), ev.getY());
                } else if (tool == TOOL_SCROLL || ev.getX() <= gutter()
                        || analysis == null) {
                    // スクロールツール／鍵盤上ドラッグ／空状態のドラッグはパン
                    applyViewState(ZoomMath.pan(viewState(),
                        ev.getX() - lastX, ev.getY() - lastY));
                }
                lastX = ev.getX(); lastY = ev.getY();
                return true;
            case MotionEvent.ACTION_UP:
                if (lineActive) {
                    lineActive = false;
                    // 確定時に1回だけUndoを積む（キャンセルで履歴を汚さない）
                    if (listener != null) listener.onStrokeStart();
                    CurveEdit.bakePoints(analysis);
                    CurveEdit.applyLine(analysis, lineStartFrame, lineStartMidi,
                        lineCurFrame, lineCurMidi, params);
                    if (listener != null) listener.onStrokeEnd();
                    invalidate();
                }
                if (stroking) {
                    stroking = false;
                    if (listener != null) listener.onStrokeEnd();
                }
                if (dragPoint != null || handlePoint != null) pointUp(false);
                touchSnapshot = null;
                rulerSeeking = false;
                if (listener != null) listener.onViewChanged();
                return true;
            case MotionEvent.ACTION_CANCEL:
                // 直線は破棄、ペン／点はそこまでを確定
                lineActive = false;
                if (dragPoint != null || handlePoint != null) pointUp(true);
                if (stroking) {
                    stroking = false;
                    if (listener != null) listener.onStrokeEnd();
                }
                touchSnapshot = null;
                rulerSeeking = false;
                invalidate();
                return true;
        }
        return super.onTouchEvent(ev);
    }

    /**
     * マウスホイールズーム（Waydroid/PC用）。
     * ホイール=時間軸、Shift+ホイール=音程軸、Ctrl+ホイール=両軸。
     * カーソル位置を固定してズームする。横ホイールはパン。
     */
    @Override public boolean onGenericMotionEvent(MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_SCROLL) {
            float v = ev.getAxisValue(MotionEvent.AXIS_VSCROLL);
            float h = ev.getAxisValue(MotionEvent.AXIS_HSCROLL);
            int meta = ev.getMetaState();
            boolean shift = (meta & KeyEvent.META_SHIFT_ON) != 0;
            boolean ctrl = (meta & KeyEvent.META_CTRL_ON) != 0;
            if (v != 0) {
                double factor = Math.pow(1.18, v);
                double fx = shift && !ctrl ? 1.0 : factor;
                double fy = (shift || ctrl) ? factor : 1.0;
                applyViewState(ZoomMath.zoomAt(viewState(), gutter(), rulerH(),
                    Math.max(gutter(), ev.getX()), Math.max(rulerH(), ev.getY()),
                    fx, fy));
            }
            if (h != 0) {
                applyViewState(ZoomMath.pan(viewState(), -h * dp(48), 0));
            }
            if (listener != null) listener.onViewChanged();
            return true;
        }
        return super.onGenericMotionEvent(ev);
    }

    @Override protected void onDetachedFromWindow() {
        pointHandler.removeCallbacks(longPressDelete);
        super.onDetachedFromWindow();
    }

    private void seekToX(float x) {
        double dur = samples != null ? (double) samples.length / sampleRate : 0;
        double t = clamp(xToTime(x), 0, dur);
        playheadTime = t;
        invalidate();
        if (listener != null) listener.onSeek(t);
    }

    private void clampScroll() {
        double dur = samples != null ? (double) samples.length / sampleRate : 0;
        scrollTime = clamp(scrollTime, -0.5, dur > 0 ? dur : 60);
        topMidi = clamp(topMidi, 30, 112);
    }
    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private void applyTool(float x, float y) {
        int frame = frameAt(x);
        int from = lastFrame < 0 ? frame : lastFrame;
        if (tool == TOOL_ERASE) {
            int lo = Math.min(from, frame), hi = Math.max(from, frame);
            for (int i = lo; i <= hi; i++) {
                if (analysis.voiced[i]) analysis.editedMidi[i] = analysis.origMidi[i];
            }
            // なぞった範囲のピッチポイントも消す
            CurveEdit.removePointsInRange(analysis, lo, hi);
            lastMidi = midiAt(y, false);
        } else {
            // ペンは連続値のまま描く（スナップで中間点を丸めない＝階段化防止）
            double midi = midiAt(y, false);   // 実効ピッチ
            if (lastFrame < 0 && analysis.points != null && !analysis.points.isEmpty()) {
                // 点の補間を焼き込んでから描く（点の下に隠れないように）
                CurveEdit.bakePoints(analysis);
            }
            double fromMidi = lastMidi < 0 ? midi : lastMidi;
            CurveEdit.applyPen(analysis, from, fromMidi, frame, midi, params);
            lastMidi = midi;
        }
        lastFrame = frame;
        invalidate();
    }
}
