package jp.kurowa.shiftroid;

/** フレーム単位のピッチ解析結果。純Java。 */
public class Analysis {
    public int sampleRate;
    public int hop;               // フレーム間隔（サンプル）
    public float[] origMidi;      // 元ピッチ（MIDIノート番号、無声はNaN）
    public float[] editedMidi;    // 編集後ピッチ（同上、ピッチポイントの下地）
    public boolean[] voiced;
    public float[] rms;
    public float[] confidence;    // ピッチ検出の信頼度 0..1（開発者表示用、旧データでは0）
    /** ピッチポイント（フレーム順）。2つ以上ある区間は点同士のベジェ補間が優先される。 */
    public java.util.ArrayList<PitchPoint> points = new java.util.ArrayList<PitchPoint>();

    public int frames() { return origMidi.length; }
    public double frameTime(int i) { return (double) i * hop / sampleRate; }
    public double duration(int sampleCount) { return (double) sampleCount / sampleRate; }

    public int voicedCount() {
        int n = 0; for (boolean v : voiced) if (v) n++; return n;
    }
    public void resetEdited() {
        System.arraycopy(origMidi, 0, editedMidi, 0, origMidi.length);
    }

    /**
     * フレーム i の編集後MIDI（内部値）。
     * ピッチポイントが2つ以上あり i が最初〜最後の点の区間内なら、
     * 点同士を3次ベジェ補間した値（両端コーナーなら直線補間と一致）。
     * 区間外・点が1つ以下・無声フレームは下地カーブのまま。
     */
    public double editedAtFrame(int i) {
        if (i < 0 || i >= frames()) return Double.NaN;
        if (!voiced[i] || points == null || points.size() < 2) return editedMidi[i];
        PitchPoint first = points.get(0);
        PitchPoint last = points.get(points.size() - 1);
        if (i < first.frame || i > last.frame) return editedMidi[i];
        for (int k = 0; k + 1 < points.size(); k++) {
            PitchPoint a = points.get(k), b = points.get(k + 1);
            if (i >= a.frame && i <= b.frame) {
                return CurveEdit.segmentMidi(a, b, i);
            }
        }
        return editedMidi[i];
    }

    /** 時刻t(秒)における編集後MIDI（ピッチポイント補間込み、線形補間）。無声付近はNaN。 */
    public double editedMidiAt(double t) {
        if (frames() == 0) return Double.NaN;
        double pos = t * sampleRate / hop;
        int i = (int) Math.floor(pos);
        if (i < 0) i = 0;
        if (i >= frames() - 1) return editedAtFrame(frames() - 1);
        double a = editedAtFrame(i), b = editedAtFrame(i + 1);
        if (Double.isNaN(a) && Double.isNaN(b)) return Double.NaN;
        if (Double.isNaN(a)) return b;
        if (Double.isNaN(b)) return a;
        double frac = pos - i;
        return a + (b - a) * frac;
    }
    public double origMidiAt(double t) { return midiAt(origMidi, t); }

    private double midiAt(float[] curve, double t) {
        if (curve.length == 0) return Double.NaN;
        double pos = t * sampleRate / hop;
        int i = (int) Math.floor(pos);
        if (i < 0) i = 0;
        if (i >= curve.length - 1) {
            float v = curve[curve.length - 1];
            return Float.isNaN(v) ? Double.NaN : v;
        }
        float a = curve[i], b = curve[i + 1];
        if (Float.isNaN(a) && Float.isNaN(b)) return Double.NaN;
        if (Float.isNaN(a)) return b;
        if (Float.isNaN(b)) return a;
        double frac = pos - i;
        return a + (b - a) * frac;
    }
    public boolean voicedAt(double t) {
        if (voiced.length == 0) return false;
        int i = (int) Math.round(t * sampleRate / hop);
        if (i < 0) i = 0;
        if (i >= voiced.length) i = voiced.length - 1;
        return voiced[i];
    }
}
