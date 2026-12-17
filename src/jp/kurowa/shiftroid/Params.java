package jp.kurowa.shiftroid;

/** 変換パラメータ。純Java（デスクトップテスト対象）。 */
public class Params {
    public double pitchSemi = 0;      // 全体ピッチ -12..+12
    public double formantSemi = 0;    // フォルマント -12..+12
    public double stretch = 1.0;      // 長さ倍率 0.5..2.0
    public double vibDepthSemi = 0;   // ビブラート深さ 0..1 半音
    public double vibRateHz = 5.5;    // ビブラート速さ 3..8 Hz
    public double correction = 0;     // ピッチ補正 0..1

    public Params copy() {
        Params p = new Params();
        p.pitchSemi = pitchSemi; p.formantSemi = formantSemi; p.stretch = stretch;
        p.vibDepthSemi = vibDepthSemi; p.vibRateHz = vibRateHz; p.correction = correction;
        return p;
    }
    public boolean sameAs(Params o) {
        return o != null && pitchSemi == o.pitchSemi && formantSemi == o.formantSemi
            && stretch == o.stretch && vibDepthSemi == o.vibDepthSemi
            && vibRateHz == o.vibRateHz && correction == o.correction;
    }
}
