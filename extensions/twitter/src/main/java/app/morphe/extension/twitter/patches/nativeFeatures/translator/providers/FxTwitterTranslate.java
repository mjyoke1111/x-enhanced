/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.twitter.patches.nativeFeatures.translator.providers;

import static app.morphe.extension.shared.StringRef.str;
import android.os.AsyncTask;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import org.json.JSONObject;

/*
* Credits:  https://github.com/FxEmbed/FxEmbed
*/
public class FxTwitterTranslate implements Translate {
    private static final String BASE_URL = "https://api.fxtwitter.com/piko/status/";
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 15_000;
    private volatile String PROVIDER_NAME = "FxTwitter";

    @Override
    public String getProviderName(){
        return this.PROVIDER_NAME;
    }

    /**
     * Translate the given query to the specified language
     * @param tweetId Tweet Id in long
     * @param query The text to translate
     * @param toLang Target language code
     * @param callback Callback to handle translation result
     */
    @Override
    public void translate(final Long tweetId, final String query, final String toLang, final TranslationCallback callback) {
        new AsyncTask<Void, Void, String>() {
            private Exception error = null;

            @Override
            protected String doInBackground(Void... voids) {
                HttpURLConnection connection = null;
                try {
                    // Construct the full URL
                    String fullUrl = BASE_URL + String.valueOf(tweetId) + "/" + toLang;

                    // Create connection
                    URL url = new URL(fullUrl);
                    connection = (HttpURLConnection) url.openConnection();

                    // Set request headers and bounded timeouts
                    connection.setRequestMethod("GET");
                    connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
                    connection.setReadTimeout(READ_TIMEOUT_MS);

                    int status = connection.getResponseCode();
                    if (status < HttpURLConnection.HTTP_OK || status >= HttpURLConnection.HTTP_MULT_CHOICE) {
                        throw new java.io.IOException("FxTwitter returned HTTP " + status);
                    }

                    // Read the response
                    StringBuilder response = new StringBuilder();
                    try (BufferedReader reader = new BufferedReader(
                            new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            response.append(line);
                        }
                    }

                    // Parse the JSON response
                    return parseTranslationResponse(response.toString());
                } catch (Exception e) {
                    error = e;
                    return null;
                } finally {
                    if (connection != null) {
                        connection.disconnect();
                    }
                }
            }

            @Override
            protected void onPostExecute(String result) {
                if (error != null) {
                    callback.onError(error);
                } else {
                    callback.onTranslationComplete(result);
                }
            }
        }.execute();
    }

    /**
     * Parse the JSON response
     * @param jsonResponse Raw JSON response from Google Translate
     * @return Translated text
     */
    private String parseTranslationResponse(String jsonResponse) {
        try {
            JSONObject jsonObject = new JSONObject(jsonResponse);
            if (jsonObject.has("tweet")) {
                JSONObject tweetObj = jsonObject.getJSONObject("tweet");
                if (tweetObj.has("translation")) {
                    JSONObject translationObj = tweetObj.getJSONObject("translation");
                    this.PROVIDER_NAME = translationObj.getString("provider");
                    return translationObj.getString("text");
                }
            }
            throw new Exception("Translation failed.");
        } catch (Exception e) {
            return str("translate_tweet_error") +": "+ e.getMessage();
        }
    }
}