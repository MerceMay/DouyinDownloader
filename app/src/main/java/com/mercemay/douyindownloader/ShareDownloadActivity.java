package com.mercemay.douyindownloader;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

import java.util.List;

/**
 * The direct-download share target: queues the shared links with the default settings and closes
 * without showing any screen.
 */
public final class ShareDownloadActivity extends Activity {
    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        CharSequence text = Intent.ACTION_SEND.equals(getIntent().getAction())
                ? getIntent().getCharSequenceExtra(Intent.EXTRA_TEXT) : null;
        List<String> links = DouyinSource.links(text);
        String message;
        if (links.isEmpty()) {
            message = "没有识别到抖音链接";
        } else {
            Enqueue.Result result = Enqueue.defaults(this, links);
            if (result.added() && !Enqueue.start(this)) message = "系统暂时限制后台下载，队列已保留";
            else if (result.added()) message = result.skippedMessage() == null ? "已加入队列" : result.skippedMessage();
            else message = result.skippedMessage();
        }
        Toast.makeText(getApplicationContext(), message, Toast.LENGTH_SHORT).show();
        finish();
    }
}
