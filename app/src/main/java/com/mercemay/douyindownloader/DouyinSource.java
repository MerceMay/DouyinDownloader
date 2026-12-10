package com.mercemay.douyindownloader;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class DouyinSource {
    static final String USER_AGENT = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/123.0.0.0 Mobile Safari/537.36";
    static final String REFERER = "https://www.douyin.com/";
    private static final Pattern SHARE = Pattern.compile(
            "https://(?:v\\.douyin\\.com/[a-z0-9_-]+/?|(?:www\\.)?douyin\\.com/(?:video|note)/\\d+/?)"
                    + "(?![a-z0-9_/-])", Pattern.CASE_INSENSITIVE);
    private static final Pattern WORK_PATH = Pattern.compile("/(?:share/)?(video|note|slides)/(\\d{6,})/?");
    private static final Pattern RANGE = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)");
    private static final Pattern VIDEO_ID = Pattern.compile("[A-Za-z0-9_-]{6,160}");
    private static final List<String> HOSTS = Arrays.asList("douyin.com", "iesdouyin.com", "amemv.com",
            "snssdk.com", "douyinvod.com", "douyincdn.com", "zjcdn.com", "bytecdn.cn",
            "bytecdn.com", "bytedancecdn.com", "ibytedtos.com", "volccdn.com", "byteimg.com", "douyinpic.com");
    private static final List<String> ORIGINAL_ROUTES = Arrays.asList(
            "https://www.douyin.com/aweme/v1/play/", "https://aweme.snssdk.com/aweme/v1/play/");

    interface Check {
        void run() throws InterruptedException;
    }

    interface Inspector {
        VideoInfo read(URI uri, long size, Check check) throws IOException, InterruptedException;
    }

    record VideoInfo(int width, int height, double fps, long durationUs, long bitrate, boolean hdr, String codec) {
        long pixels() {
            return (long) width * height;
        }

        long bandwidth(long size) {
            return bitrate > 0 ? bitrate : Math.round(size * 8_000_000.0 / durationUs);
        }
    }

    record Asset(String name, String title, String mime, URI uri, long size, VideoInfo info, boolean original) {}
    private record Detail(JSONObject video, String title) {}
    /** What one frame of a gallery post is. A post can mix all three. */
    enum Frame { IMAGE, LIVE, VIDEO }

    /**
     * {@code images}, {@code motions} and {@code frames} run in parallel, one entry per frame of a gallery post.
     * {@code motions} holds the frame's video addresses, best gear first, and is empty for a plain image.
     */
    record WorkInfo(String id, String title, String author, String authorId, long publishedAt, JSONObject video,
                    List<List<URI>> images, List<URI> cover, List<List<URI>> motions, List<Frame> frames) {
        int count(Frame kind) {
            int count = 0;
            for (Frame frame : frames) if (frame == kind) count++;
            return count;
        }

        boolean live() { return count(Frame.LIVE) > 0; }
    }

    /**
     * Douyin marks a 实况 frame with {@code clip_type} 5 and a plain image with 2; any other frame that carries a
     * {@code video} is treated as a video frame.
     */
    private static Frame frameKind(JSONObject image) {
        JSONObject video = image.optJSONObject("video");
        if (video == null || video.optJSONObject("play_addr") == null && video.optJSONArray("bit_rate") == null) {
            return Frame.IMAGE;
        }
        int clip = image.optInt("clip_type", -1);
        if (clip == 2) return Frame.IMAGE;
        return clip == 5 ? Frame.LIVE : Frame.VIDEO;
    }
    private record Container(String extension, String mime) {}
    private record Work(String type, String id) {}
    private record Gear(long size, long pixels, int shortEdge, double fps, long bitrate, List<URI> urls) {}
    private record Transfer(HttpURLConnection connection, URI uri, int status) {}
    private record RangeInfo(long first, long last, long total) {}

    static List<String> links(CharSequence share) {
        Set<String> found = new LinkedHashSet<>();
        Matcher matcher = SHARE.matcher(share == null ? "" : share);
        while (matcher.find()) {
            String link = matcher.group();
            found.add(link.endsWith("/") ? link.substring(0, link.length() - 1) : link);
        }
        return new ArrayList<>(found);
    }

    /** The work id in a full work link, or "" for short share links that must be resolved first. */
    static String workId(String link) {
        try {
            String path = URI.create(link).getPath();
            Matcher match = path == null ? null : WORK_PATH.matcher(path);
            return match != null && match.matches() ? match.group(2) : "";
        } catch (IllegalArgumentException invalid) {
            return "";
        }
    }

    static URI previewUri(WorkInfo item) {
        if (item.video() == null) return null;
        return ordinaryGears(item.video()).stream().flatMap(gear -> gear.urls().stream()).findFirst().orElse(null);
    }

    private static final Comparator<Asset> QUALITY = Comparator.comparingLong((Asset item) -> item.info().pixels())
            .thenComparingDouble(item -> item.info().fps())
            .thenComparing(item -> item.info().hdr())
            .thenComparingLong(item -> item.info().bandwidth(item.size()));

    static Asset resolve(WorkInfo item, DownloadMode mode, Inspector inspector, Check check)
            throws IOException, InterruptedException {
        if (item.video() == null || !item.images().isEmpty()) throw new IOException("这条作品没有可下载的视频");
        Work work = new Work("video", item.id());
        Detail detail = new Detail(item.video(), item.title());
        JSONObject video = detail.video();
        String videoId = video.optJSONObject("play_addr") == null
                ? "" : video.optJSONObject("play_addr").optString("uri");
        List<Gear> gears = ordinaryGears(video);
        if ((mode == DownloadMode.ORIGINAL || mode == DownloadMode.BEST) && VIDEO_ID.matcher(videoId).matches()) {
            // The playback routes are retried in the background; only when every round fails does the best
            // ordinary gear take over, and the reasons stay in the trace.
            for (int round = 0; round < ORIGINAL_ROUNDS; round++) {
                if (round > 0) Thread.sleep(2_000L * round);
                Asset original = resolveOriginal(work, detail, videoId, gears, inspector, check);
                if (original != null) return original;
                if (!TRACE_FAILED.get()) break;
            }
        }
        return resolveOrdinary(work, detail, gears, mode, inspector, check);
    }

    private static Asset resolveOriginal(Work work, Detail detail, String videoId, List<Gear> gears,
                                         Inspector inspector, Check check)
            throws InterruptedException {
        // Every playback route is resolved at once: a one-byte range request finds the media file, then its header is
        // read for resolution, frame rate and codec. With quality first the routes are a barrier: all of them must
        // finish before the best file by those properties is chosen. Otherwise the first usable one wins.
        DownloadNetwork network = DownloadNetwork.ACTIVE.get();
        boolean qualityFirst = network == null || network.qualityFirst();
        var pool = java.util.concurrent.Executors.newFixedThreadPool(ORIGINAL_ROUTES.size());
        var finished = new java.util.concurrent.ExecutorCompletionService<Asset>(pool);
        Asset best = null;
        int answered = 0;
        TRACE_FAILED.set(false);
        try {
            for (String route : ORIGINAL_ROUTES) {
                URI entry = URI.create(route + "?video_id=" + videoId + "&ratio=default&line=0");
                finished.submit(() -> {
                    DownloadNetwork.ACTIVE.set(network);
                    try {
                        Probe found = sizeProbe(entry, check);
                        if (found == null) return null;
                        return probe(work, detail, found.uri(), true, gears, new LinkedHashSet<>(), inspector, check);
                    } finally {
                        DownloadNetwork.ACTIVE.remove();
                    }
                });
            }
            for (int index = 0; index < ORIGINAL_ROUTES.size() && (qualityFirst || best == null); index++) {
                check.run();
                try {
                    Asset asset = finished.take().get();
                    answered++;
                    if (asset == null) continue;
                    VideoInfo info = asset.info();
                    boolean worse = gears.stream().anyMatch(gear -> gear.pixels() > info.pixels()
                            || (gear.pixels() == info.pixels() && info.fps() > 0 && gear.fps() > info.fps() + 1));
                    if (!worse && (best == null || QUALITY.compare(asset, best) > 0)) best = asset;
                } catch (java.util.concurrent.ExecutionException failure) {
                    // The other official playback route can resolve independently.
                    trace("原画线路失败: " + describe(failure.getCause()));
                }
            }
        } finally {
            pool.shutdownNow();
        }
        TRACE_FAILED.set(answered == 0);
        if (best == null) trace(answered == 0 ? "两条原画线路都失败" : "原画不优于普通档，使用最高普通档");
        // null: no route served a file that beats the ordinary gears, so the best gear is the highest quality.
        return best;
    }

    private static final int ORIGINAL_ROUNDS = 3;
    private static final ThreadLocal<Boolean> TRACE_FAILED = ThreadLocal.withInitial(() -> false);
    private static final ThreadLocal<List<String>> TRACE = ThreadLocal.withInitial(ArrayList::new);

    private static void trace(String line) {
        TRACE.get().add(line);
    }

    /** What went wrong while resolving on this thread, one line each; clears the list. */
    static String takeTrace() {
        String text = String.join("\n", TRACE.get());
        TRACE.get().clear();
        return text;
    }

    static String describe(Throwable error) {
        if (error == null) return "未知错误";
        String message = error.getMessage();
        return error.getClass().getSimpleName() + (message == null ? "" : ": " + message);
    }

    private record Probe(URI uri, long size) {}

    /** One-byte range request: the final media address and total size when the route serves a video, else null. */
    private static Probe sizeProbe(URI entry, Check check) throws IOException, InterruptedException {
        Transfer head = request(entry, 0, 0, check);
        try {
            String type = head.connection().getContentType();
            if (head.status() != HttpURLConnection.HTTP_PARTIAL || type == null
                    || !type.toLowerCase(Locale.ROOT).startsWith("video/")) return null;
            long total = contentRange(head.connection()).total();
            return new Probe(head.uri(), total);
        } finally {
            head.connection().disconnect();
        }
    }

    private static Asset resolveOrdinary(Work work, Detail detail, List<Gear> gears, DownloadMode mode,
                                         Inspector inspector, Check check) throws IOException, InterruptedException {
        List<Gear> ordered = new ArrayList<>(gears);
        Comparator<Gear> resolution = Comparator.comparingLong(Gear::pixels).thenComparingDouble(Gear::fps)
                .thenComparingLong(Gear::bitrate).thenComparingLong(Gear::size);
        Comparator<Gear> gearQuality = switch (mode) {
            case BITRATE -> Comparator.comparingLong(Gear::bitrate).thenComparing(resolution);
            case SIZE -> Comparator.comparingLong(Gear::size).thenComparing(resolution);
            default -> resolution;
        };
        if (mode.target > 0) gearQuality = Comparator
                .comparingInt((Gear gear) -> proximity(gear.shortEdge(), mode.target)).thenComparingLong(Gear::bitrate)
                .thenComparing(resolution);
        ordered.sort(gearQuality.reversed());
        List<Asset> matches = new ArrayList<>();
        Set<URI> attempted = new LinkedHashSet<>();
        Set<URI> inspected = new LinkedHashSet<>();
        int attempts = 0;
        boolean compatible = mode == DownloadMode.COMPATIBLE;
        candidates:
        for (Gear gear : ordered) {
            if (compatible && gear.pixels() > 1080L * 1920L) continue;
            for (URI uri : gear.urls()) {
                if (!attempted.add(uri)) continue;
                if (++attempts > 12) break candidates;
                try {
                    Asset asset = probe(work, detail, uri, false, gears, inspected, inspector, check);
                    if (asset == null) continue;
                    VideoInfo info = asset.info();
                    if (compatible && (!"video/avc".equals(info.codec()) || !"video/mp4".equals(asset.mime())
                            || Math.min(info.width(), info.height()) > 1080 || Math.max(info.width(), info.height()) > 1920)) continue;
                    matches.add(asset);
                    break;
                } catch (IOException ignored) {
                    // Another CDN URL may still be available for this gear.
                }
            }
            if (matches.size() >= 4) break;
        }
        check.run();
        Comparator<Asset> quality = switch (mode) {
            case BITRATE -> Comparator.comparingLong((Asset a) -> a.info().bandwidth(a.size())).thenComparing(QUALITY);
            case SIZE -> Comparator.comparingLong(Asset::size).thenComparing(QUALITY);
            default -> QUALITY;
        };
        if (mode.target > 0) quality = Comparator
                .comparingInt((Asset asset) -> proximity(Math.min(asset.info().width(), asset.info().height()), mode.target))
                .thenComparingLong(asset -> asset.info().bandwidth(asset.size())).thenComparing(QUALITY);
        return matches.stream().max(quality).orElseThrow(() -> new IOException(compatible
                ? "没有找到可用的 H.264 MP4 兼容档" : "没有找到可核验的视频档位"));
    }

    private static int proximity(int edge, int target) {
        return edge > 0 ? -Math.abs(edge - target) : Integer.MIN_VALUE;
    }

    private static Asset probe(Work work, Detail detail, URI entry, boolean original, List<Gear> gears,
                               Set<URI> inspected, Inspector inspector, Check check) throws IOException, InterruptedException {
        Transfer head = request(entry, 0, 63, check);
        long size;
        Container container;
        try {
            if (head.status() != HttpURLConnection.HTTP_PARTIAL) return null;
            RangeInfo range = contentRange(head.connection());
            if (range.first() != 0 || range.last() < 11 || range.last() > 63) return null;
            size = range.total();
            if (original && gears.stream().anyMatch(gear -> gear.size() == size)) return null;
            try (InputStream input = head.connection().getInputStream()) {
                byte[] prefix = new byte[12];
                readExactly(input, prefix, prefix.length);
                container = recognize(prefix);
            }
        } finally {
            head.connection().disconnect();
        }
        if (container == null || !inspected.add(head.uri())) return null;
        VideoInfo info = inspector.read(head.uri(), size, check);
        if (info.width() <= 0 || info.height() <= 0 || info.durationUs() <= 0
                || info.codec() == null || !info.codec().startsWith("video/")) return null;
        return new Asset(work.id() + "." + container.extension(), detail.title(),
                container.mime(), head.uri(), size, info, original);
    }

    static HttpURLConnection openMedia(Asset asset, Check check) throws IOException, InterruptedException {
        Transfer transfer = request(asset.uri(), -1, -1, check);
        long size = transfer.connection().getContentLengthLong();
        if (transfer.status() != HttpURLConnection.HTTP_OK || (size >= 0 && size != asset.size())) {
            transfer.connection().disconnect();
            throw new IOException("原画地址已失效或文件大小发生变化，请重试");
        }
        return transfer.connection();
    }

    static int readRange(URI uri, long start, byte[] buffer, int length, long expectedSize, Check check)
            throws IOException, InterruptedException {
        Transfer transfer = request(uri, start, start + length - 1, check);
        try {
            if (transfer.status() != HttpURLConnection.HTTP_PARTIAL) throw new IOException("原画地址不支持分段核验");
            RangeInfo range = contentRange(transfer.connection());
            if (range.first() != start || range.last() != start + length - 1 || range.total() != expectedSize) {
                throw new IOException("核验时媒体文件发生变化");
            }
            try (InputStream input = transfer.connection().getInputStream()) {
                readExactly(input, buffer, length);
            }
            check.run();
            return length;
        } finally {
            transfer.connection().disconnect();
        }
    }

    private static Work resolveWork(String link, Check check) throws IOException, InterruptedException {
        URI current = URI.create(link);
        for (int jumps = 0; jumps < 6; jumps++) {
            check.run();
            String host = current.getHost();
            if (!allowed(current)
                    || !(under(host, "douyin.com") || under(host, "iesdouyin.com") || under(host, "amemv.com"))) break;
            Matcher match = WORK_PATH.matcher(current.getPath());
            if (match.matches()) return new Work(match.group(1), match.group(2));
            HttpURLConnection connection = respond(current, -1, -1, check);
            String location;
            try {
                int status = connection.getResponseCode();
                location = status / 100 == 3 ? connection.getHeaderField("Location") : null;
            } finally {
                connection.disconnect();
            }
            if (location == null) break;
            current = redirect(current, location);
        }
        throw new IOException("无法解析抖音分享链接，请重试或使用完整作品链接");
    }

    static WorkInfo inspect(String link, Check check) throws IOException, InterruptedException {
        return readWork(resolveWork(link, check).id(), check);
    }

    private static WorkInfo readWork(String id, Check check) throws IOException, InterruptedException {
        URI api = URI.create("https://api.amemv.com/aweme/v1/aweme/detail/?aweme_id=" + id
                + "&aid=6383&device_platform=web&version_code=190500&version_name=19.5.0");
        Transfer detail = request(api, -1, -1, check);
        try {
            if (detail.status() != HttpURLConnection.HTTP_OK) throw new IOException("抖音详情返回 HTTP " + detail.status());
            try (InputStream input = detail.connection().getInputStream(); var body = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                for (int count; (count = input.read(buffer)) != -1; ) {
                    check.run();
                    if (body.size() + count > 2 * 1024 * 1024) throw new IOException("抖音详情响应过大");
                    body.write(buffer, 0, count);
                }
                JSONObject response = new JSONObject(body.toString(StandardCharsets.UTF_8.name()));
                JSONObject item = response.optJSONObject("aweme_detail");
                if (item == null || !id.equals(item.optString("aweme_id"))) throw new IOException("抖音未返回此作品的详情");
                JSONObject video = item.optJSONObject("video");
                JSONObject author = item.optJSONObject("author");
                List<List<URI>> images = new ArrayList<>();
                List<List<URI>> motions = new ArrayList<>();
                List<Frame> frames = new ArrayList<>();
                JSONArray gallery = item.optJSONArray("images");
                if (gallery == null) {
                    JSONObject imagePost = item.optJSONObject("image_post_info");
                    if (imagePost != null) gallery = imagePost.optJSONArray("images");
                }
                if (gallery != null) for (int i = 0; i < gallery.length(); i++) {
                    JSONObject image = gallery.optJSONObject(i);
                    if (image != null) {
                        List<URI> urls = new ArrayList<>();
                        addUrls(urls, image.optJSONObject("origin_image"));
                        addUrls(urls, image);
                        addUrls(urls, image.optJSONObject("display_image"));
                        images.add(List.copyOf(new LinkedHashSet<>(urls)));
                        Frame kind = frameKind(image);
                        frames.add(kind);
                        motions.add(kind == Frame.IMAGE ? List.of() : motionUrls(image.optJSONObject("video")));
                    } else {
                        images.add(List.of());
                        motions.add(List.of());
                        frames.add(Frame.IMAGE);
                    }
                }
                List<URI> cover = new ArrayList<>();
                if (video != null) {
                    addUrls(cover, video.optJSONObject("origin_cover"));
                    addUrls(cover, video.optJSONObject("cover"));
                }
                if (cover.isEmpty() && !images.isEmpty()) cover.addAll(images.get(0));
                return new WorkInfo(id, item.optString("desc").trim(), author == null ? "" : author.optString("nickname"),
                        author == null ? "" : author.optString("uid"), item.optLong("create_time"), video, images, cover,
                        motions, frames);
            } catch (JSONException invalid) {
                throw new IOException("抖音详情暂不可用，请稍后重试", invalid);
            }
        } finally {
            detail.connection().disconnect();
        }
    }

    /** Addresses of a live photo's motion clip, highest resolution and bitrate gear first. */
    private static List<URI> motionUrls(JSONObject video) {
        if (video == null) return List.of();
        List<Gear> gears = ordinaryGears(video);
        gears.sort(Comparator.comparingLong(Gear::pixels).thenComparingDouble(Gear::fps)
                .thenComparingLong(Gear::bitrate).reversed());
        Set<URI> urls = new LinkedHashSet<>();
        for (Gear gear : gears) urls.addAll(gear.urls());
        return List.copyOf(urls);
    }

    private static void addUrls(List<URI> urls, JSONObject address) {
        if (address == null) return;
        JSONArray candidates = address.optJSONArray("url_list");
        if (candidates == null) return;
        for (int i = 0; i < candidates.length(); i++) {
            try {
                URI uri = URI.create(candidates.optString(i));
                if (allowed(uri)) urls.add(uri);
            } catch (IllegalArgumentException ignored) {}
        }
    }

    static HttpURLConnection openImage(URI uri, Check check) throws IOException, InterruptedException {
        Transfer response = request(uri, -1, -1, check);
        if (response.status() == HttpURLConnection.HTTP_OK) return response.connection();
        response.connection().disconnect();
        throw new IOException("图片请求返回 HTTP " + response.status());
    }

    private static List<Gear> ordinaryGears(JSONObject video) {
        List<Gear> gears = new ArrayList<>();
        addGear(gears, video, video.optJSONObject("play_addr"));
        JSONArray list = video.optJSONArray("bit_rate");
        if (list != null) {
            for (int index = 0; index < list.length(); index++) {
                JSONObject gear = list.optJSONObject(index);
                if (gear != null) addGear(gears, gear, gear.optJSONObject("play_addr"));
            }
        }
        return gears;
    }

    private static void addGear(List<Gear> gears, JSONObject fields, JSONObject address) {
        if (address == null) return;
        int width = address.optInt("width", fields.optInt("width"));
        int height = address.optInt("height", fields.optInt("height"));
        long pixels = (long) width * height;
        int shortEdge = width > 0 && height > 0 ? Math.min(width, height) : 0;
        double fps = fields.optDouble("fps", fields.optDouble("frame_rate", 0));
        List<URI> urls = new ArrayList<>();
        JSONArray candidates = address.optJSONArray("url_list");
        if (candidates != null) for (int i = 0; i < candidates.length(); i++) {
            try {
                URI uri = URI.create(candidates.optString(i));
                if (allowed(uri)) urls.add(uri);
            } catch (IllegalArgumentException ignored) {}
        }
        long length = address.optLong("data_size");
        gears.add(new Gear(length, pixels, shortEdge, fps, fields.optLong("bit_rate"), urls));
    }

    private static Container recognize(byte[] p) {
        String marker = new String(p, 4, 4, StandardCharsets.US_ASCII);
        if ("ftyp".equals(marker) || "moov".equals(marker) || "mdat".equals(marker) || "wide".equals(marker)) {
            return new Container("mp4", "video/mp4");
        }
        if (p[0] == 0x1a && p[1] == 0x45 && p[2] == (byte) 0xdf && p[3] == (byte) 0xa3) {
            return new Container("webm", "video/webm");
        }
        return null;
    }

    private static Transfer request(URI uri, long first, long last, Check check) throws IOException, InterruptedException {
        URI current = uri;
        for (int jumps = 0; jumps < 7; jumps++) {
            check.run();
            if (!allowed(current)) throw new IOException("抖音返回了无法确认的媒体地址");
            HttpURLConnection connection = respond(current, first, last, check);
            try {
                int status = connection.getResponseCode();
                if (status / 100 != 3) return new Transfer(connection, current, status);
                String location = connection.getHeaderField("Location");
                if (location == null) throw new IOException("抖音媒体重定向缺少地址");
                current = redirect(current, location);
            } catch (IOException exception) {
                connection.disconnect();
                throw exception;
            }
            connection.disconnect();
        }
        throw new IOException("抖音媒体重定向次数过多");
    }

    private static HttpURLConnection respond(URI uri, long first, long last, Check check)
            throws IOException, InterruptedException {
        DownloadNetwork configured = DownloadNetwork.ACTIVE.get();
        int retries = configured == null ? 0 : configured.retries();
        for (int attempt = 0; ; attempt++) {
            check.run();
            HttpURLConnection connection = connect(uri);
            boolean returning = false;
            try {
                if (first >= 0) connection.setRequestProperty("Range", "bytes=" + first + "-" + last);
                int status = connection.getResponseCode();
                if (attempt >= retries || status != 502 && status != 503 && status != 504) {
                    returning = true;
                    return connection;
                }
            } catch (java.net.SocketTimeoutException | java.net.ConnectException exception) {
                if (attempt >= retries) throw exception;
            } finally {
                if (!returning) connection.disconnect();
            }
            Thread.sleep(350L * (attempt + 1));
        }
    }

    private static URI redirect(URI from, String location) throws IOException {
        try {
            return from.resolve(location);
        } catch (IllegalArgumentException exception) {
            throw new IOException("抖音返回了无效的重定向地址", exception);
        }
    }

    private static RangeInfo contentRange(HttpURLConnection connection) throws IOException {
        String value = connection.getHeaderField("Content-Range");
        Matcher match = RANGE.matcher(value == null ? "" : value);
        if (!match.matches()) throw new IOException("原画响应缺少可核对的文件长度");
        try {
            long first = Long.parseLong(match.group(1));
            long last = Long.parseLong(match.group(2));
            long total = Long.parseLong(match.group(3));
            if (first <= last && last < total) return new RangeInfo(first, last, total);
        } catch (NumberFormatException ignored) {}
        throw new IOException("原画响应的文件长度无效");
    }

    private static void readExactly(InputStream input, byte[] buffer, int length) throws IOException {
        int offset = 0;
        while (offset < length) {
            int received = input.read(buffer, offset, length - offset);
            if (received < 0) throw new IOException("媒体数据尚未读完整");
            offset += received;
        }
    }

    private static HttpURLConnection connect(URI uri) throws IOException {
        DownloadNetwork settings = DownloadNetwork.ACTIVE.get();
        var proxy = settings == null ? null : settings.forUrl(uri);
        HttpURLConnection connection = (HttpURLConnection) (proxy == null ? uri.toURL().openConnection()
                : uri.toURL().openConnection(proxy));
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(settings == null ? 12_000 : settings.timeout() * 1000);
        connection.setReadTimeout(settings == null ? 20_000 : settings.timeout() * 1000);
        connection.setRequestProperty("User-Agent", USER_AGENT);
        connection.setRequestProperty("Referer", REFERER);
        connection.setRequestProperty("Accept-Encoding", "identity");
        if (settings != null) {
            String cookie = settings.cookie(uri);
            if (cookie != null && !cookie.isBlank()) connection.setRequestProperty("Cookie", cookie);
        }
        return connection;
    }

    private static boolean allowed(URI uri) {
        String host = uri.getHost();
        if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getUserInfo() != null
                || (uri.getPort() != -1 && uri.getPort() != 443)) return false;
        String lower = host.toLowerCase(Locale.ROOT);
        return HOSTS.stream().anyMatch(domain -> under(lower, domain));
    }

    private static boolean under(String host, String domain) {
        return host != null && (host.equalsIgnoreCase(domain) || host.toLowerCase(Locale.ROOT).endsWith("." + domain));
    }
}
