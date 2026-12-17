package jp.kurowa.shiftroid;

/** 進捗・キャンセル通知。純Java。 */
public interface Progress {
    /** @return false でキャンセル要求 */
    boolean onProgress(double fraction);
    Progress NONE = new Progress() {
        public boolean onProgress(double f) { return true; }
    };
}
