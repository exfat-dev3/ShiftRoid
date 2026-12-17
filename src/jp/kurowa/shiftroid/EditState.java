package jp.kurowa.shiftroid;

/**
 * Undo/Redo 1件分の編集状態（編集カーブ＋ピッチポイント）。純Java。
 * カーブと点をセットで戻せるようにするための入れ物。
 */
public class EditState {
    public float[] curve;
    public java.util.ArrayList<PitchPoint> points = new java.util.ArrayList<PitchPoint>();

    public EditState() { }

    public EditState(float[] curve, java.util.List<PitchPoint> points) {
        this.curve = curve != null ? curve.clone() : null;
        this.points = PitchPoint.copyList(points);
    }

    /** 現在の解析状態をスナップショットする。 */
    public static EditState capture(Analysis a) {
        return new EditState(a.editedMidi, a.points);
    }

    /** スナップショットを解析状態へ戻す（参照を共有しないよう複製する）。 */
    public void applyTo(Analysis a) {
        if (curve != null && curve.length == a.editedMidi.length) {
            a.editedMidi = curve.clone();
        }
        a.points = PitchPoint.copyList(points);
        // 自動ハンドル再計算＋手動ハンドルのクランプ（旧形式の点はコーナーのまま）
        CurveEdit.refreshHandles(a.points);
    }

    public EditState copy() { return new EditState(curve, points); }
}
