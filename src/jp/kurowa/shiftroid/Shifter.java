package jp.kurowa.shiftroid;

/**
 * TD-PSOLA 合成エンジン。純Java。
 * - ピッチ: グレイン（元周期の2倍長）を目標周期間隔で重ねる
 * - フォルマント: グレイン内をリサンプリングして読み、ピッチと独立に包絡を動かす
 * - 長さ: 出力時刻→入力時刻の対応を stretch で伸縮する
 * - 無声区間: 固定長グレインを50%重ねて素通し寄りにする（子音を壊さない）
 */
public class Shifter {

    /** キャンセルされた場合は null を返す。 */
    public static float[] render(float[] in, Analysis a, Params p, Progress prog) {
        if (prog == null) prog = Progress.NONE;
        int sr = a.sampleRate;
        int outLen = Math.max(1, (int) Math.round(in.length * p.stretch));
        float[] out = new float[outLen];
        double formantRatio = Math.pow(2.0, p.formantSemi / 12.0);

        // フォルマント変換は2段方式:
        // (1) 全体をリサンプルしてピッチとフォルマントを一緒に動かし
        // (2) PSOLAでピッチだけ目標に戻す（包絡だけが動いた状態になる）
        float[] src = (Math.abs(p.formantSemi) < 0.01) ? in : resample(in, formantRatio);
        // 元音の時刻t → src内のサンプル位置 = t * sr / formantRatio

        // ---- ピッチマーク生成（src上） ----
        java.util.ArrayList<Integer> marks = new java.util.ArrayList<Integer>();
        double pos = 0;
        while (pos < src.length) {
            double t = pos * formantRatio / sr; // 元音の時刻
            if (a.voicedAt(t) && !Double.isNaN(a.origMidiAt(t))) {
                double period = sr / (Pitch.midiToFreq(a.origMidiAt(t)) * formantRatio);
                int aligned = alignToPeak(src, (int) Math.round(pos), (int) (period / 3));
                marks.add(aligned);
                pos = aligned + period;
            } else {
                marks.add((int) Math.round(pos));
                pos += Math.max(64, sr / 200 / formantRatio); // 無声は約5ms間隔
            }
        }
        if (marks.isEmpty()) marks.add(0);
        int[] markArr = new int[marks.size()];
        for (int i = 0; i < markArr.length; i++) markArr[i] = marks.get(i);

        int unvoicedGrain = Math.max(256, (int) Math.round(1024.0 * sr / 44100.0));
        int markIdx = 0;
        double outPos = 0;
        long iter = 0;
        while (outPos < outLen) {
            double tOut = outPos / sr;
            double tIn = tOut / p.stretch;
            double srcPos = tIn * sr / formantRatio;
            while (markIdx + 1 < markArr.length
                    && Math.abs(markArr[markIdx + 1] - srcPos) <= Math.abs(markArr[markIdx] - srcPos)) {
                markIdx++;
            }
            int mark = markArr[markIdx];

            double origMidi = a.origMidiAt(tIn);
            double editedMidi = a.editedMidiAt(tIn);
            boolean voiced = a.voicedAt(tIn) && !Double.isNaN(origMidi) && !Double.isNaN(editedMidi);

            int grainLen;
            double step;
            double scale;
            if (voiced) {
                // 実効ピッチは表示と共通の計算（ソフト補正＋全体ピッチ＋ビブラート）。
                // editedMidi はピッチポイント補間込み。tIn×stretch = tOut。
                double midi = CurveEdit.effectiveMidi(editedMidi, p, tIn);
                double srcPeriod = sr / (Pitch.midiToFreq(origMidi) * formantRatio);
                double dstPeriod = sr / Pitch.midiToFreq(midi);
                grainLen = Math.max(64, (int) Math.round(2 * srcPeriod));
                step = Math.max(16, dstPeriod);
                scale = Math.min(1.0, dstPeriod / srcPeriod);
            } else {
                grainLen = unvoicedGrain;
                step = unvoicedGrain / 2.0;
                scale = 1.0;
            }

            int half = grainLen / 2;
            int center = (int) Math.round(outPos);
            for (int d = -half; d < half; d++) {
                int oi = center + d;
                if (oi < 0 || oi >= outLen) continue;
                double w = 0.5 - 0.5 * Math.cos(2 * Math.PI * (d + half) / grainLen);
                out[oi] += (float) (scale * w * sampleAt(src, mark + d));
            }
            outPos += step;
            if ((++iter & 255) == 0 && !prog.onProgress(Math.min(1.0, outPos / outLen))) {
                return null;
            }
        }

        // ピークが大きすぎる場合だけ全体を下げる
        float peak = 0;
        for (float v : out) peak = Math.max(peak, Math.abs(v));
        if (peak > 0.98f) {
            float g = 0.98f / peak;
            for (int i = 0; i < out.length; i++) out[i] *= g;
        }
        prog.onProgress(1.0);
        return out;
    }

    /** ratio倍速リサンプル（ピッチとフォルマントが一緒にratio倍になる）。 */
    static float[] resample(float[] in, double ratio) {
        float[] filtered = in;
        if (ratio > 1.05) {
            // 折り返し防止の簡易ローパス（移動平均）
            int w = Math.max(2, (int) Math.round(ratio));
            filtered = new float[in.length];
            double sum = 0;
            for (int i = 0; i < in.length; i++) {
                sum += in[i];
                if (i - w >= 0) sum -= in[i - w];
                filtered[i] = (float) (sum / Math.min(i + 1, w));
            }
        }
        int n = Math.max(1, (int) Math.round(in.length / ratio));
        float[] out = new float[n];
        for (int i = 0; i < n; i++) out[i] = (float) sampleAt(filtered, i * ratio);
        return out;
    }

    private static int alignToPeak(float[] in, int pos, int radius) {
        // 正のピークにそろえる（絶対値だと正負ピークを交互に拾って周期が倍になる）
        int best = Math.max(0, Math.min(in.length - 1, pos));
        float bestVal = in[best];
        int s = Math.max(0, pos - radius);
        int e = Math.min(in.length - 1, pos + radius);
        for (int i = s; i <= e; i++) {
            if (in[i] > bestVal) { bestVal = in[i]; best = i; }
        }
        return best;
    }

    private static double sampleAt(float[] in, double idx) {
        if (idx < 0 || idx >= in.length - 1) {
            if (idx < -1 || idx > in.length) return 0;
            int i = (int) Math.round(idx);
            return (i >= 0 && i < in.length) ? in[i] : 0;
        }
        int i = (int) Math.floor(idx);
        double f = idx - i;
        return in[i] * (1 - f) + in[i + 1] * f;
    }
}
