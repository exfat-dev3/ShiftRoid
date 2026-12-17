package jp.kurowa.shiftroid;

/**
 * ピッチポイント（ピッチポイントモードの制御点）。純Java。
 * midi は内部編集値（全体ピッチ等を適用する前の値）で保持する。
 * 画面表示・配置時は CurveEdit で実効ピッチと相互変換するので、
 * 全体ピッチを動かすと点もカーブと一緒に動く。
 *
 * v1.3: ベジェハンドル。smooth な点は左右対称の方向線を持ち、
 * 右ハンドルは (frame+handleDx, midi+handleDy)、
 * 左ハンドルは (frame-handleDx, midi-handleDy) が制御点になる。
 * 点間は3次ベジェ曲線で補間する（CurveEdit.segmentMidi）。
 * smooth=false（コーナー）の点はハンドルなしで直線的につながる。
 * manualHandle=false の自動ハンドルは隣の点との位置関係から
 * Catmull-Rom 相当で自動計算され、点の追加・移動・削除で再計算される。
 * 手動でハンドルを引いた点（manualHandle=true）は値を保持する。
 */
public class PitchPoint {
    public int frame;
    public double midi;   // 内部編集値

    /** true=スムーズ（ハンドルあり）/ false=コーナー（ハンドルなし） */
    public boolean smooth = false;
    /** true=手動で引いたハンドル（保持する）/ false=自動計算 */
    public boolean manualHandle = false;
    /** 右ハンドルの横オフセット（フレーム数、0以上） */
    public double handleDx = 0;
    /** 右ハンドルの縦オフセット（半音） */
    public double handleDy = 0;

    public PitchPoint(int frame, double midi) {
        this.frame = frame;
        this.midi = midi;
    }

    public PitchPoint copy() {
        PitchPoint p = new PitchPoint(frame, midi);
        p.smooth = smooth;
        p.manualHandle = manualHandle;
        p.handleDx = handleDx;
        p.handleDy = handleDy;
        return p;
    }

    public static java.util.ArrayList<PitchPoint> copyList(java.util.List<PitchPoint> src) {
        java.util.ArrayList<PitchPoint> out = new java.util.ArrayList<PitchPoint>();
        if (src != null) for (PitchPoint p : src) out.add(p.copy());
        return out;
    }
}
