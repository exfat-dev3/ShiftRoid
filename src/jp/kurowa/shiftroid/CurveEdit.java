package jp.kurowa.shiftroid;

/**
 * 編集カーブ（内部値）と実効ピッチ（画面表示・実際の出力音程）の変換、
 * およびペン／直線／ピッチポイントのカーブ書き込み。純Java（デスクトップテスト対象）。
 *
 * 実効ピッチ = ピッチ補正(内部値) + 全体ピッチ + ビブラート
 * （Shifter.render もこの effectiveMidi を使う。ビブラートの位相は
 *   出力時刻 = 入力時刻×stretch）。
 *
 * 画面でなぞった位置は実効ピッチとして解釈し、内部値へ逆算して保存する。
 * これにより全体ピッチ適用中でも「指の位置＝出る音程」になり、
 * レンダリングで全体ピッチが二重に効くことはない。
 *
 * ピッチ補正は「滑らかなソフト補正」: 最寄り半音へ寄せるが、
 * 旧方式（m + (round(m)-m)*c）のような到達できない音程の隙間を作らない
 * 単調連続関数にしてある。旧方式だと補正を少しでも入れると実効ピッチが
 * 半音ごとに張り付いて、直線で引いたはずのカーブが階段状に見えた。
 * ソフト補正なら逆算が常に厳密に解けて、描いた直線は実効表示でも
 * レンダリングでも本当の斜め直線になる。
 */
public class CurveEdit {

    /**
     * ソフトピッチ補正: 最寄り半音へ強さ c (0..1) で寄せる単調連続関数。
     * 半音からのずれ d (-0.5..0.5) に対して
     *   g(d) = (1-c)*d + c * 0.5*sign(2d)*|2d|^3
     * c=1 でも半音のちょうど中間は中間のまま（隙間なし・逆算可能）で、
     * 半音付近は強く平らになる。
     */
    public static double correctMidi(double midi, double c) {
        if (c <= 0) return midi;
        if (c > 1) c = 1;
        double nearest = Math.round(midi);
        double d = midi - nearest;              // -0.5..0.5
        double u = 2 * d;                       // -1..1
        double soft = 0.5 * Math.signum(u) * Math.pow(Math.abs(u), 3);
        return nearest + (1 - c) * d + c * soft;
    }

    /** correctMidi の逆算（二分法。単調なので必ず解ける）。 */
    public static double uncorrectMidi(double corrected, double c) {
        if (c <= 0) return corrected;
        double lo = corrected - 1, hi = corrected + 1;
        for (int i = 0; i < 60; i++) {
            double mid = (lo + hi) / 2;
            if (correctMidi(mid, c) < corrected) lo = mid;
            else hi = mid;
        }
        return (lo + hi) / 2;
    }

    /** 内部編集値 → 実効ピッチ（MIDI）。tIn は入力音声の時刻（秒）。 */
    public static double effectiveMidi(double editedMidi, Params p, double tIn) {
        double midi = correctMidi(editedMidi, p.correction);
        midi += p.pitchSemi;
        if (p.vibDepthSemi > 0) {
            midi += p.vibDepthSemi * Math.sin(2 * Math.PI * p.vibRateHz * tIn * p.stretch);
        }
        return midi;
    }

    /** 実効ピッチ（画面上の音程）→ 内部編集値。effectiveMidi の逆算。 */
    public static double internalFromEffective(double effMidi, Params p, double tIn) {
        double midi = effMidi - p.pitchSemi;
        if (p.vibDepthSemi > 0) {
            midi -= p.vibDepthSemi * Math.sin(2 * Math.PI * p.vibRateHz * tIn * p.stretch);
        }
        return uncorrectMidi(midi, p.correction);
    }

    /**
     * ペン: fromFrame の実効音程 fromEff から toFrame の toEff まで線形補間して書き込む。
     * 有声フレームのみ。中間フレームは半音に丸めず連続値のまま。
     */
    public static void applyPen(Analysis a, int fromFrame, double fromEff,
                                int toFrame, double toEff, Params p) {
        int lo = Math.min(fromFrame, toFrame);
        int hi = Math.max(fromFrame, toFrame);
        for (int i = lo; i <= hi; i++) {
            if (i < 0 || i >= a.frames() || !a.voiced[i]) continue;
            double f = (toFrame == fromFrame) ? 1.0
                : (double) (i - fromFrame) / (toFrame - fromFrame);
            double eff = fromEff + (toEff - fromEff) * f;
            a.editedMidi[i] = (float) internalFromEffective(eff, p, a.frameTime(i));
        }
    }

    /**
     * 直線: 始点フレーム f0・実効音程 eff0 から終点 f1・eff1 へ、
     * MIDI音程で線形に置き換える。有声フレームのみ、無声は不変。
     * スナップで吸着するのは始点・終点だけ（呼び出し側で丸める）で、
     * 中間フレームは連続値で補間するので階段状にならない。
     * 逆向きドラッグ（f1 < f0）でも同じ結果になる。
     */
    public static void applyLine(Analysis a, int f0, double eff0,
                                 int f1, double eff1, Params p) {
        applyPen(a, f0, eff0, f1, eff1, p);
    }

    // ---------- ピッチポイント（v1.3: ベジェハンドル） ----------

    private static void sortPoints(java.util.List<PitchPoint> points) {
        java.util.Collections.sort(points, new java.util.Comparator<PitchPoint>() {
            public int compare(PitchPoint x, PitchPoint y) {
                return x.frame < y.frame ? -1 : (x.frame > y.frame ? 1 : 0);
            }
        });
    }

    /**
     * ハンドル dx の上限（フレーム数）。
     * 左右対称ハンドルなので、近い側の隣の点までの距離の半分まで。
     * これで区間両端の制御点が交差せず、ベジェの x が単調になる
     * （時間方向に逆行・ループしない）。隣がいなければ 60 フレーム。
     */
    public static double handleLimit(java.util.List<PitchPoint> points, PitchPoint pt) {
        int idx = points.indexOf(pt);
        double limit = 60;
        boolean has = false;
        if (idx > 0) {
            limit = Math.min(has ? limit : Double.MAX_VALUE,
                (pt.frame - points.get(idx - 1).frame) / 2.0);
            has = true;
        }
        if (idx >= 0 && idx + 1 < points.size()) {
            limit = Math.min(has ? limit : Double.MAX_VALUE,
                (points.get(idx + 1).frame - pt.frame) / 2.0);
            has = true;
        }
        return has ? Math.max(0, limit) : 60;
    }

    /** ハンドル端の音程が表示音域（24..96）に収まるよう dy をクランプする。 */
    private static double clampHandleDy(PitchPoint pt, double dy) {
        double maxAbs = Math.min(pt.midi - 24, 96 - pt.midi);
        if (maxAbs < 0) maxAbs = 0;
        return Math.max(-maxAbs, Math.min(maxAbs, dy));
    }

    /**
     * 自動ハンドルの再計算と手動ハンドルのクランプ。
     * 点の追加・移動・削除・読み込みのたびに呼ぶ。
     * 自動ハンドルは Catmull-Rom 相当（隣同士を結ぶ傾きの 1/6、
     * 端の点は隣との差の 1/3）で、dx が上限を超えたら方向を保って縮める。
     * 手動ハンドルは値を保持し、隣が近づいて上限を超えた分だけ縮める。
     */
    public static void refreshHandles(java.util.List<PitchPoint> points) {
        if (points == null) return;
        sortPoints(points);
        for (int i = 0; i < points.size(); i++) {
            PitchPoint pt = points.get(i);
            if (!pt.smooth) continue;
            double limit = handleLimit(points, pt);
            if (!pt.manualHandle) {
                PitchPoint prev = i > 0 ? points.get(i - 1) : null;
                PitchPoint next = i + 1 < points.size() ? points.get(i + 1) : null;
                double dx, dy;
                if (prev != null && next != null) {
                    dx = (next.frame - prev.frame) / 6.0;
                    dy = (next.midi - prev.midi) / 6.0;
                } else if (next != null) {
                    dx = (next.frame - pt.frame) / 3.0;
                    dy = (next.midi - pt.midi) / 3.0;
                } else if (prev != null) {
                    dx = (pt.frame - prev.frame) / 3.0;
                    dy = (pt.midi - prev.midi) / 3.0;
                } else {
                    dx = 15;
                    dy = 0;
                }
                if (dx > limit && dx > 0) {
                    dy *= limit / dx;
                    dx = limit;
                }
                pt.handleDx = Math.max(0, dx);
                pt.handleDy = clampHandleDy(pt, dy);
            } else {
                if (pt.handleDx > limit && pt.handleDx > 0) {
                    pt.handleDy *= limit / pt.handleDx;
                    pt.handleDx = limit;
                }
                if (pt.handleDx < 0) pt.handleDx = 0;
                pt.handleDy = clampHandleDy(pt, pt.handleDy);
            }
        }
    }

    public static void refreshHandles(Analysis a) {
        if (a != null) refreshHandles(a.points);
    }

    /**
     * 点 a→b の区間で、フレーム x における内部MIDI（3次ベジェ補間）。
     * 制御点は a＋右ハンドルと b＋左ハンドル。コーナーの点は
     * ハンドルなし（制御点＝点自身）として扱うので、両端コーナーなら
     * 従来の直線補間と一致する。x(t) は単調なので二分法で t を解く。
     */
    public static double segmentMidi(PitchPoint a, PitchPoint b, double x) {
        if (b.frame <= a.frame) return b.midi;
        if (x <= a.frame) return a.midi;
        if (x >= b.frame) return b.midi;
        double seg = b.frame - a.frame;
        double dxA = a.smooth ? clamp(a.handleDx, 0, seg / 2) : 0;
        double dyA = a.smooth ? a.handleDy : 0;
        double dxB = b.smooth ? clamp(b.handleDx, 0, seg / 2) : 0;
        double dyB = b.smooth ? b.handleDy : 0;
        double x0 = a.frame, x1 = a.frame + dxA;
        double x2 = b.frame - dxB, x3 = b.frame;
        double y0 = a.midi, y1 = a.midi + dyA;
        double y2 = b.midi - dyB, y3 = b.midi;
        double lo = 0, hi = 1;
        for (int i = 0; i < 50; i++) {
            double t = (lo + hi) / 2;
            double u = 1 - t;
            double bx = u * u * u * x0 + 3 * u * u * t * x1
                + 3 * u * t * t * x2 + t * t * t * x3;
            if (bx < x) lo = t;
            else hi = t;
        }
        double t = (lo + hi) / 2;
        double u = 1 - t;
        return u * u * u * y0 + 3 * u * u * t * y1
            + 3 * u * t * t * y2 + t * t * t * y3;
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /**
     * 点を追加する（effMidi は画面上の実効ピッチ。スナップ済みの値を渡す）。
     * 新しい点はスムーズで、自動ハンドルが付く。
     * 同じフレームに既に点があればその点の音程を置き換える（種別は保持）。
     */
    public static PitchPoint addPoint(Analysis a, int frame, double effMidi, Params p) {
        frame = Math.max(0, Math.min(a.frames() - 1, frame));
        double internal = internalFromEffective(effMidi, p, a.frameTime(frame));
        for (PitchPoint pt : a.points) {
            if (pt.frame == frame) {
                pt.midi = internal;
                refreshHandles(a.points);
                return pt;
            }
        }
        PitchPoint pt = new PitchPoint(frame, internal);
        pt.smooth = true;
        a.points.add(pt);
        refreshHandles(a.points);
        return pt;
    }

    /** 点を移動する（effMidi は実効ピッチ）。並び順と自動ハンドルも保つ。 */
    public static void movePoint(Analysis a, PitchPoint pt, int frame,
                                 double effMidi, Params p) {
        frame = Math.max(0, Math.min(a.frames() - 1, frame));
        pt.frame = frame;
        pt.midi = internalFromEffective(effMidi, p, a.frameTime(frame));
        refreshHandles(a.points);
    }

    public static void removePoint(Analysis a, PitchPoint pt) {
        a.points.remove(pt);
        refreshHandles(a.points);
    }

    /** フレーム範囲 [lo,hi] にある点を消す（リセット筆用）。消した数を返す。 */
    public static int removePointsInRange(Analysis a, int lo, int hi) {
        int removed = 0;
        for (int i = a.points.size() - 1; i >= 0; i--) {
            int f = a.points.get(i).frame;
            if (f >= lo && f <= hi) {
                a.points.remove(i);
                removed++;
            }
        }
        if (removed > 0) refreshHandles(a.points);
        return removed;
    }

    /**
     * スムーズ（ハンドルあり）⇔コーナー（ハンドルなし）を切り替える。
     * コーナーからスムーズに戻すとき、手動ハンドルがあればその値を復活させ、
     * なければ自動ハンドルを付ける。切り替え後の smooth を返す。
     */
    public static boolean toggleSmooth(Analysis a, PitchPoint pt) {
        pt.smooth = !pt.smooth;
        refreshHandles(a.points);
        return pt.smooth;
    }

    /**
     * ハンドルを手動で設定する。dx は右ハンドルのフレーム数（0以上、
     * 隣の点までの距離の半分以内にクランプ）、dy は半音オフセット
     * （表示音域内にクランプ）。左右対称に反対側も連動する。
     */
    public static void setHandle(Analysis a, PitchPoint pt, double dx, double dy) {
        pt.smooth = true;
        pt.manualHandle = true;
        pt.handleDx = clamp(dx, 0, handleLimit(a.points, pt));
        pt.handleDy = clampHandleDy(pt, dy);
    }

    /**
     * 点の補間を編集カーブへ焼き込んで点を消す。
     * ペン／直線で描き直す前に呼ぶことで、点の下に隠れて
     * 編集が見えなくなる矛盾を防ぐ（Undoは呼び出し側で積む）。
     */
    public static void bakePoints(Analysis a) {
        if (a.points.size() >= 2) {
            int lo = a.points.get(0).frame;
            int hi = a.points.get(a.points.size() - 1).frame;
            for (int i = Math.max(0, lo); i <= Math.min(a.frames() - 1, hi); i++) {
                if (a.voiced[i]) a.editedMidi[i] = (float) a.editedAtFrame(i);
            }
        }
        a.points.clear();
    }
}
