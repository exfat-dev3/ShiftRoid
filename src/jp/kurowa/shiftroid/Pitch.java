package jp.kurowa.shiftroid;

/**
 * F0検出（正規化自己相関＋オクターブ誤り対策）と合成母音生成（テスト用）。純Java。
 * 解析は実効サンプリング周波数 約22kHz に落として行う。
 */
public class Pitch {
    public static final double MIN_F0 = 50.0;
    public static final double MAX_F0 = 1000.0;

    public static double midiToFreq(double midi) {
        return 440.0 * Math.pow(2.0, (midi - 69.0) / 12.0);
    }
    public static double freqToMidi(double freq) {
        return 69.0 + 12.0 * (Math.log(freq / 440.0) / Math.log(2.0));
    }

    /** 単一区間のF0推定。無声ならNaN。テスト・検証用にも使う。 */
    public static double estimateF0(float[] x, int sr) {
        int ds = Math.max(1, (int) Math.round(sr / 22050.0));
        float[] d = downsample(x, ds);
        double esr = (double) sr / ds;
        int win = Math.min(d.length, 2048);
        if (win < 256) return Double.NaN;
        int start = Math.max(0, (d.length - win) / 2);
        double[] r = new double[2];
        double f0 = frameF0(d, start, win, esr, r);
        return f0;
    }

    public static Analysis analyze(float[] x, int sr, Progress prog) {
        if (prog == null) prog = Progress.NONE;
        Analysis a = new Analysis();
        a.sampleRate = sr;
        a.hop = Math.max(64, sr / 100); // 約10ms
        int frames = Math.max(1, x.length / a.hop);
        a.origMidi = new float[frames];
        a.editedMidi = new float[frames];
        a.voiced = new boolean[frames];
        a.rms = new float[frames];
        a.confidence = new float[frames];

        int ds = Math.max(1, (int) Math.round(sr / 22050.0));
        float[] d = downsample(x, ds);
        double esr = (double) sr / ds;
        int win = 1024; // 実効22kHzで約46ms
        double[] conf = new double[1];

        // 全体RMS（無声判定の基準）
        double totalRms = 0;
        for (float v : x) totalRms += (double) v * v;
        totalRms = x.length > 0 ? Math.sqrt(totalRms / x.length) : 0;
        double rmsGate = Math.max(0.004, totalRms * 0.08);

        for (int i = 0; i < frames; i++) {
            int center = i * a.hop;
            // フレームRMS（元サンプルで計算）
            int s0 = Math.max(0, center - a.hop / 2);
            int s1 = Math.min(x.length, center + a.hop / 2);
            double e = 0;
            for (int j = s0; j < s1; j++) e += (double) x[j] * x[j];
            a.rms[i] = (float) (s1 > s0 ? Math.sqrt(e / (s1 - s0)) : 0);

            int dc = center / ds;
            int start = dc - win / 2;
            double f0 = frameF0(d, start, win, esr, conf);
            boolean v = !Double.isNaN(f0) && conf[0] > 0.55 && a.rms[i] > rmsGate;
            a.confidence[i] = (float) Math.max(0, Math.min(1, conf[0]));
            a.voiced[i] = v;
            a.origMidi[i] = v ? (float) freqToMidi(f0) : Float.NaN;
            if ((i & 31) == 0 && !prog.onProgress((double) i / frames)) {
                // キャンセル時は残りを無声として返す（呼び出し側が破棄する）
                for (int k = i + 1; k < frames; k++) a.origMidi[k] = Float.NaN;
                break;
            }
        }
        medianFilter(a);
        fillShortGaps(a);
        a.resetEdited();
        prog.onProgress(1.0);
        return a;
    }

    private static void medianFilter(Analysis a) {
        float[] src = a.origMidi.clone();
        int n = src.length;
        float[] buf = new float[5];
        for (int i = 0; i < n; i++) {
            if (!a.voiced[i]) continue;
            int c = 0;
            for (int k = -2; k <= 2; k++) {
                int j = i + k;
                if (j >= 0 && j < n && a.voiced[j] && !Float.isNaN(src[j])) buf[c++] = src[j];
            }
            if (c >= 3) {
                java.util.Arrays.sort(buf, 0, c);
                a.origMidi[i] = buf[c / 2];
            }
        }
    }

    /** 30ms以下の無声ギャップは有声として補間する（子音の前後でカーブが切れすぎないように）。 */
    private static void fillShortGaps(Analysis a) {
        int n = a.frames();
        int i = 0;
        while (i < n) {
            if (a.voiced[i]) { i++; continue; }
            int j = i;
            while (j < n && !a.voiced[j]) j++;
            int gap = j - i;
            if (gap <= 3 && i > 0 && j < n && a.voiced[i - 1] && a.voiced[j]) {
                for (int k = i; k < j; k++) {
                    double f = (double) (k - i + 1) / (gap + 1);
                    a.origMidi[k] = (float) (a.origMidi[i - 1] + (a.origMidi[j] - a.origMidi[i - 1]) * f);
                    a.voiced[k] = true;
                }
            }
            i = j;
        }
    }

    private static float[] downsample(float[] x, int ds) {
        if (ds <= 1) return x;
        int n = x.length / ds;
        float[] d = new float[n];
        for (int i = 0; i < n; i++) {
            double s = 0;
            for (int k = 0; k < ds; k++) s += x[i * ds + k];
            d[i] = (float) (s / ds);
        }
        return d;
    }

    /**
     * 正規化自己相関でF0を求める。
     * conf[0] にピークの相関値（0..1）を入れる。無声はNaN。
     */
    static double frameF0(float[] d, int start, int win, double esr, double[] conf) {
        int minLag = Math.max(2, (int) (esr / MAX_F0));
        int maxLag = Math.min(win - 2, (int) (esr / MIN_F0));
        if (maxLag <= minLag) { conf[0] = 0; return Double.NaN; }
        // 区間を切り出し（範囲外は0）、平均除去
        float[] seg = new float[win];
        double mean = 0;
        for (int i = 0; i < win; i++) {
            int idx = start + i;
            seg[i] = (idx >= 0 && idx < d.length) ? d[idx] : 0f;
            mean += seg[i];
        }
        mean /= win;
        double energy = 0;
        for (int i = 0; i < win; i++) { seg[i] -= (float) mean; energy += (double) seg[i] * seg[i]; }
        if (energy < 1e-9) { conf[0] = 0; return Double.NaN; }

        // 累積エネルギー（正規化用）
        double[] prefix = new double[win + 1];
        for (int i = 0; i < win; i++) prefix[i + 1] = prefix[i] + (double) seg[i] * seg[i];

        double[] corr = new double[maxLag + 2];
        double best = -1; int bestLag = -1;
        for (int lag = minLag; lag <= maxLag; lag++) {
            double num = 0;
            int m = win - lag;
            for (int i = 0; i < m; i++) num += (double) seg[i] * seg[i + lag];
            double e1 = prefix[m];
            double e2 = prefix[win] - prefix[lag];
            double den = Math.sqrt(Math.max(1e-12, e1 * e2));
            corr[lag] = num / den;
            if (corr[lag] > best) { best = corr[lag]; bestLag = lag; }
        }
        if (bestLag < 0) { conf[0] = 0; return Double.NaN; }

        // オクターブ誤り対策: 最大ピークの95%以上ある、より小さいラグのピークを選ぶ
        int chosen = bestLag;
        for (int lag = minLag + 1; lag < bestLag; lag++) {
            if (corr[lag] >= best * 0.95 && corr[lag] >= corr[lag - 1] && corr[lag] >= corr[lag + 1]) {
                chosen = lag;
                break;
            }
        }
        conf[0] = corr[chosen];

        // 放物線補間
        double shift = 0;
        if (chosen > minLag && chosen < maxLag) {
            double y0 = corr[chosen - 1], y1 = corr[chosen], y2 = corr[chosen + 1];
            double den = y0 - 2 * y1 + y2;
            if (Math.abs(den) > 1e-12) shift = 0.5 * (y0 - y2) / den;
            if (shift > 1) shift = 1; if (shift < -1) shift = -1;
        }
        return esr / (chosen + shift);
    }

    // ---------- 合成母音（エンジンテスト・デスクトップテスト用） ----------

    /** フォルマント重み付き倍音合成（/a/ 寄り）。 */
    static double vowelSample(double phase, double f0) {
        double[] formants = {730, 1090, 2440};
        double[] widths = {90, 120, 200};
        double sum = 0, norm = 0;
        for (int h = 1; h <= 40; h++) {
            double f = f0 * h;
            if (f > 9000) break;
            double amp = 0.15 / h;
            for (int k = 0; k < formants.length; k++) {
                double d = (f - formants[k]) / widths[k];
                amp += Math.exp(-d * d) / (k + 1.5);
            }
            sum += amp * Math.sin(phase * h);
            norm += amp;
        }
        return norm > 0 ? sum / norm * 1.6 : 0;
    }

    /** テスト用: 一定ピッチの合成母音。 */
    public static float[] synthVowel(double f0, double seconds, int sr) {
        int n = (int) (seconds * sr);
        float[] out = new float[n];
        double phase = 0;
        for (int i = 0; i < n; i++) {
            phase += 2 * Math.PI * f0 / sr;
            double t = (double) i / sr;
            double env = Math.min(1, t / 0.02) * Math.min(1, (seconds - t) / 0.02);
            out[i] = (float) (0.6 * env * vowelSample(phase, f0));
        }
        return out;
    }
}
