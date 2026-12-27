package de.danoeh.antennapod.ui.screen.plussync;

import android.app.Application;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class)
public class PlusAppUpdateTest {
    private static JSONObject release(int build, String digest, String body) throws JSONException {
        JSONArray assets = new JSONArray();
        assets.put(new JSONObject().put("name", "AntennaPod-plus-watch-build-" + build + ".apk")
                .put("size", 1).put("digest", "sha256:watch").put("browser_download_url", "https://watch"));
        assets.put(new JSONObject().put("name", "AntennaPod-plus-build-" + build + ".apk")
                .put("size", build * 10L).put("digest", digest).put("browser_download_url", "https://phone/" + build));
        return new JSONObject().put("tag_name", "build-" + build).put("body", body).put("assets", assets);
    }

    @Test
    public void picksNewestBuildAndCollectsNews() throws JSONException {
        JSONArray releases = new JSONArray()
                .put(release(43, "sha256:c", "What's new:\r\n- Third\r\n- Small fixes.\r\n\r\nBuilt from commit abc"))
                .put(release(100, "sha256:d", "What's new:\n- Fourth\n- Small fixes.\n\nBuilt from commit def"))
                .put(release(42, "sha256:b", "- Installed already"));
        PlusAppUpdate.Release newest = PlusAppUpdate.newest(releases, 42);
        assertEquals(100, newest.build);
        assertEquals(1000, newest.size);
        assertEquals("d", newest.sha256);
        assertEquals("https://phone/100", newest.url);
        assertEquals(Arrays.asList("Fourth", "Small fixes.", "Third"), newest.news);
    }

    @Test
    public void ignoresUnusableReleases() throws JSONException {
        assertNull(PlusAppUpdate.newest(new JSONArray()
                .put(release(42, "sha256:b", ""))
                .put(release(43, "", ""))
                .put(release(44, "sha256:e", "").put("draft", true))
                .put(new JSONObject().put("tag_name", "3.12.0")), 42));
    }

    @Test
    public void readsBuildFromVersionName() {
        assertEquals(42, PlusAppUpdate.buildOf("3.12.0-plus42"));
        assertEquals(0, PlusAppUpdate.buildOf("3.12.0"));
        assertEquals(0, PlusAppUpdate.buildOf(null));
    }
}
