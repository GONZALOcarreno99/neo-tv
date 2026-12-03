package com.gonzalo.neolauncher;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Actualizaciones desde las Releases de GitHub. NEO se instala a sí misma con su ADB («pm install -r»),
 * sin preguntar; Android igual comprueba que el APK tenga la misma firma.
 */
final class Updater {

    private static final String LATEST = "https://api.github.com/repos/GONZALOcarreno99/neo-tv/releases/latest";
    private static final String ASSET = "NeoLauncher.apk";
    private static final long EVERY_MS = 12L * 3600 * 1000;

    /** Versión nueva ya descargada, lista para instalar. */
    static final class Update {
        final File apk;
        final String version;
        Update(File apk, String version) { this.apk = apk; this.version = version; }
    }

    private Updater() { }

    /** Revisa (como mucho cada 6 h salvo force) y descarga si hay algo más nuevo. Llamar en segundo plano. */
    static Update check(Context c, boolean force) throws Exception {
        SharedPreferences p = c.getSharedPreferences("update", Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (!force && now - p.getLong("checked", 0) < EVERY_MS) return null;
        p.edit().putLong("checked", now).apply();

        JSONObject rel = new JSONObject(new String(get(LATEST, 1 << 20), StandardCharsets.UTF_8));
        String tag = rel.optString("tag_name", "");
        if (tag.isEmpty() || tag.equals(p.getString("current_tag", ""))) return null; // esta versión ya se revisó
        String url = null;
        JSONArray assets = rel.optJSONArray("assets");
        for (int i = 0; assets != null && i < assets.length(); i++) {
            JSONObject a = assets.getJSONObject(i);
            if (ASSET.equals(a.optString("name"))) url = a.optString("browser_download_url");
        }
        if (url == null || !url.startsWith("https://github.com/")) return null;

        File dir = c.getExternalFilesDir(null);
        File apk = new File(dir != null ? dir : c.getCacheDir(), "update.apk");
        try (FileOutputStream o = new FileOutputStream(apk)) { o.write(get(url, 50 << 20)); }
        PackageManager pm = c.getPackageManager();
        PackageInfo got = pm.getPackageArchiveInfo(apk.getPath(), 0);
        PackageInfo mine = pm.getPackageInfo(c.getPackageName(), 0);
        if (got == null || !c.getPackageName().equals(got.packageName) || got.versionCode <= mine.versionCode) {
            p.edit().putString("current_tag", tag).apply(); // nada que hacer hasta la próxima versión
            apk.delete();
            return null;
        }
        return new Update(apk, got.versionName);
    }

    private static byte[] get(String url, int max) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(10000);
        h.setReadTimeout(30000);
        h.setInstanceFollowRedirects(true);
        h.setRequestProperty("User-Agent", "neo-tv-updater");
        h.setRequestProperty("Accept", url.contains("api.github.com") ? "application/vnd.github+json" : "application/octet-stream");
        try {
            if (h.getResponseCode() != 200) throw new IOException("HTTP " + h.getResponseCode());
            try (InputStream in = h.getInputStream()) {
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    o.write(buf, 0, n);
                    if (o.size() > max) throw new IOException("archivo demasiado grande");
                }
                return o.toByteArray();
            }
        } finally {
            h.disconnect();
        }
    }
}
