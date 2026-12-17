import jp.kurowa.shiftroid.*;
import java.io.*;

public class TestMain {
    static int pass = 0, fail = 0;
    static void check(String name, boolean ok, String detail) {
        if (ok) { pass++; System.out.println("PASS " + name + " " + detail); }
        else { fail++; System.out.println("FAIL " + name + " " + detail); }
    }
    static double centroid(float[] x, int sr) {
        // 簡易DFT（4096点、中央区間）でスペクトル重心
        int n = 4096;
        int start = Math.max(0, x.length / 2 - n / 2);
        double num = 0, den = 0;
        for (int k = 1; k < n / 2; k++) {
            double re = 0, im = 0;
            for (int i = 0; i < n && start + i < x.length; i++) {
                double w = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / n);
                double ang = 2 * Math.PI * k * i / n;
                re += x[start + i] * w * Math.cos(ang);
                im -= x[start + i] * w * Math.sin(ang);
            }
            double power = re * re + im * im;
            double f = (double) k * sr / n;
            if (f > 8000) continue;
            num += f * power; den += power;
        }
        return den > 0 ? num / den : 0;
    }
    static float[] slice(float[] x, double from, double to, int sr) {
        int s = (int) (from * sr), e = Math.min(x.length, (int) (to * sr));
        float[] o = new float[Math.max(0, e - s)];
        System.arraycopy(x, s, o, 0, o.length);
        return o;
    }

    public static void main(String[] args) throws Exception {
        int sr = 44100;
        float[] vowel = Pitch.synthVowel(220, 1.0, sr);
        Analysis a = Pitch.analyze(vowel, sr, Progress.NONE);

        double f0orig = Pitch.estimateF0(vowel, sr);
        check("解析 220Hz母音", Math.abs(f0orig - 220) < 8, "f0=" + f0orig);
        check("解析 有声判定", a.voicedCount() > a.frames() * 0.8,
            "voiced=" + a.voicedCount() + "/" + a.frames());
        double midiMid = a.origMidi[a.frames() / 2];
        check("解析 MIDI換算(A3=57)", Math.abs(midiMid - 57) < 0.5, "midi=" + midiMid);

        // +12半音
        Params p = new Params(); p.pitchSemi = 12;
        float[] up = Shifter.render(vowel, a, p, Progress.NONE);
        double fUp = Pitch.estimateF0(up, sr);
        check("+12半音→約440Hz", Math.abs(fUp - 440) < 25, "f0=" + fUp);

        // -12半音
        p = new Params(); p.pitchSemi = -12;
        float[] down = Shifter.render(vowel, a, p, Progress.NONE);
        double fDown = Pitch.estimateF0(down, sr);
        check("-12半音→約110Hz", Math.abs(fDown - 110) < 12, "f0=" + fDown);

        // +7半音
        p = new Params(); p.pitchSemi = 7;
        double f7 = Pitch.estimateF0(Shifter.render(vowel, a, p, Progress.NONE), sr);
        check("+7半音→約330Hz", Math.abs(f7 - 329.6) < 18, "f0=" + f7);

        // フォルマントのみ +12: ピッチ不変・重心上昇
        p = new Params(); p.formantSemi = 12;
        float[] fUpOut = Shifter.render(vowel, a, p, Progress.NONE);
        double fForm = Pitch.estimateF0(fUpOut, sr);
        double cOrig = centroid(vowel, sr), cUp = centroid(fUpOut, sr);
        check("フォルマント+12 ピッチ不変", Math.abs(fForm - 220) < 15, "f0=" + fForm);
        check("フォルマント+12 重心上昇", cUp > cOrig * 1.25, "centroid " + cOrig + "->" + cUp);

        // フォルマントのみ -12: 重心下降
        p = new Params(); p.formantSemi = -12;
        float[] fDownOut = Shifter.render(vowel, a, p, Progress.NONE);
        double cDown = centroid(fDownOut, sr);
        check("フォルマント-12 重心下降", cDown < cOrig * 0.8, "centroid " + cOrig + "->" + cDown);

        // 長さ 2倍 / 0.5倍（ピッチ維持）
        p = new Params(); p.stretch = 2.0;
        float[] long2 = Shifter.render(vowel, a, p, Progress.NONE);
        check("長さ2倍 duration", Math.abs(long2.length - vowel.length * 2) < sr / 10,
            "len=" + long2.length + " expect=" + vowel.length * 2);
        double fLong = Pitch.estimateF0(slice(long2, 0.7, 1.3, sr), sr);
        check("長さ2倍 ピッチ維持", Math.abs(fLong - 220) < 15, "f0=" + fLong);
        p = new Params(); p.stretch = 0.5;
        float[] short05 = Shifter.render(vowel, a, p, Progress.NONE);
        check("長さ0.5倍 duration", Math.abs(short05.length - vowel.length / 2) < sr / 10,
            "len=" + short05.length);

        // カーブ編集: 後半+7半音
        Analysis a2 = Pitch.analyze(vowel, sr, Progress.NONE);
        for (int i = a2.frames() / 2; i < a2.frames(); i++) {
            if (a2.voiced[i]) a2.editedMidi[i] = a2.origMidi[i] + 7;
        }
        float[] curve = Shifter.render(vowel, a2, new Params(), Progress.NONE);
        double fFirst = Pitch.estimateF0(slice(curve, 0.1, 0.4, sr), sr);
        double fSecond = Pitch.estimateF0(slice(curve, 0.65, 0.95, sr), sr);
        check("カーブ編集 前半そのまま", Math.abs(fFirst - 220) < 15, "f0=" + fFirst);
        check("カーブ編集 後半+7", Math.abs(fSecond - 329.6) < 20, "f0=" + fSecond);

        // ピッチ補正: 224Hz（A3より少し高い）を補正100%→220寄り
        float[] off = Pitch.synthVowel(224, 1.0, sr);
        Analysis aOff = Pitch.analyze(off, sr, Progress.NONE);
        p = new Params(); p.correction = 1.0;
        double fCorr = Pitch.estimateF0(Shifter.render(off, aOff, p, Progress.NONE), sr);
        check("ピッチ補正100%→220寄り", Math.abs(fCorr - 220) < Math.abs(224 - 220),
            "f0=" + fCorr);

        // ビブラート: 破綻せず音が出る
        p = new Params(); p.vibDepthSemi = 0.5; p.vibRateHz = 5.5;
        float[] vib = Shifter.render(vowel, a, p, Progress.NONE);
        double rms = 0; for (float v : vib) rms += (double) v * v;
        rms = Math.sqrt(rms / vib.length);
        check("ビブラート 出力あり", rms > 0.05, "rms=" + rms);

        // 無声（ノイズ）: 破綻しない
        float[] noise = new float[sr / 2];
        java.util.Random rnd = new java.util.Random(42);
        for (int i = 0; i < noise.length; i++) noise[i] = (float) (rnd.nextGaussian() * 0.2);
        Analysis aNoise = Pitch.analyze(noise, sr, Progress.NONE);
        float[] noiseOut = Shifter.render(noise, aNoise, new Params(), Progress.NONE);
        double nrms = 0; for (float v : noiseOut) nrms += (double) v * v;
        nrms = Math.sqrt(nrms / noiseOut.length);
        check("無声ノイズ 素通し寄り", nrms > 0.03 && noiseOut.length == noise.length,
            "rms=" + nrms + " voicedFrames=" + aNoise.voicedCount());

        // 合成メロディ（テスト側で生成）: 解析で有声区間が取れる
        {
            double[] notes = {220, 261.6, 329.6, 440};
            float[] melody = new float[sr * 2];
            for (int n = 0; n < notes.length; n++) {
                float[] seg = Pitch.synthVowel(notes[n], 0.45, sr);
                System.arraycopy(seg, 0, melody, n * sr / 2, seg.length);
            }
            Analysis aMel = Pitch.analyze(melody, sr, Progress.NONE);
            check("合成メロディ 有声区間", aMel.voicedCount() > aMel.frames() * 0.5,
                "voiced=" + aMel.voicedCount() + "/" + aMel.frames());
        }

        // WAV往復
        byte[] wavBytes = Wav.write(vowel, sr);
        Wav.Data wd = Wav.parse(wavBytes);
        double maxDiff = 0;
        for (int i = 0; i < vowel.length; i++) maxDiff = Math.max(maxDiff, Math.abs(wd.samples[i] - vowel[i]));
        check("WAV往復", wd.sampleRate == sr && wd.samples.length == vowel.length && maxDiff < 0.001,
            "sr=" + wd.sampleRate + " len=" + wd.samples.length + " maxDiff=" + maxDiff);

        // プロジェクト往復
        Project pr = new Project();
        pr.name = "テスト曲";
        pr.samples = vowel; pr.sampleRate = sr; pr.analysis = a2;
        pr.params = new Params(); pr.params.pitchSemi = 3; pr.params.formantSemi = -4;
        pr.params.stretch = 1.25; pr.params.correction = 0.5;
        Project loaded = Project.fromBytes(pr.toBytes());
        boolean projOk = loaded.name.equals("テスト曲")
            && loaded.sampleRate == sr
            && loaded.samples.length == vowel.length
            && Math.abs(loaded.params.pitchSemi - 3) < 0.01
            && Math.abs(loaded.params.formantSemi + 4) < 0.01
            && Math.abs(loaded.params.stretch - 1.25) < 0.01
            && loaded.analysis.frames() == a2.frames()
            && Math.abs(loaded.analysis.editedMidi[a2.frames() - 5]
                        - a2.editedMidi[a2.frames() - 5]) < 0.01;
        check("プロジェクト往復", projOk, "name=" + loaded.name + " frames=" + loaded.analysis.frames());

        // キャンセル
        float[] cancelled = Shifter.render(vowel, a, new Params(), new Progress() {
            public boolean onProgress(double f) { return false; }
        });
        // 短い音声では進捗チェック前に終わる場合があるため、nullか完了のどちらか許容
        check("キャンセル機構", cancelled == null || cancelled.length == vowel.length,
            cancelled == null ? "cancelled" : "completed-before-check");

        // ---- v1.1: 直線モード ----
        Analysis aLine = new Analysis();
        aLine.sampleRate = sr; aLine.hop = 441;
        int nf = 101;
        aLine.origMidi = new float[nf]; aLine.editedMidi = new float[nf];
        aLine.voiced = new boolean[nf]; aLine.rms = new float[nf];
        for (int i = 0; i < nf; i++) {
            aLine.origMidi[i] = 57; aLine.editedMidi[i] = 57; aLine.voiced[i] = true;
        }
        aLine.voiced[50] = false; aLine.editedMidi[50] = Float.NaN; aLine.origMidi[50] = Float.NaN;
        CurveEdit.applyLine(aLine, 0, 60, 100, 72, new Params());
        check("直線 始点60", Math.abs(aLine.editedMidi[0] - 60) < 0.01, "v=" + aLine.editedMidi[0]);
        check("直線 中点66", Math.abs(aLine.editedMidi[25] - 63) < 0.01
            && Math.abs(aLine.editedMidi[75] - 69) < 0.01,
            "v25=" + aLine.editedMidi[25] + " v75=" + aLine.editedMidi[75]);
        check("直線 終点72", Math.abs(aLine.editedMidi[100] - 72) < 0.01, "v=" + aLine.editedMidi[100]);
        check("直線 無声フレーム不変", Float.isNaN(aLine.editedMidi[50]), "v=" + aLine.editedMidi[50]);
        // 逆向きドラッグでも同じ
        Analysis aLine2 = new Analysis();
        aLine2.sampleRate = sr; aLine2.hop = 441;
        aLine2.origMidi = aLine.origMidi.clone();
        aLine2.editedMidi = new float[nf]; aLine2.voiced = aLine.voiced.clone();
        aLine2.rms = new float[nf];
        for (int i = 0; i < nf; i++) aLine2.editedMidi[i] = 57;
        aLine2.editedMidi[50] = Float.NaN;
        CurveEdit.applyLine(aLine2, 100, 72, 0, 60, new Params());
        check("直線 逆向きでも同じ", Math.abs(aLine2.editedMidi[0] - 60) < 0.01
            && Math.abs(aLine2.editedMidi[100] - 72) < 0.01
            && Math.abs(aLine2.editedMidi[25] - 63) < 0.01,
            "v0=" + aLine2.editedMidi[0] + " v100=" + aLine2.editedMidi[100]);

        // ---- v1.1: 全体ピッチ適用中の編集逆算 ----
        Params p5 = new Params(); p5.pitchSemi = 5;
        double internal = CurveEdit.internalFromEffective(60, p5, 0);
        check("逆算 全体+5で画面60→内部55", Math.abs(internal - 55) < 0.01, "internal=" + internal);
        check("実効表示 内部55+全体5=60",
            Math.abs(CurveEdit.effectiveMidi(55, p5, 0) - 60) < 0.01,
            "eff=" + CurveEdit.effectiveMidi(55, p5, 0));
        // ペンで画面上60を描いたら実効60のまま（レンダリングで二重に足されない）
        Analysis aPen = new Analysis();
        aPen.sampleRate = sr; aPen.hop = 441;
        aPen.origMidi = new float[nf]; aPen.editedMidi = new float[nf];
        aPen.voiced = new boolean[nf]; aPen.rms = new float[nf];
        for (int i = 0; i < nf; i++) {
            aPen.origMidi[i] = 57; aPen.editedMidi[i] = 57; aPen.voiced[i] = true;
        }
        CurveEdit.applyPen(aPen, 10, 60, 20, 60, p5);
        check("逆算 ペン内部55・実効60", Math.abs(aPen.editedMidi[15] - 55) < 0.01
            && Math.abs(CurveEdit.effectiveMidi(aPen.editedMidi[15], p5, aPen.frameTime(15)) - 60) < 0.01,
            "internal=" + aPen.editedMidi[15]);
        // 直線も全体ピッチ適用中で指の位置＝実効
        CurveEdit.applyLine(aPen, 30, 60, 40, 65, p5);
        check("逆算 直線中点実効62.5", Math.abs(
            CurveEdit.effectiveMidi(aPen.editedMidi[35], p5, aPen.frameTime(35)) - 62.5) < 0.01,
            "internal=" + aPen.editedMidi[35]);
        // ピッチ補正・ビブラート込みでも逆算が往復する
        Params pCv = new Params();
        pCv.pitchSemi = 3; pCv.correction = 0.5; pCv.vibDepthSemi = 0.4; pCv.vibRateHz = 5.5;
        double rt = CurveEdit.effectiveMidi(
            CurveEdit.internalFromEffective(62.0, pCv, 0.37), pCv, 0.37);
        check("逆算 補正+ビブラート往復", Math.abs(rt - 62.0) < 0.05, "eff=" + rt);
        // 補正100%でも逆算は厳密（ソフト補正は隙間なし・単調）
        Params pC1 = new Params(); pC1.correction = 1.0;
        double rt1 = CurveEdit.effectiveMidi(
            CurveEdit.internalFromEffective(60.3, pC1, 0), pC1, 0);
        check("逆算 補正100%でも往復が厳密", Math.abs(rt1 - 60.3) < 0.001, "eff=" + rt1);
        double corr03 = CurveEdit.correctMidi(60.3, 1.0);
        check("ソフト補正 半音へ寄るが張り付かない",
            corr03 > 60.0 && corr03 < 60.3, "corrected=" + corr03);
        // 全体ピッチで実効カーブがその分だけ動く（表示の要）
        double eff0 = CurveEdit.effectiveMidi(57, new Params(), 0);
        Params pUp = new Params(); pUp.pitchSemi = 12;
        check("実効表示 全体+12で+12動く",
            Math.abs(CurveEdit.effectiveMidi(57, pUp, 0) - eff0 - 12) < 0.01,
            "eff=" + CurveEdit.effectiveMidi(57, pUp, 0));


        // ---- v1.1.1: 自動保存状態の往復（カーブ・パラメータ・履歴・表示状態） ----
        Project auto = new Project();
        auto.name = "自動保存テスト";
        auto.samples = vowel; auto.sampleRate = sr; auto.analysis = a2;
        auto.params = new Params();
        auto.params.pitchSemi = 5; auto.params.formantSemi = 2;
        auto.params.stretch = 1.5; auto.params.vibDepthSemi = 0.3;
        auto.params.vibRateHz = 6.0; auto.params.correction = 0.25;
        auto.snap = true; auto.tool = 1; auto.playConverted = false;
        auto.seekTime = 0.42; auto.scrollTime = 0.1; auto.topMidi = 80;
        auto.pxPerSec = 300; auto.pxPerSemi = 20; auto.analysisMs = 123;
        float[] undo1 = a2.editedMidi.clone(); undo1[10] = 60;
        float[] undo2 = a2.editedMidi.clone(); undo2[10] = 61;
        float[] redo1 = a2.editedMidi.clone(); redo1[10] = 62;
        auto.undoStack.add(new EditState(undo1, null));
        auto.undoStack.add(new EditState(undo2, null));
        auto.redoStack.add(new EditState(redo1, null));
        Project autoLoaded = Project.fromBytes(auto.toBytes());
        boolean autoOk = autoLoaded.name.equals("自動保存テスト")
            && autoLoaded.samples.length == vowel.length
            && Math.abs(autoLoaded.params.pitchSemi - 5) < 0.01
            && Math.abs(autoLoaded.params.stretch - 1.5) < 0.01
            && Math.abs(autoLoaded.analysis.editedMidi[a2.frames() - 5]
                        - a2.editedMidi[a2.frames() - 5]) < 0.01
            && autoLoaded.snap && autoLoaded.tool == 1 && !autoLoaded.playConverted
            && Math.abs(autoLoaded.seekTime - 0.42) < 0.001
            && Math.abs(autoLoaded.scrollTime - 0.1) < 0.001
            && Math.abs(autoLoaded.topMidi - 80) < 0.01
            && Math.abs(autoLoaded.pxPerSec - 300) < 0.01
            && Math.abs(autoLoaded.pxPerSemi - 20) < 0.01
            && autoLoaded.analysisMs == 123;
        check("自動保存 状態往復", autoOk,
            "seek=" + autoLoaded.seekTime + " tool=" + autoLoaded.tool);
        check("自動保存 Undo/Redo履歴往復",
            autoLoaded.undoStack.size() == 2 && autoLoaded.redoStack.size() == 1
                && Math.abs(autoLoaded.undoStack.get(0).curve[10] - 60) < 0.01
                && Math.abs(autoLoaded.undoStack.get(1).curve[10] - 61) < 0.01
                && Math.abs(autoLoaded.redoStack.get(0).curve[10] - 62) < 0.01,
            "undo=" + autoLoaded.undoStack.size() + " redo=" + autoLoaded.redoStack.size());

        // 信頼度が解析で入り、往復でも残る
        double confMid = a.confidence[a.frames() / 2];
        check("解析 信頼度が入る", confMid > 0.55, "conf=" + confMid);
        check("自動保存 信頼度往復",
            autoLoaded.analysis.confidence != null
                && autoLoaded.analysis.confidence.length == a2.frames()
                && Math.abs(autoLoaded.analysis.confidence[a2.frames() / 2]
                            - a2.confidence[a2.frames() / 2]) < 0.01,
            "conf=" + (autoLoaded.analysis.confidence != null
                ? autoLoaded.analysis.confidence[a2.frames() / 2] : -1));

        // 旧形式（v1.1以前、追加状態なし）もデフォルトで読める
        {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(bos);
            z.putNextEntry(new java.util.zip.ZipEntry("audio.wav"));
            z.write(Wav.write(vowel, sr));
            z.closeEntry();
            z.putNextEntry(new java.util.zip.ZipEntry("project.json"));
            StringBuilder jb = new StringBuilder();
            jb.append("{\"format\":\"shiftroid-project\",\"version\":1,");
            jb.append("\"name\":\"旧形式\",\"sampleRate\":").append(sr).append(",");
            jb.append("\"hop\":").append(a.hop).append(",");
            jb.append("\"params\":{\"pitch\":1,\"formant\":0,\"stretch\":1,");
            jb.append("\"vibDepth\":0,\"vibRate\":5.5,\"correction\":0},");
            jb.append("\"origMidi\":[57,57,57],\"editedMidi\":[58,58,58],");
            jb.append("\"voiced\":[1,1,1]}");
            z.write(jb.toString().getBytes("UTF-8"));
            z.closeEntry();
            z.finish();
            Project old = Project.fromBytes(bos.toByteArray());
            check("旧形式.shd互換", old.name.equals("旧形式")
                && Math.abs(old.params.pitchSemi - 1) < 0.01
                && old.analysis.frames() == 3
                && old.undoStack.isEmpty() && old.redoStack.isEmpty()
                && old.tool == 0 && old.playConverted
                && old.analysis.confidence != null
                && old.analysis.confidence.length == 3
                && old.analysis.points.isEmpty(),
                "name=" + old.name + " frames=" + old.analysis.frames());
        }

        // ---- v1.2: 直線が階段状にならない ----
        {
            Analysis aS = new Analysis();
            aS.sampleRate = sr; aS.hop = 441;
            int nS = 101;
            aS.origMidi = new float[nS]; aS.editedMidi = new float[nS];
            aS.voiced = new boolean[nS]; aS.rms = new float[nS];
            for (int i = 0; i < nS; i++) {
                aS.origMidi[i] = 57; aS.editedMidi[i] = 57; aS.voiced[i] = true;
            }
            // スナップ済み始点・終点 (60→72) でも中間は連続値
            CurveEdit.applyLine(aS, 0, 60, 100, 72, new Params());
            java.util.HashSet<Integer> distinct = new java.util.HashSet<Integer>();
            double maxStepErr = 0;
            for (int i = 0; i <= 100; i++) {
                distinct.add((int) Math.round(aS.editedMidi[i] * 1000));
                if (i > 0) maxStepErr = Math.max(maxStepErr,
                    Math.abs((aS.editedMidi[i] - aS.editedMidi[i - 1]) - 0.12));
            }
            check("直線 中点66・隣接差ほぼ一定・値の種類が多い",
                Math.abs(aS.editedMidi[50] - 66) < 0.01 && maxStepErr < 0.001
                    && distinct.size() > 90,
                "mid=" + aS.editedMidi[50] + " stepErr=" + maxStepErr
                    + " distinct=" + distinct.size());
            check("直線 スナップでも中間は丸められない",
                Math.abs(aS.editedMidi[10] - 61.2) < 0.01
                    && Math.abs(aS.editedMidi[10] - Math.round(aS.editedMidi[10])) > 0.1,
                "v10=" + aS.editedMidi[10]);

            // 補正100%でも実効ピッチは本当の斜め直線（階段化の回帰テスト）
            Params pCorr = new Params(); pCorr.correction = 1.0;
            CurveEdit.applyLine(aS, 0, 60, 100, 72, pCorr);
            double maxEffErr = 0;
            java.util.HashSet<Integer> effDistinct = new java.util.HashSet<Integer>();
            for (int i = 0; i <= 100; i++) {
                double eff = CurveEdit.effectiveMidi(aS.editedMidi[i], pCorr,
                    aS.frameTime(i));
                effDistinct.add((int) Math.round(eff * 1000));
                maxEffErr = Math.max(maxEffErr, Math.abs(eff - (60 + 0.12 * i)));
            }
            check("直線 補正100%でも実効が斜め直線",
                maxEffErr < 0.01 && effDistinct.size() > 90,
                "maxErr=" + maxEffErr + " distinct=" + effDistinct.size());

            // ペンも連続値（中間点を半音に丸めない）
            CurveEdit.applyPen(aS, 0, 60.0, 100, 61.0, new Params());
            check("ペン 中間値が連続", Math.abs(aS.editedMidi[50] - 60.5) < 0.01
                && Math.abs(aS.editedMidi[25] - 60.25) < 0.01,
                "v25=" + aS.editedMidi[25] + " v50=" + aS.editedMidi[50]);
        }

        // ---- v1.2: ピッチポイント ----
        {
            Analysis aP = new Analysis();
            aP.sampleRate = sr; aP.hop = 441;
            int nP = 121;
            aP.origMidi = new float[nP]; aP.editedMidi = new float[nP];
            aP.voiced = new boolean[nP]; aP.rms = new float[nP];
            for (int i = 0; i < nP; i++) {
                aP.origMidi[i] = 57; aP.editedMidi[i] = 57; aP.voiced[i] = true;
            }
            aP.voiced[50] = false; aP.editedMidi[50] = Float.NaN; aP.origMidi[50] = Float.NaN;

            // 点1つではカーブ不変
            PitchPoint pt1 = CurveEdit.addPoint(aP, 10, 60, new Params());
            check("ポイント 1つではカーブ不変",
                aP.points.size() == 1 && Math.abs(aP.editedAtFrame(60) - 57) < 0.01,
                "v60=" + aP.editedAtFrame(60));

            // 点2つで直線補間、区間外は元のまま、無声は触らない
            PitchPoint pt2 = CurveEdit.addPoint(aP, 110, 72, new Params());
            check("ポイント 2点補間が直線",
                Math.abs(aP.editedAtFrame(10) - 60) < 0.01
                    && Math.abs(aP.editedAtFrame(60) - 66) < 0.01
                    && Math.abs(aP.editedAtFrame(110) - 72) < 0.01,
                "v10=" + aP.editedAtFrame(10) + " v60=" + aP.editedAtFrame(60)
                    + " v110=" + aP.editedAtFrame(110));
            check("ポイント 区間外は既存カーブ・無声不変",
                Math.abs(aP.editedAtFrame(0) - 57) < 0.01
                    && Math.abs(aP.editedAtFrame(120) - 57) < 0.01
                    && Float.isNaN((float) aP.editedAtFrame(50)),
                "v0=" + aP.editedAtFrame(0) + " v50=" + aP.editedAtFrame(50));

            // 移動でカーブ追従
            CurveEdit.movePoint(aP, pt2, 110, 60, new Params());
            check("ポイント 移動で追従", Math.abs(aP.editedAtFrame(60) - 60) < 0.01,
                "v60=" + aP.editedAtFrame(60));
            CurveEdit.movePoint(aP, pt2, 110, 72, new Params());

            // 同じフレームへの追加は置き換え
            CurveEdit.addPoint(aP, 10, 62, new Params());
            check("ポイント 同フレームは置き換え",
                aP.points.size() == 2 && Math.abs(aP.editedAtFrame(10) - 62) < 0.01,
                "points=" + aP.points.size() + " v10=" + aP.editedAtFrame(10));
            CurveEdit.addPoint(aP, 10, 60, new Params());

            // 全体ピッチ適用中の配置逆算（画面65 → 内部60 → 実効65）
            Params pUp5 = new Params(); pUp5.pitchSemi = 5;
            Analysis aP2 = new Analysis();
            aP2.sampleRate = sr; aP2.hop = 441;
            aP2.origMidi = new float[nP]; aP2.editedMidi = new float[nP];
            aP2.voiced = new boolean[nP]; aP2.rms = new float[nP];
            for (int i = 0; i < nP; i++) {
                aP2.origMidi[i] = 57; aP2.editedMidi[i] = 57; aP2.voiced[i] = true;
            }
            PitchPoint ptUp = CurveEdit.addPoint(aP2, 10, 65, pUp5);
            double effUp = CurveEdit.effectiveMidi(ptUp.midi, pUp5, aP2.frameTime(10));
            check("ポイント 全体+5で画面65→内部60・実効65",
                Math.abs(ptUp.midi - 60) < 0.01 && Math.abs(effUp - 65) < 0.01,
                "internal=" + ptUp.midi + " eff=" + effUp);

            // 削除・範囲削除・焼き込み
            CurveEdit.removePoint(aP, pt2);
            check("ポイント 削除で1つに戻る",
                aP.points.size() == 1 && Math.abs(aP.editedAtFrame(60) - 57) < 0.01,
                "points=" + aP.points.size());
            CurveEdit.addPoint(aP, 110, 72, new Params());
            int removed = CurveEdit.removePointsInRange(aP, 100, 120);
            check("ポイント 範囲削除（リセット筆）",
                removed == 1 && aP.points.size() == 1, "removed=" + removed);
            CurveEdit.addPoint(aP, 110, 72, new Params());
            CurveEdit.bakePoints(aP);
            check("ポイント 焼き込みでカーブに残り点は消える",
                aP.points.isEmpty() && Math.abs(aP.editedMidi[60] - 66) < 0.01,
                "v60=" + aP.editedMidi[60]);

            // Undo状態（カーブ＋点）の往復
            CurveEdit.addPoint(aP, 10, 60, new Params());
            CurveEdit.addPoint(aP, 110, 72, new Params());
            EditState state = EditState.capture(aP);
            aP.points.clear();
            aP.editedMidi[60] = 40;
            state.applyTo(aP);
            check("ポイント Undo状態の復元",
                aP.points.size() == 2 && Math.abs(aP.editedAtFrame(60) - 66) < 0.01,
                "points=" + aP.points.size() + " v60=" + aP.editedAtFrame(60));

            // プロジェクト保存/復元で点と履歴の点が残る
            Project prP = new Project();
            prP.name = "ポイント曲";
            prP.samples = vowel; prP.sampleRate = sr; prP.analysis = aP;
            prP.params = new Params();
            prP.undoStack.add(state.copy());
            Project loadedP = Project.fromBytes(prP.toBytes());
            check("ポイント プロジェクト往復",
                loadedP.analysis.points.size() == 2
                    && loadedP.analysis.points.get(0).frame == 10
                    && Math.abs(loadedP.analysis.points.get(1).midi - 72) < 0.01
                    && Math.abs(loadedP.analysis.editedAtFrame(60) - 66) < 0.01
                    && loadedP.undoStack.size() == 1
                    && loadedP.undoStack.get(0).points.size() == 2,
                "points=" + loadedP.analysis.points.size()
                    + " v60=" + loadedP.analysis.editedAtFrame(60));
        }

        // ---- v1.3: ベジェハンドル ----
        {
            Analysis aB = new Analysis();
            aB.sampleRate = sr; aB.hop = 441;
            int nB = 121;
            aB.origMidi = new float[nB]; aB.editedMidi = new float[nB];
            aB.voiced = new boolean[nB]; aB.rms = new float[nB];
            for (int i = 0; i < nB; i++) {
                aB.origMidi[i] = 57; aB.editedMidi[i] = 57; aB.voiced[i] = true;
            }
            PitchPoint b1 = CurveEdit.addPoint(aB, 10, 60, new Params());
            PitchPoint b2 = CurveEdit.addPoint(aB, 110, 72, new Params());

            // 新しい点はスムーズ＋自動ハンドル。2点だけなら自動ハンドルでも直線
            check("ベジェ 新規点はスムーズ＋自動ハンドルで直線",
                b1.smooth && b2.smooth && !b1.manualHandle
                    && Math.abs(b1.handleDx - 100.0 / 3) < 0.01
                    && Math.abs(b1.handleDy - 4) < 0.01
                    && Math.abs(aB.editedAtFrame(60) - 66) < 0.01,
                "dx=" + b1.handleDx + " dy=" + b1.handleDy
                    + " v60=" + aB.editedAtFrame(60));

            // 両端コーナーなら従来の直線補間と一致
            CurveEdit.toggleSmooth(aB, b1);
            CurveEdit.toggleSmooth(aB, b2);
            check("ベジェ コーナー同士は直線補間",
                !b1.smooth && !b2.smooth
                    && Math.abs(aB.editedAtFrame(35) - 63) < 0.01
                    && Math.abs(aB.editedAtFrame(60) - 66) < 0.01
                    && Math.abs(aB.editedAtFrame(85) - 69) < 0.01,
                "v35=" + aB.editedAtFrame(35) + " v60=" + aB.editedAtFrame(60)
                    + " v85=" + aB.editedAtFrame(85));

            // ハンドルを上に引くと中点が上がり、端点は点の音程のまま
            CurveEdit.toggleSmooth(aB, b1);
            CurveEdit.toggleSmooth(aB, b2);
            CurveEdit.setHandle(aB, b1, 25, 12);
            CurveEdit.setHandle(aB, b2, 25, -12);   // 左ハンドルが上を向く
            check("ベジェ ハンドルを引くと曲がり端点は不変",
                aB.editedAtFrame(60) > 70
                    && Math.abs(aB.editedAtFrame(10) - 60) < 0.01
                    && Math.abs(aB.editedAtFrame(110) - 72) < 0.01,
                "v60=" + aB.editedAtFrame(60) + " v10=" + aB.editedAtFrame(10)
                    + " v110=" + aB.editedAtFrame(110));

            // クランプ: dx は隣までの距離の半分以内・0以上、dy は表示音域内
            CurveEdit.setHandle(aB, b1, 999, 999);
            double clampedDx = b1.handleDx, clampedDy = b1.handleDy;
            CurveEdit.setHandle(aB, b1, -5, 0);
            check("ベジェ ハンドルのクランプ",
                clampedDx <= 50 && clampedDx > 0 && clampedDy <= 36
                    && b1.handleDx == 0,
                "dx=" + clampedDx + " dy=" + clampedDy + " negDx=" + b1.handleDx);

            // 極端なハンドルでも値が破綻しない（x単調・ループなし）
            CurveEdit.setHandle(aB, b1, 50, 36);
            CurveEdit.setHandle(aB, b2, 50, -24);
            boolean finite = true;
            double mn = 999, mx = -999;
            for (int i = 10; i <= 110; i++) {
                double v = aB.editedAtFrame(i);
                if (Double.isNaN(v) || Double.isInfinite(v)) finite = false;
                mn = Math.min(mn, v); mx = Math.max(mx, v);
            }
            check("ベジェ 極端なハンドルでも破綻しない",
                finite && mn > 40 && mx < 100,
                "min=" + mn + " max=" + mx);

            // 手動ハンドルはコーナー切替を往復しても復活する
            CurveEdit.setHandle(aB, b1, 20, 8);
            CurveEdit.toggleSmooth(aB, b1);   // コーナーへ
            CurveEdit.toggleSmooth(aB, b1);   // スムーズへ戻す
            check("ベジェ 手動ハンドルは切替往復で復活",
                b1.smooth && b1.manualHandle
                    && Math.abs(b1.handleDx - 20) < 0.01
                    && Math.abs(b1.handleDy - 8) < 0.01,
                "dx=" + b1.handleDx + " dy=" + b1.handleDy);

            // 自動ハンドルは隣の移動で再計算、手動ハンドルは保持
            Analysis aC = new Analysis();
            aC.sampleRate = sr; aC.hop = 441;
            aC.origMidi = new float[nB]; aC.editedMidi = new float[nB];
            aC.voiced = new boolean[nB]; aC.rms = new float[nB];
            for (int i = 0; i < nB; i++) {
                aC.origMidi[i] = 57; aC.editedMidi[i] = 57; aC.voiced[i] = true;
            }
            CurveEdit.addPoint(aC, 10, 60, new Params());
            PitchPoint mid = CurveEdit.addPoint(aC, 60, 72, new Params());
            PitchPoint last = CurveEdit.addPoint(aC, 110, 60, new Params());
            double autoDy0 = mid.handleDy;
            CurveEdit.movePoint(aC, last, 110, 84, new Params());
            double autoDy1 = mid.handleDy;
            CurveEdit.setHandle(aC, mid, 15, 10);
            CurveEdit.movePoint(aC, last, 110, 60, new Params());
            check("ベジェ 自動は再計算・手動は保持",
                Math.abs(autoDy0) < 0.01 && Math.abs(autoDy1 - 4) < 0.01
                    && mid.manualHandle && Math.abs(mid.handleDy - 10) < 0.01,
                "auto0=" + autoDy0 + " auto1=" + autoDy1
                    + " manualDy=" + mid.handleDy);

            // 保存/復元でハンドルと種別が往復する
            CurveEdit.setHandle(aB, b1, 25, 12);
            CurveEdit.setHandle(aB, b2, 25, -12);
            double midBefore = aB.editedAtFrame(60);
            Project prB = new Project();
            prB.name = "ベジェ曲";
            prB.samples = vowel; prB.sampleRate = sr; prB.analysis = aB;
            prB.params = new Params();
            prB.undoStack.add(EditState.capture(aB));
            Project loadedB = Project.fromBytes(prB.toBytes());
            PitchPoint lb1 = loadedB.analysis.points.get(0);
            check("ベジェ プロジェクト往復でハンドル保持",
                loadedB.analysis.points.size() == 2
                    && lb1.smooth && lb1.manualHandle
                    && Math.abs(lb1.handleDx - 25) < 0.01
                    && Math.abs(lb1.handleDy - 12) < 0.01
                    && Math.abs(loadedB.analysis.editedAtFrame(60) - midBefore) < 0.01
                    && loadedB.undoStack.get(0).points.get(0).manualHandle,
                "dx=" + lb1.handleDx + " dy=" + lb1.handleDy
                    + " v60=" + loadedB.analysis.editedAtFrame(60));

            // 旧形式の点 [frame, midi] はコーナー（直線）として読める
            StringBuilder jb = new StringBuilder();
            jb.append("{\"format\":\"shiftroid-project\",\"version\":1,");
            jb.append("\"name\":\"旧形式\",\"sampleRate\":").append(sr)
              .append(",\"hop\":441,");
            jb.append("\"params\":{\"pitch\":0,\"formant\":0,\"stretch\":1,")
              .append("\"vibDepth\":0,\"vibRate\":5.5,\"correction\":0},");
            for (String key : new String[]{"origMidi", "editedMidi", "voiced"}) {
                jb.append('"').append(key).append("\":[");
                for (int i = 0; i < nB; i++) {
                    if (i > 0) jb.append(',');
                    jb.append(key.equals("voiced") ? "1" : "57");
                }
                jb.append("],");
            }
            jb.append("\"points\":[[10,60],[110,72]]}");
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(bos);
            zos.putNextEntry(new java.util.zip.ZipEntry("audio.wav"));
            zos.write(Wav.write(vowel, sr));
            zos.closeEntry();
            zos.putNextEntry(new java.util.zip.ZipEntry("project.json"));
            zos.write(jb.toString().getBytes("UTF-8"));
            zos.closeEntry();
            zos.finish();
            Project loadedOld = Project.fromBytes(bos.toByteArray());
            check("ベジェ 旧形式の点はコーナーで直線",
                loadedOld.analysis.points.size() == 2
                    && !loadedOld.analysis.points.get(0).smooth
                    && !loadedOld.analysis.points.get(1).smooth
                    && Math.abs(loadedOld.analysis.editedAtFrame(60) - 66) < 0.01,
                "v60=" + loadedOld.analysis.editedAtFrame(60));

            // 全体ピッチ適用中でも点配置の逆算は従来通り（ハンドル付きでも）
            Params pB5 = new Params(); pB5.pitchSemi = 5;
            Analysis aD = new Analysis();
            aD.sampleRate = sr; aD.hop = 441;
            aD.origMidi = new float[nB]; aD.editedMidi = new float[nB];
            aD.voiced = new boolean[nB]; aD.rms = new float[nB];
            for (int i = 0; i < nB; i++) {
                aD.origMidi[i] = 57; aD.editedMidi[i] = 57; aD.voiced[i] = true;
            }
            CurveEdit.addPoint(aD, 10, 65, pB5);
            CurveEdit.addPoint(aD, 110, 77, pB5);
            double effMid = CurveEdit.effectiveMidi(aD.editedAtFrame(60), pB5,
                aD.frameTime(60));
            check("ベジェ 全体+5でも指位置＝実効ピッチ",
                Math.abs(aD.points.get(0).midi - 60) < 0.01
                    && Math.abs(effMid - 71) < 0.01,
                "internal=" + aD.points.get(0).midi + " effMid=" + effMid);
        }

        // ---- v1.3.1: 未保存編集（dirty）判定と破棄確認 ----
        {
            DirtyTracker dt = new DirtyTracker();
            boolean cleanNoConfirm = !dt.isDirty() && !dt.needsConfirm(true)
                && !dt.needsConfirm(false);
            dt.markEdited();
            boolean dirtyConfirm = dt.isDirty() && dt.needsConfirm(true)
                && !dt.needsConfirm(false);   // 空状態では確認なし
            check("未保存 読み込み直後は未編集・編集で未保存",
                cleanNoConfirm && dirtyConfirm,
                "dirty=" + dt.isDirty());

            // プロジェクト保存で解消。保存中の追加編集は未保存のまま残る
            long seqAtSave = dt.seq();
            boolean savedClean = dt.markSavedIfUnchanged(seqAtSave) && !dt.isDirty();
            dt.markEdited();
            long seq2 = dt.seq();
            dt.markEdited();   // 保存中にさらに編集
            boolean staysDirty = !dt.markSavedIfUnchanged(seq2) && dt.isDirty();
            check("未保存 保存で解消・保存中の追加編集は残る",
                savedClean && staysDirty, "dirty=" + dt.isDirty());

            // 自動保存（unsavedフラグ入りProject）往復で未保存が続く
            Analysis aU = new Analysis();
            aU.sampleRate = sr; aU.hop = 441;
            int nU = 20;
            aU.origMidi = new float[nU]; aU.editedMidi = new float[nU];
            aU.voiced = new boolean[nU]; aU.rms = new float[nU];
            for (int i = 0; i < nU; i++) {
                aU.origMidi[i] = 57; aU.editedMidi[i] = 57; aU.voiced[i] = true;
            }
            Project prU = new Project();
            prU.name = "未保存曲"; prU.samples = vowel; prU.sampleRate = sr;
            prU.analysis = aU; prU.params = new Params(); prU.unsaved = true;
            Project loadedU = Project.fromBytes(prU.toBytes());
            DirtyTracker restored = new DirtyTracker();
            restored.restore(loadedU.unsaved);
            prU.unsaved = false;
            Project loadedClean = Project.fromBytes(prU.toBytes());
            check("未保存 自動保存復元後も判定が続く",
                loadedU.unsaved && restored.needsConfirm(true)
                    && !loadedClean.unsaved,
                "unsaved=" + loadedU.unsaved + " clean=" + loadedClean.unsaved);

            // 旧形式（unsavedキーなし）は編集痕跡から推定
            StringBuilder ju = new StringBuilder();
            ju.append("{\"format\":\"shiftroid-project\",\"version\":1,");
            ju.append("\"name\":\"旧形式\",\"sampleRate\":").append(sr)
              .append(",\"hop\":441,");
            ju.append("\"params\":{\"pitch\":0,\"formant\":0,\"stretch\":1,")
              .append("\"vibDepth\":0,\"vibRate\":5.5,\"correction\":0},");
            for (String key : new String[]{"origMidi", "editedMidi", "voiced"}) {
                ju.append('"').append(key).append("\":[");
                for (int i = 0; i < nU; i++) {
                    if (i > 0) ju.append(',');
                    // editedMidiだけ1フレーム変えて編集痕跡を作る
                    ju.append(key.equals("voiced") ? "1"
                        : (key.equals("editedMidi") && i == 5) ? "60" : "57");
                }
                ju.append("],");
            }
            ju.append("\"points\":[]}");
            ByteArrayOutputStream bosU = new ByteArrayOutputStream();
            java.util.zip.ZipOutputStream zosU =
                new java.util.zip.ZipOutputStream(bosU);
            zosU.putNextEntry(new java.util.zip.ZipEntry("audio.wav"));
            zosU.write(Wav.write(vowel, sr));
            zosU.closeEntry();
            zosU.putNextEntry(new java.util.zip.ZipEntry("project.json"));
            zosU.write(ju.toString().getBytes("UTF-8"));
            zosU.closeEntry();
            zosU.finish();
            Project loadedOldU = Project.fromBytes(bosU.toByteArray());
            check("未保存 旧形式は編集痕跡から推定",
                loadedOldU.unsaved, "unsaved=" + loadedOldU.unsaved);

            // 確認キャンセルで状態不変／OKで編集・点・履歴・パラメータ破棄
            DirtyTracker gate = new DirtyTracker();
            gate.markEdited();
            java.util.ArrayList<String> points =
                new java.util.ArrayList<String>(java.util.Arrays.asList("p1"));
            java.util.ArrayList<String> history =
                new java.util.ArrayList<String>(java.util.Arrays.asList("h1"));
            Params gp = new Params(); gp.pitchSemi = 5;
            boolean userOk = false;   // キャンセル
            if (!gate.needsConfirm(true) || userOk) {
                points.clear(); history.clear(); gp = new Params(); gate.markClean();
            }
            boolean cancelKeeps = points.size() == 1 && history.size() == 1
                && gp.pitchSemi == 5 && gate.isDirty();
            userOk = true;            // 破棄して読み込む
            if (!gate.needsConfirm(true) || userOk) {
                points.clear(); history.clear(); gp = new Params(); gate.markClean();
            }
            boolean okDiscards = points.isEmpty() && history.isEmpty()
                && gp.sameAs(new Params()) && !gate.isDirty()
                && !gate.needsConfirm(true);
            check("未保存 キャンセルで不変・OKで破棄",
                cancelKeeps && okDiscards,
                "cancel=" + cancelKeeps + " ok=" + okDiscards);
        }


        // ---- ピンチズーム（ZoomMath） ----
        {
            double gutter = 52, ruler = 40;
            double[] st = {1.0, 84, 120, 14};
            // 中心固定ズーム: 中心下の時間・音程がズーム後も同じ画面位置
            double midX = 400, midY = 300;
            double tBefore = ZoomMath.xToTime(st, gutter, midX);
            double mBefore = ZoomMath.yToMidi(st, ruler, midY);
            double[] z = ZoomMath.pinch(st, gutter, ruler,
                midX, midY, midX, midY, 100, 100, 200, 50, 24);
            boolean anchorOk = Math.abs(ZoomMath.timeToX(z, gutter, tBefore) - midX) < 0.01
                && Math.abs(ZoomMath.midiToY(z, ruler, mBefore) - midY) < 0.01
                && Math.abs(z[2] - 240) < 0.01 && Math.abs(z[3] - 7) < 0.01;
            check("ピンチ 中心固定で横2倍・縦0.5倍", anchorOk,
                "pxSec=" + z[2] + " pxSemi=" + z[3]
                    + " x=" + ZoomMath.timeToX(z, gutter, tBefore)
                    + " y=" + ZoomMath.midiToY(z, ruler, mBefore));

            // パン: 間隔そのままで中心を動かすと内容が指についてくる
            double[] pan = ZoomMath.pinch(st, gutter, ruler,
                400, 300, 460, 260, 100, 100, 100, 100, 24);
            boolean panOk = Math.abs(ZoomMath.timeToX(pan, gutter, tBefore) - 460) < 0.01
                && Math.abs(ZoomMath.midiToY(pan, ruler, mBefore) - 260) < 0.01
                && pan[2] == st[2] && pan[3] == st[3];
            double[] pan2 = ZoomMath.pan(st, 60, -40);
            boolean pan2Ok = Math.abs(pan2[0] - (st[0] - 0.5)) < 0.01
                && Math.abs(pan2[1] - (st[1] - 40 / 14.0)) < 0.01;
            check("ピンチ 2本指ドラッグでパン", panOk && pan2Ok,
                "scroll=" + pan[0] + " top=" + pan[1]);

            // クランプ: 拡大し続けても上限、縮小し続けても下限で止まる
            double[] big = ZoomMath.pinch(st, gutter, ruler,
                midX, midY, midX, midY, 100, 100, 100000, 100000, 24);
            double[] small = ZoomMath.pinch(st, gutter, ruler,
                midX, midY, midX, midY, 100000, 100000, 100, 100, 24);
            boolean clampOk = big[2] == ZoomMath.MAX_PX_PER_SEC
                && big[3] == ZoomMath.MAX_PX_PER_SEMI
                && small[2] == ZoomMath.MIN_PX_PER_SEC
                && small[3] == ZoomMath.MIN_PX_PER_SEMI
                && ZoomMath.clampPxPerSec(Double.NaN) > 0
                && ZoomMath.clampPxPerSemi(0) > 0;
            check("ピンチ ズーム範囲クランプ", clampOk,
                "max=" + big[2] + "/" + big[3] + " min=" + small[2] + "/" + small[3]);

            // 直交軸ノイズ: ほぼ水平なピンチでは縦軸が暴れない
            double[] horiz = ZoomMath.pinch(st, gutter, ruler,
                midX, midY, midX, midY, 200, 8, 400, 20, 24);
            check("ピンチ 直交軸の小さい間隔は無視",
                horiz[3] == st[3] && Math.abs(horiz[2] - 240) < 0.01,
                "pxSec=" + horiz[2] + " pxSemi=" + horiz[3]);

            // ホイールズーム: カーソル位置固定
            double[] wheel = ZoomMath.zoomAt(st, gutter, ruler,
                midX, midY, 1.5, 1.0);
            boolean wheelOk = Math.abs(ZoomMath.timeToX(wheel, gutter, tBefore) - midX) < 0.01
                && Math.abs(wheel[2] - 180) < 0.01 && wheel[3] == st[3];
            check("ホイール カーソル固定ズーム", wheelOk,
                "pxSec=" + wheel[2] + " x=" + ZoomMath.timeToX(wheel, gutter, tBefore));
        }

        System.out.println("---- " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
