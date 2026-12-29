package com.mercemay.douyindownloader;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.net.Uri;
import android.util.LruCache;
import android.util.Size;
import android.widget.ImageView;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class TaskThumbnails {
    private static final ExecutorService LOADER = Executors.newFixedThreadPool(2);
    private final LruCache<String, Bitmap> cache = new LruCache<>(12 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getAllocationByteCount(); }
    };

    void remember(String url, Bitmap frame) {
        cache.put(url, frame);
    }

    /** Drops the cached preview of a file that was rewritten. */
    void forget(String uri) {
        cache.remove(uri);
    }

    /** Binds the preview of one saved file in the details grid. */
    void bindFile(ImageView view, String uri) {
        view.setTag(uri);
        Bitmap cached = cache.get(uri);
        if (cached != null) {
            show(view, cached);
            return;
        }
        load(view, uri, uri);
    }

    /** Binds a cover; does nothing when the view already shows this task's cover, so rows never flicker. */
    void bind(ImageView view, QueueDb.Task task, int fallback) {
        String uri = task.resultUri();
        String key = uri.isEmpty() ? task.url() : uri;
        Bitmap cached = cache.get(key);
        if (cached == null) cached = cache.get(task.url());
        Object shown = view.getTag(R.id.task_cover);
        if (cached != null) {
            if (shown != cached) show(view, cached);
            view.setTag(key);
            return;
        }
        if (key.equals(view.getTag()) && shown != null) return;
        view.setTag(key);
        view.setTag(R.id.task_cover, null);
        view.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        view.setPadding(dp(view, 20), dp(view, 20), dp(view, 20), dp(view, 20));
        view.setColorFilter(view.getContext().getColor(R.color.on_surface_faint));
        view.setImageResource(fallback);
        if (uri.isEmpty()) return;
        load(view, uri, key);
    }

    private void load(ImageView view, String uri, String key) {
        ContentResolver resolver = view.getContext().getContentResolver();
        LOADER.execute(() -> {
            try {
                Uri target = Uri.parse(uri);
                Bitmap loaded;
                if ("file".equals(target.getScheme())) {
                    java.io.File file = new java.io.File(target.getPath());
                    String name = file.getName().toLowerCase(java.util.Locale.ROOT);
                    boolean video = name.endsWith(".mp4") || name.endsWith(".mov") || name.endsWith(".webm");
                    loaded = video ? android.media.ThumbnailUtils.createVideoThumbnail(file, new Size(240, 320), null)
                            : android.media.ThumbnailUtils.createImageThumbnail(file, new Size(240, 320), null);
                } else {
                    loaded = resolver.loadThumbnail(target, new Size(240, 320), null);
                }
                cache.put(key, loaded);
                view.post(() -> { if (key.equals(view.getTag())) show(view, loaded); });
            } catch (IOException | SecurityException | IllegalArgumentException ignored) {
                // Unavailable previews keep their media icon.
            }
        });
    }

    private static void show(ImageView view, Bitmap bitmap) {
        view.setTag(R.id.task_cover, bitmap);
        view.clearColorFilter();
        view.setPadding(0, 0, 0, 0);
        view.setScaleType(ImageView.ScaleType.CENTER_CROP);
        view.setImageBitmap(bitmap);
    }

    private static int dp(ImageView view, int value) {
        return Math.round(value * view.getResources().getDisplayMetrics().density);
    }
}
