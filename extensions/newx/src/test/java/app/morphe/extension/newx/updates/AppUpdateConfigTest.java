package app.morphe.extension.newx.updates;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, manifest = Config.NONE)
public final class AppUpdateConfigTest {
    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        AppUpdateConfig.prefs(context).edit().clear().commit();
    }

    @Test
    public void unpatchedDefaultsAreDisabledAndEmpty() {
        assertFalse(AppUpdateConfig.isPatchEnabled());
        assertEquals("", AppUpdateConfig.getBakedFeedUrl());
        assertFalse(AppUpdateConfig.isDirectFeedConfigured(context));
    }

    @Test
    public void customFeedUrlValidatesHttpsAndOverridesDefault() {
        assertTrue(AppUpdateConfig.setCustomFeedUrl(context, "https://updates.example.com/update.json"));
        assertEquals("https://updates.example.com/update.json", AppUpdateConfig.effectiveFeedUrl(context));
        assertTrue(AppUpdateConfig.isDirectFeedConfigured(context));

        // Non-HTTPS or malformed URLs are rejected without overwriting the saved valid URL.
        assertFalse(AppUpdateConfig.setCustomFeedUrl(context, "http://updates.example.com/update.json"));
        assertFalse(AppUpdateConfig.setCustomFeedUrl(context, "not a url"));
        assertNull(AppUpdateConfig.normalizeOptionalHttpsUrl("ftp://updates.example.com/update.json"));
        assertEquals("https://updates.example.com/update.json", AppUpdateConfig.getCustomFeedUrl(context));

        // Blank clears the override.
        assertTrue(AppUpdateConfig.setCustomFeedUrl(context, "   "));
        assertEquals("", AppUpdateConfig.getCustomFeedUrl(context));
        assertFalse(AppUpdateConfig.isDirectFeedConfigured(context));
    }

    @Test
    public void autoCheckPreferenceAndNotificationKeyPersistCleanly() {
        assertTrue(AppUpdateConfig.isAutoCheckEnabled(context));
        AppUpdateConfig.setAutoCheckEnabled(context, false);
        assertFalse(AppUpdateConfig.isAutoCheckEnabled(context));

        // Unpatched build never auto-checks even with auto-check toggled on.
        AppUpdateConfig.setAutoCheckEnabled(context, true);
        assertFalse(AppUpdateConfig.shouldRunAutoCheck(context, System.currentTimeMillis()));

        AppUpdateConfig.setLastCheckMs(context, 123456L);
        assertEquals(123456L, AppUpdateConfig.getLastCheckMs(context));

        assertEquals("", AppUpdateConfig.getLastNotifiedKey(context));
        AppUpdateConfig.setLastNotifiedKey(context, "3.8.0|12.51.0-prod.01");
        assertEquals("3.8.0|12.51.0-prod.01", AppUpdateConfig.getLastNotifiedKey(context));
    }
}
