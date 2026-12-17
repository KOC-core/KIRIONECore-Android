package com.kirionecore.phone;

import android.app.Activity;
import android.os.Bundle;
import android.webkit.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

public class MainActivity extends Activity {
    private WebView web;
    private volatile boolean busy;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setAllowFileAccess(true);
        web.getSettings().setDomStorageEnabled(true);
        getWindow().setStatusBarColor(0xFF060818);
        getWindow().setNavigationBarColor(0xFF060818);
        web.setBackgroundColor(0xFF060818);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return true; }
        });
        web.addJavascriptInterface(new Bridge(), "Pc");
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
    }

    private File covers() { File d = new File(getFilesDir(), "covers"); d.mkdirs(); return d; }

    private void tell(String text, boolean done) {
        runOnUiThread(() -> web.evaluateJavascript("onPc(" + JSONObject.quote(text) + "," + done + ")", null));
    }

    private static byte[] fetch(String url, String method) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setUseCaches(false);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("Connection", "close");
        c.setRequestMethod(method);
        try {
            if (c.getResponseCode() == 403) throw new IOException("Неверный код. Проверьте его на компьютере (F9).");
            if (c.getResponseCode() != 200) throw new IOException("Компьютер ответил: " + c.getResponseCode());
            try (InputStream in = c.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[16384];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                return out.toByteArray();
            }
        } finally { c.disconnect(); }
    }

    private JSONObject pending() {
        try { return new JSONObject(getPreferences(MODE_PRIVATE).getString("fav", "{}")); } catch (JSONException e) { return new JSONObject(); }
    }

    private String url(String path, String extra) {
        android.content.SharedPreferences p = getPreferences(MODE_PRIVATE);
        return "http://" + p.getString("addr", "") + ":8777" + path + "?pin=" + p.getString("pin", "") + extra;
    }

    class Bridge {
        @JavascriptInterface public String load() {
            try { return new String(Files.readAllBytes(new File(getFilesDir(), "library.json").toPath()), StandardCharsets.UTF_8); }
            catch (IOException e) { return "{\"games\":[]}"; }
        }
        @JavascriptInterface public String coverDir() { return "file://" + covers().getAbsolutePath() + "/"; }
        @JavascriptInterface public String address() { return getPreferences(MODE_PRIVATE).getString("addr", ""); }

        @JavascriptInterface public void fav(String id, boolean on) {
            if (!id.matches("[0-9A-F]{16}")) return;
            try { JSONObject p = pending(); p.put(id, on); getPreferences(MODE_PRIVATE).edit().putString("fav", p.toString()).apply(); } catch (JSONException ignored) { }
        }
        @JavascriptInterface public void save(String json) {
            try {
                File tmp = new File(getFilesDir(), "library.tmp");
                Files.write(tmp.toPath(), json.getBytes(StandardCharsets.UTF_8));
                Files.move(tmp.toPath(), new File(getFilesDir(), "library.json").toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) { }
        }

        @JavascriptInterface public void sync(String addr, String pin) {
            if (!addr.matches("[0-9.]{7,15}") || !pin.matches("\\d{6}")) { tell("Проверьте адрес и шесть цифр кода.", false); return; }
            if (busy) return;
            busy = true;
            getPreferences(MODE_PRIVATE).edit().putString("addr", addr).putString("pin", pin).apply();
            new Thread(() -> {
                try {
                    JSONObject p = pending();
                    for (java.util.Iterator<String> it = p.keys(); it.hasNext(); ) {
                        String fid = it.next();
                        try { fetch(url("/fav", "&id=" + fid + "&on=" + (p.getBoolean(fid) ? 1 : 0)), "POST"); }
                        catch (ConnectException | SocketTimeoutException e) { throw e; }
                        catch (IOException ignored) { /* игры уже нет на компьютере */ }
                    }
                    byte[] json = fetch(url("/library", ""), "GET");
                    JSONArray games = new JSONObject(new String(json, StandardCharsets.UTF_8)).getJSONArray("games");
                    for (int i = 0; i < games.length(); i++) {
                        JSONObject g = games.getJSONObject(i);
                        String id = g.getString("id");
                        if (!id.matches("[0-9A-F]{16}")) continue;
                        tell("Загружаю обложки: " + (i + 1) + " из " + games.length(), false);
                        try {
                            byte[] img = fetch(g.isNull("coverUrl") ? url("/cover", "&id=" + id) : g.getString("coverUrl"), "GET");
                            Files.write(new File(covers(), id + ".jpg").toPath(), img);
                        } catch (IOException ignored) { /* игра останется без обложки или со старой */ }
                    }
                    File tmp = new File(getFilesDir(), "library.tmp");
                    Files.write(tmp.toPath(), json);
                    Files.move(tmp.toPath(), new File(getFilesDir(), "library.json").toPath(), StandardCopyOption.REPLACE_EXISTING);
                    getPreferences(MODE_PRIVATE).edit().remove("fav").apply();
                    tell("Готово. Библиотека сохранена в телефоне.", true);
                } catch (Exception e) {
                    String detail = e instanceof ConnectException
                            ? "Не удалось открыть соединение с ПК. Проверьте адрес IPv4, одну сеть Wi-Fi и разрешение KIRIONECORE в брандмауэре Windows (TCP 8777). Нажмите F9 на ПК."
                            : e instanceof SocketTimeoutException
                                ? "Истекло время ожидания ПК. Проверьте, что KIRIONECORE открыт, F9 активирован, телефон и ПК в одной сети Wi-Fi, а TCP-порт 8777 разрешён в брандмауэре."
                                : String.valueOf(e.getMessage());
                    tell(detail, false);
                } finally { busy = false; }
            }).start();
        }

        @JavascriptInterface public void play(String id) {
            if (!id.matches("[0-9A-F]{16}")) return;
            new Thread(() -> {
                try { fetch(url("/play", "&id=" + id), "POST"); tell("Запускаю на компьютере.", false); }
                catch (IOException e) { tell("Компьютер недоступен. Запуск работает только дома.", false); }
            }).start();
        }
    }
}
