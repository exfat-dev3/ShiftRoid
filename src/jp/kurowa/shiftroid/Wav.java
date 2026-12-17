package jp.kurowa.shiftroid;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** WAV 読み書き（PCM 8/16/24/32bit・float32、モノラル化）。純Java。 */
public class Wav {
    public static class Data {
        public float[] samples;
        public int sampleRate;
    }

    public static Data read(InputStream is) throws IOException {
        byte[] all = readAll(is);
        return parse(all);
    }

    public static Data parse(byte[] b) throws IOException {
        if (b.length < 44 || !tag(b, 0, "RIFF") || !tag(b, 8, "WAVE")) {
            throw new IOException("WAVファイルではありません");
        }
        int fmt = -1, channels = 1, sr = 44100, bits = 16;
        int dataOff = -1, dataLen = 0;
        int pos = 12;
        while (pos + 8 <= b.length) {
            String id = new String(b, pos, 4, "US-ASCII");
            long size = u32(b, pos + 4);
            int body = pos + 8;
            if (id.equals("fmt ")) {
                fmt = u16(b, body);
                channels = u16(b, body + 2);
                sr = (int) u32(b, body + 4);
                bits = u16(b, body + 14);
                if (fmt == 0xFFFE && size >= 40) fmt = u16(b, body + 24); // WAVE_FORMAT_EXTENSIBLE
            } else if (id.equals("data")) {
                dataOff = body;
                dataLen = (int) Math.min(size, b.length - body);
                break;
            }
            pos = body + (int) size + (int) (size & 1);
        }
        if (dataOff < 0 || channels < 1) throw new IOException("WAVのデータが見つかりません");
        int bytesPer = Math.max(1, bits / 8);
        int frameSize = bytesPer * channels;
        int frames = dataLen / frameSize;
        float[] out = new float[frames];
        for (int i = 0; i < frames; i++) {
            double sum = 0;
            for (int ch = 0; ch < channels; ch++) {
                int o = dataOff + i * frameSize + ch * bytesPer;
                sum += sample(b, o, fmt, bits);
            }
            out[i] = (float) (sum / channels);
        }
        Data d = new Data();
        d.samples = out;
        d.sampleRate = sr;
        return d;
    }

    private static double sample(byte[] b, int o, int fmt, int bits) {
        if (fmt == 3) { // float
            if (bits == 32) {
                int v = (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8) | ((b[o + 2] & 0xFF) << 16) | ((b[o + 3] & 0xFF) << 24);
                return Float.intBitsToFloat(v);
            }
            return 0;
        }
        switch (bits) {
            case 8: return ((b[o] & 0xFF) - 128) / 128.0;
            case 16: return (short) ((b[o] & 0xFF) | (b[o + 1] << 8)) / 32768.0;
            case 24: {
                int v = (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8) | (b[o + 2] << 16);
                return v / 8388608.0;
            }
            case 32: {
                int v = (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8) | ((b[o + 2] & 0xFF) << 16) | ((b[o + 3] & 0xFF) << 24);
                return v / 2147483648.0;
            }
            default: return 0;
        }
    }

    public static byte[] write(float[] samples, int sr) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try { writeTo(bos, samples, sr); } catch (IOException e) { /* ByteArrayでは起きない */ }
        return bos.toByteArray();
    }

    public static void writeTo(OutputStream os, float[] samples, int sr) throws IOException {
        int dataLen = samples.length * 2;
        writeTag(os, "RIFF"); writeU32(os, 36 + dataLen); writeTag(os, "WAVE");
        writeTag(os, "fmt "); writeU32(os, 16);
        writeU16(os, 1); writeU16(os, 1); writeU32(os, sr); writeU32(os, sr * 2);
        writeU16(os, 2); writeU16(os, 16);
        writeTag(os, "data"); writeU32(os, dataLen);
        byte[] buf = new byte[8192];
        int bi = 0;
        for (float v : samples) {
            int s = Math.round(Math.max(-1f, Math.min(1f, v)) * 32767f);
            buf[bi++] = (byte) (s & 0xFF);
            buf[bi++] = (byte) ((s >> 8) & 0xFF);
            if (bi >= buf.length) { os.write(buf, 0, bi); bi = 0; }
        }
        if (bi > 0) os.write(buf, 0, bi);
        os.flush();
    }

    static byte[] readAll(InputStream is) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }
    private static boolean tag(byte[] b, int o, String t) {
        for (int i = 0; i < 4; i++) if (b[o + i] != (byte) t.charAt(i)) return false;
        return true;
    }
    private static int u16(byte[] b, int o) { return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8); }
    private static long u32(byte[] b, int o) {
        return (b[o] & 0xFFL) | ((b[o + 1] & 0xFFL) << 8) | ((b[o + 2] & 0xFFL) << 16) | ((b[o + 3] & 0xFFL) << 24);
    }
    private static void writeTag(OutputStream os, String t) throws IOException {
        for (int i = 0; i < 4; i++) os.write((byte) t.charAt(i));
    }
    private static void writeU16(OutputStream os, int v) throws IOException {
        os.write(v & 0xFF); os.write((v >> 8) & 0xFF);
    }
    private static void writeU32(OutputStream os, long v) throws IOException {
        os.write((int) (v & 0xFF)); os.write((int) ((v >> 8) & 0xFF));
        os.write((int) ((v >> 16) & 0xFF)); os.write((int) ((v >> 24) & 0xFF));
    }
}
