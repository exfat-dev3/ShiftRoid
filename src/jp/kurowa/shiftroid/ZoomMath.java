package jp.kurowa.shiftroid;

/**
 * ピンチズーム／パン／ホイールズームの計算（Android依存なし、テスト対象）。
 *
 * 表示状態は double[4] = {scrollTime(秒), topMidi, pxPerSec, pxPerSemi}。
 * 画面座標との対応は PitchView と同じ:
 *   x = gutter + (time - scrollTime) * pxPerSec
 *   y = ruler  + (topMidi - midi) * pxPerSemi
 * ピンチでは「前の中心の下にあった時間・音程が、新しい中心の下に来る」
 * ように補正するので、ズームとパン（2本指ドラッグ）が同時に行える。
 */
public class ZoomMath {
    // 時間軸: 全体表示（長い音声でも収まる）〜フレーム（約10ms）が見える程度
    public static final double MIN_PX_PER_SEC = 2.0;
    public static final double MAX_PX_PER_SEC = 4000.0;
    // 音程軸: 数オクターブ表示〜数半音表示
    public static final double MIN_PX_PER_SEMI = 4.0;
    public static final double MAX_PX_PER_SEMI = 120.0;

    public static double clampPxPerSec(double v) {
        if (!(v > 0)) return 120.0;
        return Math.max(MIN_PX_PER_SEC, Math.min(MAX_PX_PER_SEC, v));
    }

    public static double clampPxPerSemi(double v) {
        if (!(v > 0)) return 14.0;
        return Math.max(MIN_PX_PER_SEMI, Math.min(MAX_PX_PER_SEMI, v));
    }

    /**
     * 2本指の間隔変化からその軸のズーム倍率の変化率を求める。
     * 間隔が小さすぎる軸（ほぼ水平なピンチの縦軸など）はノイズになるので
     * 変化なし（1.0）を返す。
     */
    public static double axisFactor(double prevSpan, double curSpan, double minSpan) {
        if (prevSpan < minSpan || curSpan < minSpan) return 1.0;
        return curSpan / prevSpan;
    }

    /**
     * ピンチ1ステップ分の表示状態を返す。
     * prevMid の下にあった時間・音程が newMid の下に来るよう補正する
     * （中心が動かなければズーム中心固定、中心が動けばその分パン）。
     */
    public static double[] pinch(double[] state, double gutter, double ruler,
            double prevMidX, double prevMidY, double newMidX, double newMidY,
            double prevSpanX, double prevSpanY,
            double newSpanX, double newSpanY, double minSpan) {
        double scroll = state[0], top = state[1];
        double pxSec = clampPxPerSec(state[2]);
        double pxSemi = clampPxPerSemi(state[3]);
        // 前の中心の下にある時間・音程（アンカー）
        double anchorTime = scroll + (prevMidX - gutter) / pxSec;
        double anchorMidi = top - (prevMidY - ruler) / pxSemi;
        double newPxSec = clampPxPerSec(pxSec * axisFactor(prevSpanX, newSpanX, minSpan));
        double newPxSemi = clampPxPerSemi(pxSemi * axisFactor(prevSpanY, newSpanY, minSpan));
        double newScroll = anchorTime - (newMidX - gutter) / newPxSec;
        double newTop = anchorMidi + (newMidY - ruler) / newPxSemi;
        return new double[]{newScroll, newTop, newPxSec, newPxSemi};
    }

    /** 焦点（カーソル位置）を固定して倍率ズーム（マウスホイール用）。 */
    public static double[] zoomAt(double[] state, double gutter, double ruler,
            double focusX, double focusY, double factorX, double factorY) {
        double scroll = state[0], top = state[1];
        double pxSec = clampPxPerSec(state[2]);
        double pxSemi = clampPxPerSemi(state[3]);
        double anchorTime = scroll + (focusX - gutter) / pxSec;
        double anchorMidi = top - (focusY - ruler) / pxSemi;
        double newPxSec = clampPxPerSec(pxSec * (factorX > 0 ? factorX : 1.0));
        double newPxSemi = clampPxPerSemi(pxSemi * (factorY > 0 ? factorY : 1.0));
        double newScroll = anchorTime - (focusX - gutter) / newPxSec;
        double newTop = anchorMidi + (focusY - ruler) / newPxSemi;
        return new double[]{newScroll, newTop, newPxSec, newPxSemi};
    }

    /** ドラッグ量（px）だけ表示をパンする（内容が指についてくる向き）。 */
    public static double[] pan(double[] state, double dxPx, double dyPx) {
        double pxSec = clampPxPerSec(state[2]);
        double pxSemi = clampPxPerSemi(state[3]);
        return new double[]{
            state[0] - dxPx / pxSec,
            state[1] + dyPx / pxSemi,
            pxSec, pxSemi};
    }

    // ---- 画面座標変換（テストとPitchViewで共用） ----
    public static double xToTime(double[] s, double gutter, double x) {
        return s[0] + (x - gutter) / s[2];
    }
    public static double timeToX(double[] s, double gutter, double t) {
        return gutter + (t - s[0]) * s[2];
    }
    public static double yToMidi(double[] s, double ruler, double y) {
        return s[1] - (y - ruler) / s[3];
    }
    public static double midiToY(double[] s, double ruler, double m) {
        return ruler + (s[1] - m) * s[3];
    }
}
