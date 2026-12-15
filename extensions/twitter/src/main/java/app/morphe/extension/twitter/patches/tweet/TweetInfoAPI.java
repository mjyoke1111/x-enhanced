/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.twitter.patches.tweet;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import app.morphe.extension.crimera.PikoUtils;

public class TweetInfoAPI {
    static final int MAX_CACHE_ENTRIES = 256;
    private static final long WAIT_TIMEOUT_MS = 6_000L;

    private static final Map<String, String> sourceCache = new LinkedHashMap<String, String>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > MAX_CACHE_ENTRIES;
        }
    };
    private static final Set<String> inFlight = new HashSet<>();
    // Guards sourceCache and inFlight without ever being held during network I/O.
    private static final Object lock = new Object();

    private static JSONObject fetchStatusById(String id) {
        HttpURLConnection connection = null;
        JSONObject empty = new JSONObject();

        if (!app.morphe.extension.shared.Utils.isNetworkConnected()) {
            return empty;
        }
        try {
            String apiUrl = "https://api.fxtwitter.com/x/status/" + id;
            URL url = new URL(apiUrl);
            connection = (HttpURLConnection) url.openConnection();

            connection.setRequestMethod("GET");
            connection.setConnectTimeout(5000); // 5 seconds
            connection.setReadTimeout(5000);    // 5 seconds

            int responseCode = connection.getResponseCode();
            if (responseCode != HttpURLConnection.HTTP_OK) {
                PikoUtils.logger("HTTP error code when fetching tweet source: " + responseCode);
                return empty;
            }

            StringBuilder responseBuilder = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    responseBuilder.append(line);
                }
            }
            return new JSONObject(responseBuilder.toString());

        } catch (Exception e) {
            PikoUtils.logger(e);
            return empty;

        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    static String extractSource(JSONObject responseObj) {
        if (responseObj == null || !responseObj.has("tweet")) {
            return null;
        }
        JSONObject tweet = responseObj.optJSONObject("tweet");
        if (tweet == null) {
            return null;
        }
        String src = tweet.optString("source", null);
        return (src != null && !src.isEmpty()) ? src : null;
    }

    static void putCachedSourceForTest(String tweetId, String source) {
        synchronized (lock) {
            sourceCache.put(tweetId, source);
        }
    }

    static int cacheSizeForTest() {
        synchronized (lock) {
            return sourceCache.size();
        }
    }

    static void clearCacheForTest() {
        synchronized (lock) {
            sourceCache.clear();
            inFlight.clear();
        }
    }

    public static void sendRequest(long id) {
        String tweetId = String.valueOf(id);

        synchronized (lock) {
            if (sourceCache.containsKey(tweetId) || !inFlight.add(tweetId)) {
                return;
            }
        }

        new Thread(() -> {
            JSONObject fetched = null;
            try {
                // Execute blocking HTTP I/O outside the synchronized monitor.
                fetched = fetchStatusById(tweetId);
            } finally {
                String src = extractSource(fetched);
                synchronized (lock) {
                    if (src != null) {
                        sourceCache.put(tweetId, src);
                    }
                    inFlight.remove(tweetId);
                    lock.notifyAll();
                }
            }
        }, "TweetInfoAPI-" + tweetId).start();
    }

    public static String getTweetSource(long id) {
        String tweetId = String.valueOf(id);
        try {
            if (!app.morphe.extension.shared.Utils.isNetworkConnected()) {
                return null;
            }
            synchronized (lock) {
                String cached = sourceCache.get(tweetId);
                if (cached != null) {
                    return cached;
                }
                long deadline = System.currentTimeMillis() + WAIT_TIMEOUT_MS;
                while (inFlight.contains(tweetId) && !sourceCache.containsKey(tweetId)) {
                    long remaining = deadline - System.currentTimeMillis();
                    if (remaining <= 0L) {
                        break;
                    }
                    try {
                        lock.wait(remaining);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        PikoUtils.logger("Interrupted while waiting: " + e.getMessage());
                        break;
                    }
                }
                return sourceCache.get(tweetId);
            }
        } catch (Exception e) {
            PikoUtils.logger(e);
            return null;
        }
    }
}
