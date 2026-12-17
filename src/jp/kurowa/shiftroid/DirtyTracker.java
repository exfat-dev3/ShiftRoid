package jp.kurowa.shiftroid;

/**
 * 未保存編集（dirty）判定。純Java（デスクトップテスト対象）。
 *
 * 音声/プロジェクトの読み込み直後とプロジェクト保存直後は未編集。
 * カーブ編集・パラメータ変更・Undo/Redoで未保存になる。
 * 自動保存やWAV書き出しでは未保存は解消しない。
 */
public class DirtyTracker {
    private boolean dirty = false;
    private long seq = 0;   // 編集のたびに増える（保存中の追加編集検出用）

    public boolean isDirty() { return dirty; }
    public long seq() { return seq; }

    /** 編集が起きた。戻り値はこの編集時点のseq。 */
    public long markEdited() {
        dirty = true;
        return ++seq;
    }

    /** 読み込み直後・保存直後など、未編集の状態にする。 */
    public void markClean() { dirty = false; }

    /** 自動保存からの復元時など、保存されていたdirty状態を引き継ぐ。 */
    public void restore(boolean wasDirty) { dirty = wasDirty; }

    /** 破棄確認ダイアログが必要か（未保存編集があり、音声があるときだけ）。 */
    public boolean needsConfirm(boolean hasAudio) {
        return dirty && hasAudio;
    }

    /**
     * プロジェクト保存の完了時に呼ぶ。保存開始時点（savedSeq）から
     * 追加編集が無ければ未編集にし、あれば未保存のまま残す。
     */
    public boolean markSavedIfUnchanged(long savedSeq) {
        if (seq != savedSeq) return false;
        dirty = false;
        return true;
    }
}
