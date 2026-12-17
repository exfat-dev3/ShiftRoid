package jp.kurowa.shiftroid;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * プロジェクト .shd（ZIP: audio.wav + project.json）。純Java。
 * JSONは自前で書き、自前で読む（外部ライブラリなし）。
 */
public class Project {
    public String name = "無題";
    public float[] samples;
    public int sampleRate;
    public Analysis analysis;
    public Params params = new Params();
    // ---- v1.1.1: 自動保存用の追加状態（旧.shdには無く、デフォルトで読める） ----
    public boolean snap = false;
    public int tool = 0;
    public boolean playConverted = true;
    public double seekTime = 0;
    public double scrollTime = 0;
    public double topMidi = 84;
    public double pxPerSec = 120;
    public double pxPerSemi = 14;
    public long analysisMs = -1;
    // v1.3.1: 未保存編集フラグ（自動保存に含めて復元後も判定を続ける。
    // 明示的なプロジェクト読込では保存済みとして未編集扱いにする）
    public boolean unsaved = false;
    // v1.2: Undo/Redoはカーブ＋ピッチポイントのセット。旧形式の履歴も読める。
    public java.util.ArrayList<EditState> undoStack = new java.util.ArrayList<EditState>();
    public java.util.ArrayList<EditState> redoStack = new java.util.ArrayList<EditState>();

    public void save(OutputStream os) throws IOException {
        ZipOutputStream z = new ZipOutputStream(os);
        z.putNextEntry(new ZipEntry("audio.wav"));
        z.write(Wav.write(samples, sampleRate));
        z.closeEntry();
        z.putNextEntry(new ZipEntry("project.json"));
        z.write(toJson().getBytes("UTF-8"));
        z.closeEntry();
        z.finish();
        z.flush();
    }

    private String toJson() {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append(" \"format\": \"shiftroid-project\", \"version\": 1,\n");
        sb.append(" \"name\": \"").append(escape(name)).append("\",\n");
        sb.append(" \"unsaved\": ").append(unsaved ? 1 : 0).append(",\n");
        sb.append(" \"sampleRate\": ").append(sampleRate).append(",\n");
        sb.append(" \"hop\": ").append(analysis.hop).append(",\n");
        sb.append(String.format(Locale.US,
            " \"params\": {\"pitch\": %.3f, \"formant\": %.3f, \"stretch\": %.4f,"
            + " \"vibDepth\": %.3f, \"vibRate\": %.3f, \"correction\": %.3f},\n",
            params.pitchSemi, params.formantSemi, params.stretch,
            params.vibDepthSemi, params.vibRateHz, params.correction));
        sb.append(" \"origMidi\": ").append(arrayJson(analysis.origMidi)).append(",\n");
        sb.append(" \"editedMidi\": ").append(arrayJson(analysis.editedMidi)).append(",\n");
        sb.append(" \"voiced\": [");
        for (int i = 0; i < analysis.voiced.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(analysis.voiced[i] ? '1' : '0');
        }
        sb.append("],\n");
        if (analysis.confidence != null) {
            sb.append(" \"confidence\": ").append(arrayJson(analysis.confidence)).append(",\n");
        }
        sb.append(String.format(Locale.US,
            " \"ui\": {\"snap\": %d, \"tool\": %d, \"playConverted\": %d,"
            + " \"seekTime\": %.4f, \"scrollTime\": %.4f, \"topMidi\": %.3f,"
            + " \"pxPerSec\": %.3f, \"pxPerSemi\": %.3f, \"analysisMs\": %d},\n",
            snap ? 1 : 0, tool, playConverted ? 1 : 0,
            seekTime, scrollTime, topMidi, pxPerSec, pxPerSemi, analysisMs));
        sb.append(" \"points\": ").append(pointsJson(analysis.points)).append(",\n");
        sb.append(" \"undo2\": ").append(statesJson(undoStack)).append(",\n");
        sb.append(" \"redo2\": ").append(statesJson(redoStack)).append("\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static String arrayJson(float[] a) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < a.length; i++) {
            if (i > 0) sb.append(',');
            if (Float.isNaN(a[i])) sb.append("-1");
            else sb.append(String.format(Locale.US, "%.3f", a[i]));
        }
        return sb.append(']').toString();
    }

    /**
     * ピッチポイント: [[frame, 内部MIDI, smooth, manual, handleDx, handleDy], ...]
     * （v1.3。旧形式は [frame, 内部MIDI] の2要素で、コーナーとして読む）
     */
    private static String pointsJson(java.util.List<PitchPoint> points) {
        StringBuilder sb = new StringBuilder("[");
        if (points != null) {
            for (int i = 0; i < points.size(); i++) {
                if (i > 0) sb.append(',');
                PitchPoint pt = points.get(i);
                sb.append(String.format(Locale.US, "[%d,%.3f,%d,%d,%.3f,%.3f]",
                    pt.frame, pt.midi, pt.smooth ? 1 : 0, pt.manualHandle ? 1 : 0,
                    pt.handleDx, pt.handleDy));
            }
        }
        return sb.append(']').toString();
    }

    /** Undo/Redo履歴: [{"curve":[...],"points":[[..]]}, ...] */
    private static String statesJson(java.util.List<EditState> stacks) {
        StringBuilder sb = new StringBuilder("[");
        if (stacks != null) {
            for (int i = 0; i < stacks.size(); i++) {
                if (i > 0) sb.append(',');
                EditState st = stacks.get(i);
                sb.append("{\"curve\":").append(arrayJson(st.curve))
                  .append(",\"points\":").append(pointsJson(st.points)).append('}');
            }
        }
        return sb.append(']').toString();
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ");
    }

    public static Project load(InputStream is) throws IOException {
        byte[] wavBytes = null;
        String json = null;
        ZipInputStream z = new ZipInputStream(is);
        ZipEntry e;
        while ((e = z.getNextEntry()) != null) {
            byte[] data = Wav.readAll(z);
            if (e.getName().endsWith("audio.wav")) wavBytes = data;
            else if (e.getName().endsWith("project.json")) json = new String(data, "UTF-8");
        }
        if (wavBytes == null || json == null) {
            throw new IOException("Shiftroidプロジェクトではありません");
        }
        Wav.Data wd = Wav.parse(wavBytes);
        Project pr = new Project();
        pr.samples = wd.samples;
        pr.sampleRate = wd.sampleRate;
        pr.name = jsonString(json, "name", "無題");
        Params p = new Params();
        p.pitchSemi = jsonNum(json, "pitch", 0);
        p.formantSemi = jsonNum(json, "formant", 0);
        p.stretch = jsonNum(json, "stretch", 1);
        p.vibDepthSemi = jsonNum(json, "vibDepth", 0);
        p.vibRateHz = jsonNum(json, "vibRate", 5.5);
        p.correction = jsonNum(json, "correction", 0);
        pr.params = p;

        float[] orig = jsonArray(json, "origMidi");
        float[] edited = jsonArray(json, "editedMidi");
        float[] voicedArr = jsonArray(json, "voiced");
        Analysis a = new Analysis();
        a.sampleRate = wd.sampleRate;
        a.hop = (int) jsonNum(json, "hop", Math.max(64, wd.sampleRate / 100));
        int n = orig.length;
        a.origMidi = orig;
        a.editedMidi = edited.length == n ? edited : orig.clone();
        a.voiced = new boolean[n];
        a.rms = new float[n];
        float[] conf = jsonArray(json, "confidence");
        a.confidence = new float[n];
        for (int i = 0; i < n && i < conf.length; i++) {
            a.confidence[i] = conf[i] < 0 ? 0 : conf[i];
        }
        for (int i = 0; i < n; i++) {
            a.voiced[i] = i < voicedArr.length && voicedArr[i] > 0.5f;
            if (a.origMidi[i] < 0) a.origMidi[i] = Float.NaN;
            if (a.editedMidi[i] < 0) a.editedMidi[i] = Float.NaN;
        }
        pr.analysis = a;
        // v1.1.1追加状態（無ければデフォルトのまま）
        pr.snap = jsonNum(json, "snap", 0) > 0.5;
        pr.tool = (int) jsonNum(json, "tool", 0);
        pr.playConverted = jsonNum(json, "playConverted", 1) > 0.5;
        pr.seekTime = jsonNum(json, "seekTime", 0);
        pr.scrollTime = jsonNum(json, "scrollTime", 0);
        pr.topMidi = jsonNum(json, "topMidi", 84);
        pr.pxPerSec = jsonNum(json, "pxPerSec", 120);
        pr.pxPerSemi = jsonNum(json, "pxPerSemi", 14);
        pr.analysisMs = (long) jsonNum(json, "analysisMs", -1);
        a.points = jsonPoints(json, "points", n);
        pr.undoStack = jsonStates(json, "undo2", n);
        pr.redoStack = jsonStates(json, "redo2", n);
        if (pr.undoStack.isEmpty()) pr.undoStack = jsonLegacyStates(json, "undo", n);
        if (pr.redoStack.isEmpty()) pr.redoStack = jsonLegacyStates(json, "redo", n);
        // v1.3.1: 未保存フラグ。旧形式（キーなし）は編集痕跡から推定する
        // （自動保存復元で確認判定が続くように。明示読込では呼び出し側で未編集化）
        double unsavedNum = jsonNum(json, "unsaved", -1);
        if (unsavedNum >= 0) {
            pr.unsaved = unsavedNum > 0.5;
        } else {
            pr.unsaved = inferUnsaved(pr);
        }
        // 自動ハンドル再計算＋手動ハンドルのクランプ（旧形式の点はコーナーのまま）
        CurveEdit.refreshHandles(a.points);
        for (EditState st : pr.undoStack) CurveEdit.refreshHandles(st.points);
        for (EditState st : pr.redoStack) CurveEdit.refreshHandles(st.points);
        return pr;
    }

    /** 旧形式（unsavedキーなし）の未保存推定: 編集痕跡があれば未保存とみなす。 */
    static boolean inferUnsaved(Project pr) {
        if (pr.params != null && !pr.params.sameAs(new Params())) return true;
        if (!pr.undoStack.isEmpty() || !pr.redoStack.isEmpty()) return true;
        Analysis a = pr.analysis;
        if (a == null) return false;
        if (a.points != null && !a.points.isEmpty()) return true;
        if (a.origMidi != null && a.editedMidi != null) {
            int n = Math.min(a.origMidi.length, a.editedMidi.length);
            for (int i = 0; i < n; i++) {
                float o = a.origMidi[i], e = a.editedMidi[i];
                if (Float.isNaN(o) && Float.isNaN(e)) continue;
                if (Float.isNaN(o) != Float.isNaN(e)) return true;
                if (Math.abs(o - e) > 0.001f) return true;
            }
        }
        return false;
    }

    // ---- 最小JSON読み取り（自前形式専用） ----

    static double jsonNum(String json, String key, double def) {
        int i = json.indexOf("\"" + key + "\"");
        if (i < 0) return def;
        int c = json.indexOf(':', i);
        if (c < 0) return def;
        int s = c + 1;
        while (s < json.length() && " \t\n".indexOf(json.charAt(s)) >= 0) s++;
        int e = s;
        while (e < json.length() && "-+0123456789.eE".indexOf(json.charAt(e)) >= 0) e++;
        try { return Double.parseDouble(json.substring(s, e)); }
        catch (Exception ex) { return def; }
    }

    static String jsonString(String json, String key, String def) {
        int i = json.indexOf("\"" + key + "\"");
        if (i < 0) return def;
        int c = json.indexOf(':', i);
        int s = json.indexOf('"', c);
        if (s < 0) return def;
        StringBuilder sb = new StringBuilder();
        for (int k = s + 1; k < json.length(); k++) {
            char ch = json.charAt(k);
            if (ch == '\\' && k + 1 < json.length()) { sb.append(json.charAt(++k)); continue; }
            if (ch == '"') break;
            sb.append(ch);
        }
        return sb.toString();
    }

    static float[] jsonArray(String json, String key) {
        int i = json.indexOf("\"" + key + "\"");
        if (i < 0) return new float[0];
        int s = json.indexOf('[', i);
        int e = json.indexOf(']', s);
        if (s < 0 || e < 0) return new float[0];
        String body = json.substring(s + 1, e).trim();
        if (body.isEmpty()) return new float[0];
        String[] parts = body.split(",");
        float[] out = new float[parts.length];
        for (int k = 0; k < parts.length; k++) {
            try { out[k] = Float.parseFloat(parts[k].trim()); }
            catch (Exception ex) { out[k] = -1; }
        }
        return out;
    }

    /** キーに対応する [...] の中身を取り出す（入れ子対応）。無ければ null。 */
    static String jsonBracketBody(String json, String key) {
        int i = json.indexOf("\"" + key + "\"");
        if (i < 0) return null;
        int s = json.indexOf('[', i);
        if (s < 0) return null;
        int depth = 0;
        for (int k = s; k < json.length(); k++) {
            char ch = json.charAt(k);
            if (ch == '[') depth++;
            else if (ch == ']') {
                depth--;
                if (depth == 0) return json.substring(s + 1, k);
            }
        }
        return null;
    }

    /**
     * "points": [[frame, midi, smooth, manual, handleDx, handleDy], ...] を読む。
     * 旧形式 [frame, midi]（2要素）は音が変わらないようコーナーとして読む。
     * キーが無ければ空リスト。
     */
    static java.util.ArrayList<PitchPoint> jsonPoints(String json, String key, int frames) {
        java.util.ArrayList<PitchPoint> out = new java.util.ArrayList<PitchPoint>();
        String body = jsonBracketBody(json, key);
        if (body == null) return out;
        int pos = 0;
        while (pos < body.length()) {
            int s = body.indexOf('[', pos);
            if (s < 0) break;
            int e = body.indexOf(']', s);
            if (e < 0) break;
            String tuple = body.substring(s + 1, e).trim();
            pos = e + 1;
            if (tuple.isEmpty()) continue;
            String[] parts = tuple.split(",");
            if (parts.length < 2) continue;
            try {
                int frame = (int) Math.round(Double.parseDouble(parts[0].trim()));
                double midi = Double.parseDouble(parts[1].trim());
                if (frame < 0) frame = 0;
                if (frames > 0 && frame >= frames) frame = frames - 1;
                if (Double.isNaN(midi)) continue;
                PitchPoint pt = new PitchPoint(frame, midi);
                if (parts.length >= 6) {
                    pt.smooth = Double.parseDouble(parts[2].trim()) > 0.5;
                    pt.manualHandle = Double.parseDouble(parts[3].trim()) > 0.5;
                    pt.handleDx = Double.parseDouble(parts[4].trim());
                    pt.handleDy = Double.parseDouble(parts[5].trim());
                    if (Double.isNaN(pt.handleDx)) pt.handleDx = 0;
                    if (Double.isNaN(pt.handleDy)) pt.handleDy = 0;
                }
                // 旧形式（2要素）は smooth=false のコーナーのまま＝直線補間
                out.add(pt);
            } catch (Exception ex) { /* 壊れた要素は捨てる */ }
        }
        java.util.Collections.sort(out, new java.util.Comparator<PitchPoint>() {
            public int compare(PitchPoint x, PitchPoint y) {
                return x.frame < y.frame ? -1 : (x.frame > y.frame ? 1 : 0);
            }
        });
        return out;
    }

    /** "undo2": [{"curve":[...],"points":[[..]]}, ...] を読む。 */
    static java.util.ArrayList<EditState> jsonStates(String json, String key, int expectLen) {
        java.util.ArrayList<EditState> out = new java.util.ArrayList<EditState>();
        String body = jsonBracketBody(json, key);
        if (body == null) return out;
        int depth = 0, objStart = -1;
        for (int k = 0; k < body.length(); k++) {
            char ch = body.charAt(k);
            if (ch == '{') {
                if (depth == 0) objStart = k;
                depth++;
            } else if (ch == '}') {
                depth--;
                if (depth == 0 && objStart >= 0) {
                    String obj = body.substring(objStart, k + 1);
                    float[] curve = jsonArray(obj, "curve");
                    if (curve.length == expectLen) {
                        for (int j = 0; j < curve.length; j++) {
                            if (curve[j] < 0) curve[j] = Float.NaN;
                        }
                        EditState st = new EditState();
                        st.curve = curve;
                        st.points = jsonPoints(obj, "points", expectLen);
                        out.add(st);
                    }
                    objStart = -1;
                }
            }
        }
        return out;
    }

    /** 旧形式 "undo": [[...],[...]]（カーブのみ）を EditState として読む。 */
    static java.util.ArrayList<EditState> jsonLegacyStates(String json, String key, int expectLen) {
        java.util.ArrayList<EditState> out = new java.util.ArrayList<EditState>();
        int i = json.indexOf("\"" + key + "\"");
        if (i < 0) return out;
        int s = json.indexOf('[', i);
        if (s < 0) return out;
        int depth = 0;
        int innerStart = -1;
        for (int k = s; k < json.length(); k++) {
            char ch = json.charAt(k);
            if (ch == '[') {
                depth++;
                if (depth == 2) innerStart = k;
            } else if (ch == ']') {
                if (depth == 2 && innerStart >= 0) {
                    String body = json.substring(innerStart + 1, k).trim();
                    if (!body.isEmpty()) {
                        String[] parts = body.split(",");
                        if (parts.length == expectLen) {
                            float[] arr = new float[expectLen];
                            for (int j = 0; j < expectLen; j++) {
                                try { arr[j] = Float.parseFloat(parts[j].trim()); }
                                catch (Exception ex) { arr[j] = -1; }
                                if (arr[j] < 0) arr[j] = Float.NaN;
                            }
                            EditState st = new EditState();
                            st.curve = arr;
                            out.add(st);
                        }
                    }
                    innerStart = -1;
                }
                depth--;
                if (depth == 0) break;
            }
        }
        return out;
    }

    /** テスト用: バイト列往復。 */
    public byte[] toBytes() throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        save(bos);
        return bos.toByteArray();
    }
    public static Project fromBytes(byte[] b) throws IOException {
        return load(new ByteArrayInputStream(b));
    }
}
