package jp.kurowa.shiftroid;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

/** MP3/M4A/OGG/FLAC等をMediaExtractor+MediaCodecでデコードしてモノラル化する。 */
public class Decoder {
    private static final int MAX_SECONDS = 300;

    public static Wav.Data decode(Context ctx, Uri uri) throws IOException {
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(ctx, uri, null);
            int track = -1;
            MediaFormat format = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) { track = i; format = f; break; }
            }
            if (track < 0) throw new IOException("音声トラックが見つかりません");
            ex.selectTrack(track);
            String mime = format.getString(MediaFormat.KEY_MIME);
            int sr = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int channels = format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                ? format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 1;

            MediaCodec codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, null, 0);
            codec.start();
            ByteArrayOutputStream pcm = new ByteArrayOutputStream();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false, outputDone = false;
            long maxBytes = (long) MAX_SECONDS * sr * channels * 2;
            try {
                while (!outputDone) {
                    if (!inputDone) {
                        int inIdx = codec.dequeueInputBuffer(10000);
                        if (inIdx >= 0) {
                            ByteBuffer buf = codec.getInputBuffer(inIdx);
                            int size = ex.readSampleData(buf, 0);
                            if (size < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputDone = true;
                            } else {
                                codec.queueInputBuffer(inIdx, 0, size,
                                    ex.getSampleTime(), 0);
                                ex.advance();
                            }
                        }
                    }
                    int outIdx = codec.dequeueOutputBuffer(info, 10000);
                    if (outIdx >= 0) {
                        if (info.size > 0 && pcm.size() < maxBytes) {
                            ByteBuffer buf = codec.getOutputBuffer(outIdx);
                            buf.position(info.offset);
                            buf.limit(info.offset + info.size);
                            byte[] chunk = new byte[info.size];
                            buf.get(chunk);
                            pcm.write(chunk, 0, chunk.length);
                        }
                        codec.releaseOutputBuffer(outIdx, false);
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true;
                        }
                    } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat of = codec.getOutputFormat();
                        if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                        }
                        if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                        }
                    }
                }
            } finally {
                codec.stop();
                codec.release();
            }

            byte[] bytes = pcm.toByteArray();
            int frames = bytes.length / (2 * Math.max(1, channels));
            float[] mono = new float[frames];
            for (int i = 0; i < frames; i++) {
                double sum = 0;
                for (int ch = 0; ch < channels; ch++) {
                    int o = (i * channels + ch) * 2;
                    short s = (short) ((bytes[o] & 0xFF) | (bytes[o + 1] << 8));
                    sum += s / 32768.0;
                }
                mono[i] = (float) (sum / Math.max(1, channels));
            }
            Wav.Data d = new Wav.Data();
            d.samples = mono;
            d.sampleRate = sr;
            return d;
        } finally {
            ex.release();
        }
    }
}
