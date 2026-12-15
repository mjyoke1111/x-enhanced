package app.morphe.extension.twitter.patches.tweet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import app.morphe.extension.twitter.entity.Video;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;

public class PonytailTwitterAuditTest {

    @Test
    public void videoParseResolutionHandlesNullAndExtractsDimensions() {
        assertNull(Video.parseResolution(null));
        assertNull(Video.parseResolution(""));
        assertNull(Video.parseResolution("https://video.twimg.com/ext_tw_video/playlist.m3u8"));
        assertEquals("1280x720", Video.parseResolution("https://video.twimg.com/ext_tw_video/12345/pu/vid/1280x720/abc.mp4"));
        assertEquals("1920x1080", Video.parseResolution("https://video.twimg.com/amplify_video/99/vid/avc1/1920x1080/xyz.mp4"));
    }

    @Test
    public void tweetInfoApiCacheIsBoundedLru() {
        TweetInfoAPI.clearCacheForTest();
        for (int i = 0; i < 400; i++) {
            TweetInfoAPI.putCachedSourceForTest("id_" + i, "Twitter for Android");
        }
        assertEquals(256, TweetInfoAPI.cacheSizeForTest());
        TweetInfoAPI.clearCacheForTest();
    }

    @Test
    public void benchmarkVideoResolutionHoistedPattern() {
        String[] urls = new String[]{
                "https://video.twimg.com/ext_tw_video/12345/pu/vid/1280x720/abc.mp4",
                "https://video.twimg.com/amplify_video/99/vid/avc1/1920x1080/xyz.mp4",
                "https://video.twimg.com/ext_tw_video/playlist.m3u8",
                "https://video.twimg.com/ext_tw_video/555/pu/vid/640x360/clip.mp4"
        };
        int iters = 200_000;
        for (int i = 0; i < 10_000; i++) {
            legacyParseResolution(urls[i & 3]);
            Video.parseResolution(urls[i & 3]);
        }
        int lenBefore = 0;
        long t0 = System.nanoTime();
        for (int i = 0; i < iters; i++) {
            String r = legacyParseResolution(urls[i & 3]);
            if (r != null) lenBefore += r.length();
        }
        long beforeNs = System.nanoTime() - t0;

        int lenAfter = 0;
        long t1 = System.nanoTime();
        for (int i = 0; i < iters; i++) {
            String r = Video.parseResolution(urls[i & 3]);
            if (r != null) lenAfter += r.length();
        }
        long afterNs = System.nanoTime() - t1;
        assertEquals(lenBefore, lenAfter);
        System.out.printf("BENCH_TWITTER_VIDEO_RES before_ms=%.2f after_ms=%.2f speedup=%.2fx%n",
                beforeNs / 1e6, afterNs / 1e6, (double) beforeNs / Math.max(1L, afterNs));
    }

    private static String legacyParseResolution(String url) {
        if (url == null) return null;
        Pattern p = Pattern.compile("/(\\d+x\\d+)/");
        Matcher m = p.matcher(url);
        return m.find() ? m.group(1) : null;
    }
}
