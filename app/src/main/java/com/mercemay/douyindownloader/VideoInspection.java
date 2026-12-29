package com.mercemay.douyindownloader;

import android.media.MediaDataSource;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

final class VideoInspection {
    private VideoInspection() {}

    static DouyinSource.VideoInfo remote(URI uri, long size, DouyinSource.Check check)
            throws IOException, InterruptedException {
        MediaExtractor extractor = new MediaExtractor();
        try (RangeSource source = new RangeSource(uri, size, check)) {
            extractor.setDataSource(source);
            DouyinSource.VideoInfo info = inspect(extractor);
            check.run();
            return info;
        } catch (RuntimeException exception) {
            throw new IOException("无法读取原画的视频轨", exception);
        } finally {
            extractor.release();
        }
    }

    static void verifyFile(FileDescriptor file, DouyinSource.VideoInfo expected) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(file);
            DouyinSource.VideoInfo actual = inspect(extractor);
            if (actual.width() != expected.width() || actual.height() != expected.height()
                    || !actual.codec().equals(expected.codec())
                    || actual.hdr() != expected.hdr()
                    || Math.abs(actual.durationUs() - expected.durationUs()) > 200_000
                    || (expected.fps() > 0 && actual.fps() > 0 && Math.abs(expected.fps() - actual.fps()) > 1)) {
                throw new IOException("下载后的媒体参数和已核对的原画不一致");
            }
        } catch (RuntimeException exception) {
            throw new IOException("无法核对已保存的原画", exception);
        } finally {
            extractor.release();
        }
    }

    private static DouyinSource.VideoInfo inspect(MediaExtractor extractor) throws IOException {
        for (int index = 0; index < extractor.getTrackCount(); index++) {
            MediaFormat format = extractor.getTrackFormat(index);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime == null || !mime.startsWith("video/")) continue;
            int width = format.getInteger(MediaFormat.KEY_WIDTH, 0);
            int height = format.getInteger(MediaFormat.KEY_HEIGHT, 0);
            int transfer = format.getInteger(MediaFormat.KEY_COLOR_TRANSFER, 0);
            boolean hdr = transfer == MediaFormat.COLOR_TRANSFER_ST2084 || transfer == MediaFormat.COLOR_TRANSFER_HLG;
            long durationUs = format.getLong(MediaFormat.KEY_DURATION, 0);
            if (width <= 0 || height <= 0 || durationUs <= 0) throw new IOException("视频轨缺少分辨率或时长");
            double fps = format.getNumber(MediaFormat.KEY_FRAME_RATE, 0).doubleValue();
            if (!Double.isFinite(fps)) fps = 0;
            if (fps <= 0) fps = sampleFrameRate(extractor, index);
            return new DouyinSource.VideoInfo(width, height, fps, durationUs,
                    format.getNumber(MediaFormat.KEY_BIT_RATE, 0).longValue(), hdr, mime);
        }
        throw new IOException("原画地址未返回视频轨");
    }

    private static double sampleFrameRate(MediaExtractor extractor, int track) {
        extractor.selectTrack(track);
        long first = Long.MAX_VALUE;
        long last = -1;
        int frames = 0;
        while (frames < 60) {
            long time = extractor.getSampleTime();
            if (time < 0) break;
            frames++;
            first = Math.min(first, time);
            last = Math.max(last, time);
            if (!extractor.advance()) break;
        }
        return frames >= 12 && last > first ? (frames - 1) * 1_000_000.0 / (last - first) : 0;
    }

    private static final class RangeSource extends MediaDataSource {
        private static final int BLOCK = 128 * 1024;
        private static final int MAX_BLOCKS = 64;
        private final URI uri;
        private final long size;
        private final DouyinSource.Check check;
        private final Map<Long, byte[]> cache = new LinkedHashMap<Long, byte[]>(8, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<Long, byte[]> entry) {
                return size() > 8;
            }
        };
        private int requests;

        RangeSource(URI uri, long size, DouyinSource.Check check) {
            this.uri = uri;
            this.size = size;
            this.check = check;
        }

        @Override public synchronized int readAt(long position, byte[] target, int offset, int length) throws IOException {
            if (length == 0) return 0;
            if (position >= size) return -1;
            int remaining = (int) Math.min(length, size - position);
            int copied = 0;
            while (copied < remaining) {
                long cursor = position + copied;
                long start = (cursor / BLOCK) * BLOCK;
                byte[] data = loadBlock(start);
                int from = (int) (cursor - start);
                int count = Math.min(remaining - copied, data.length - from);
                System.arraycopy(data, from, target, offset + copied, count);
                copied += count;
            }
            return copied;
        }

        private byte[] loadBlock(long start) throws IOException {
            byte[] data = cache.get(start);
            if (data == null) {
                if (++requests > MAX_BLOCKS) throw new IOException("原画元数据超过核验读取上限");
                data = new byte[(int) Math.min(BLOCK, size - start)];
                try {
                    DouyinSource.readRange(uri, start, data, data.length, size, check);
                } catch (InterruptedException canceled) {
                    throw new InterruptedIOException("原画核验已取消");
                }
                cache.put(start, data);
            }
            return data;
        }

        @Override public long getSize() {
            return size;
        }

        @Override public synchronized void close() {
            cache.clear();
        }
    }
}
