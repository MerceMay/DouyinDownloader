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
                    List<List<URI>> images, List<URI> cover, List<List<URI>> motions, List<Frame> frames,
                    List<JSONObject> clips) {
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
        return resolveVideo(new Work("video", item.id()), new Detail(item.video(), item.title()), mode, inspector, check);
    }

    /** The video of gallery frame {@code index} (a 实况 motion or a video frame); it has an original like any video. */
    static Asset resolveClip(WorkInfo item, int index, DownloadMode mode, Inspector inspector, Check check)
            throws IOException, InterruptedException {
        JSONObject clip = item.clips().get(index);
        if (clip == null) throw new IOException("这一张没有视频");
        return resolveVideo(new Work("video", item.id()), new Detail(clip, item.title()), mode, inspector, check);
    }

    /**
     * 原画 takes the uploaded file, unless the user lets a version with more pixels replace it. A fixed resolution
     * takes the closest one, preferring not to go below it, and the highest bitrate among equals.
     */
    private static Asset resolveVideo(Work work, Detail detail, DownloadMode mode, Inspector inspector, Check check)
            throws IOException, InterruptedException {
        JSONObject video = detail.video();
        String videoId = video.optJSONObject("play_addr") == null
                ? "" : video.optJSONObject("play_addr").optString("uri");
        boolean playable = VIDEO_ID.matcher(videoId).matches();
        List<Gear> gears = ordinaryGears(video);
        if (mode == DownloadMode.ORIGINAL || mode == DownloadMode.BEST) {
            DownloadNetwork settings = DownloadNetwork.ACTIVE.get();
            Asset original = null;
            for (int round = 0; playable && original == null && round < ORIGINAL_ROUNDS; round++) {
                if (round > 0) Thread.sleep(2_000L * round);
                original = resolveOriginal(work, detail, videoId, gears, inspector, check);
            }
            if (original == null && settings != null && !settings.fallback()) {
                throw new IOException("没有取到原画（“原画回退”已关闭）");
            }
            if (original != null && settings != null && !settings.sharper()) return original;
            Asset other = null;
            // Only ask for more when something could actually have more pixels than the original.
            if (playable && (original == null || shortEdge(original) < 1080)) {
                other = enlarged(work, detail, videoId, gears, inspector, check);
            }
            long have = Math.max(original == null ? 0 : original.info().pixels(), other == null ? 0 : other.info().pixels());
            if (have == 0 || gears.stream().anyMatch(gear -> gear.pixels() > have)) {
                try {
                    Asset listed = resolveOrdinary(work, detail, gears, mode, inspector, check);
                    if (other == null || QUALITY.compare(listed, other) > 0) other = listed;
                } catch (IOException exception) {
                    if (original == null && other == null) throw exception;
                }
            }
            if (original != null && (other == null || other.info().pixels() <= original.info().pixels())) return original;
            if (other == null) throw new IOException("没有找到可下载的画质");
            if (original != null) trace("超清替代: " + shortEdge(original) + "p → " + shortEdge(other) + "p");
            return other;
        }
        if (mode.target == 0) return resolveOrdinary(work, detail, gears, mode, inspector, check);
        List<Asset> candidates = new ArrayList<>();
        IOException none = null;
        try {
            candidates.add(resolveOrdinary(work, detail, gears, mode, inspector, check));
        } catch (IOException exception) {
            none = exception;
        }
        if (playable) {
            Asset original = resolveOriginal(work, detail, videoId, gears, inspector, check);
            if (original != null) candidates.add(original);
            Asset enlarged = enlarged(work, detail, videoId, gears, inspector, check);
            if (enlarged != null) candidates.add(enlarged);
        }
        Comparator<Asset> closest = Comparator
                .comparingInt((Asset asset) -> proximity(shortEdge(asset), mode.target))
                .thenComparingLong(asset -> asset.info().bandwidth(asset.size())).thenComparing(QUALITY);
        Asset chosen = candidates.stream().max(closest).orElse(null);
        if (chosen == null) throw none != null ? none : new IOException("没有找到可下载的画质");
        return chosen;
    }

    /** One quality the download card can offer: the mode that selects it, and the file it stands for. */
    record Option(DownloadMode mode, int width, int height, long size) {}

    /** The qualities a video really has, found the same way the download picks them. */
    static List<Option> options(WorkInfo item, int clip, Inspector inspector, Check check) throws InterruptedException {
        // A post is described by one of its clips; {@code clip} is -1 for a plain video.
        JSONObject video = clip < 0 ? item.video() : item.clips().get(clip);
        String videoId = video.optJSONObject("play_addr") == null
                ? "" : video.optJSONObject("play_addr").optString("uri");
        Work work = new Work("video", item.id());
        Detail detail = new Detail(video, item.title());
        List<Gear> gears = ordinaryGears(video);
        Asset original = null;
        Asset enlarged = null;
        if (VIDEO_ID.matcher(videoId).matches()) {
            original = resolveOriginal(work, detail, videoId, gears, inspector, check);
            enlarged = enlarged(work, detail, videoId, gears, inspector, check);
        }
        takeTrace();
        var options = new ArrayList<Option>();
        if (original != null) {
            options.add(new Option(DownloadMode.ORIGINAL, original.info().width(), original.info().height(),
                    original.size()));
        }
        for (DownloadMode mode : DownloadMode.CHOICES) {
            if (mode.target == 0) continue;
            Option best = null;
            long rate = -1;
            for (Gear gear : gears) {
                if (Math.abs(gear.shortEdge() - mode.target) > mode.target / 20 || gear.bitrate() <= rate) continue;
                int longEdge = (int) (gear.pixels() / gear.shortEdge());
                boolean wide = video.optInt("width") > video.optInt("height");
                best = new Option(mode, wide ? longEdge : gear.shortEdge(), wide ? gear.shortEdge() : longEdge,
                        gear.size());
                rate = gear.bitrate();
            }
            if (enlarged != null && Math.abs(shortEdge(enlarged) - mode.target) <= mode.target / 20
                    && enlarged.info().bandwidth(enlarged.size()) > rate) {
                best = new Option(mode, enlarged.info().width(), enlarged.info().height(), enlarged.size());
                rate = enlarged.info().bandwidth(enlarged.size());
            }
            if (best == null) continue;
            if (original != null && Math.abs(shortEdge(original) - mode.target) <= mode.target / 20
                    && original.info().bandwidth(original.size()) > rate) {
                best = new Option(mode, original.info().width(), original.info().height(), original.size());
            }
            options.add(best);
        }
        return options;
    }

    private static int shortEdge(Asset asset) {
        return Math.min(asset.info().width(), asset.info().height());
    }

    /** The playback route's 1080p version, which can have more pixels than what was uploaded; null if unavailable. */
    private static Asset enlarged(Work work, Detail detail, String videoId, List<Gear> gears, Inspector inspector,
                                  Check check) throws InterruptedException {
        for (String route : ORIGINAL_ROUTES) {
            check.run();
            URI entry = URI.create(route + "?video_id=" + videoId + "&ratio=1080p&line=0");
            try {
                Probe found = sizeProbe(entry, check);
                if (found == null) continue;
                Asset asset = probe(work, detail, found.uri(), false, gears, new LinkedHashSet<>(), inspector, check);
                if (asset != null) return asset;
            } catch (IOException unavailable) {
                trace("1080p 线路失败: " + entry.getHost() + " " + describe(unavailable));
            }
        }
        return null;
    }

    private static Asset resolveOriginal(Work work, Detail detail, String videoId, List<Gear> gears,
                                         Inspector inspector, Check check)
            throws InterruptedException {
        // Every playback route is resolved at once: a one-byte range request finds the media file, then its header is
        // read for resolution, frame rate and codec. All routes finish before the best file by those is chosen.
        DownloadNetwork network = DownloadNetwork.ACTIVE.get();
        var pool = java.util.concurrent.Executors.newFixedThreadPool(ORIGINAL_ROUTES.size());
        var finished = new java.util.concurrent.ExecutorCompletionService<Asset>(pool);
        Asset best = null;
        try {
            for (String route : ORIGINAL_ROUTES) {
                URI entry = URI.create(route + "?video_id=" + videoId + "&ratio=default&line=0");
                finished.submit(() -> {
                    DownloadNetwork.ACTIVE.set(network);
                    try {
                        Probe found = sizeProbe(entry, check);
                        if (found == null) return null;
                        return probe(work, detail, found.uri(), true, gears, new LinkedHashSet<>(), inspector, check);
                    } catch (IOException exception) {
                        throw new IOException(entry.getHost() + " " + describe(exception), exception);
                    } finally {
                        DownloadNetwork.ACTIVE.remove();
                    }
                });
            }
            for (int index = 0; index < ORIGINAL_ROUTES.size(); index++) {
                check.run();
                try {
                    Asset asset = finished.take().get();
                    if (asset != null && (best == null || QUALITY.compare(asset, best) > 0)) best = asset;
                } catch (java.util.concurrent.ExecutionException failure) {
                    // The other official playback route can resolve independently.
                    trace("原画线路失败: " + describe(failure.getCause()));
                }
            }
        } finally {
            pool.shutdownNow();
        }
        if (best == null) trace("两条原画线路都失败");
        return best;
    }

    private static final int ORIGINAL_ROUNDS = 3;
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
                    || !type.toLowerCase(Locale.ROOT).startsWith("video/")) {
                // Thrown so the log says what the route answered.
                throw new IOException("HTTP " + head.status() + " " + type + " 来自 " + head.uri().getHost());
            }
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
        // At or above the target beats anything below it; then the nearer the better.
        return edge <= 0 ? Integer.MIN_VALUE : edge >= target ? 1_000_000 - (edge - target) : edge;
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
                List<JSONObject> clips = new ArrayList<>();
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
                        clips.add(kind == Frame.IMAGE ? null : image.optJSONObject("video"));
                    } else {
                        images.add(List.of());
                        motions.add(List.of());
                        frames.add(Frame.IMAGE);
                        clips.add(null);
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
                        motions, frames, clips);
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
            // The official playback route hands out third-party CDN nodes too. Those are followed over verified TLS;
            // cookies are never sent to them, see DownloadNetwork.cookie.
            boolean trusted = allowed(current) || REACHED.contains(current.getAuthority());
            if (!trusted && jumps > 0 && uri.getPath().contains("/aweme/v1/play/") && publicHttps(current)) {
                REACHED.add(current.getAuthority());
                trusted = true;
            }
            if (!trusted) {
                throw new IOException("抖音返回了无法确认的媒体地址 " + current.getScheme() + "://" + current.getAuthority());
            }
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

    /** Hosts the official playback route has redirected to, so later range requests may use them directly. */
    private static final Set<String> REACHED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static boolean publicHttps(URI uri) {
        String host = uri.getHost();
        return "https".equalsIgnoreCase(uri.getScheme()) && host != null && uri.getUserInfo() == null
                && host.contains(".") && !host.matches("[0-9.]+") && !host.startsWith("[")
                && !host.toLowerCase(Locale.ROOT).endsWith(".local");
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
