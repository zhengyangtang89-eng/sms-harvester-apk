package com.smsharvester;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.method.ScrollingMovementMethod;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public class MainActivity extends Activity {

    private static final String UA = "Mozilla/5.0 (Linux; Android 13; Pixel 6) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36";
    private static final Pattern URL_PATTERN = Pattern.compile("https?://[A-Za-z0-9_\\-.:/?&=%#~+,@!$;()\\[\\]{}|^*]{6,300}");
    private static final Pattern KW_PATTERN = Pattern.compile("(?i)(sms|send[_-]?code|verify[_-]?code|vcode|get[_-]?code|mobile[_-]?code|phone[_-]?code|send[_-]?mobile|send[_-]?sms|sendmsg|checkcode|phonecode)");
    private static final Pattern PHONE_PARAM = Pattern.compile("(?i)([?&](?:phone|mobile|tel|phoneNumber|mobilePhone|phoneNum|account|username)=)([^&]*)");
    private static final Pattern FILENAME_PATTERN = Pattern.compile("filename=\"?([^\";]+)\"?", Pattern.CASE_INSENSITIVE);
    private static final String[] GOOD_WORDS = {"发送成功", "验证码已发送", "success", "操作成功", "短信发送成功", "发送短信成功"};
    private static final String[] BAD_WORDS = {"失败", "错误", "频繁", "invalid", "error", "稍后", "上限", "captcha", "验证码错误", "滑动"};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final AtomicBoolean running = new AtomicBoolean(false);
    private EditText urlsInput;
    private EditText phoneInput;
    private EditText threadsInput;
    private CheckBox testBox;
    private TextView logView;
    private Button startBtn;
    private Button stopBtn;
    private ExecutorService pool;
    private File outDir;
    private File apkDir;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("接口采集器");

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (14 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView hint = new TextView(this);
        hint.setText("APK 批量下载 + 静态扫描短信发码接口\n每行一个 APK 下载地址；手机号可选，填了会并发实测接口。");
        hint.setTextSize(13);
        root.addView(hint);

        urlsInput = new EditText(this);
        urlsInput.setHint("https://example.com/app1.apk\nhttps://example.com/app2.apk");
        urlsInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        urlsInput.setMinLines(5);
        urlsInput.setGravity(Gravity.TOP | Gravity.START);
        root.addView(urlsInput, lp(0));

        phoneInput = new EditText(this);
        phoneInput.setHint("手机号（可留空，仅扫描不测试）");
        phoneInput.setInputType(InputType.TYPE_CLASS_PHONE);
        root.addView(phoneInput, lp(6));

        threadsInput = new EditText(this);
        threadsInput.setHint("并发数");
        threadsInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        threadsInput.setText("8");
        root.addView(threadsInput, lp(6));

        testBox = new CheckBox(this);
        testBox.setText("下载后自动实测接口（需要手机号）");
        testBox.setChecked(true);
        root.addView(testBox, lp(6));

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        startBtn = new Button(this);
        startBtn.setText("开始");
        stopBtn = new Button(this);
        stopBtn.setText("停止");
        stopBtn.setEnabled(false);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        btnRow.addView(startBtn, blp);
        btnRow.addView(stopBtn, blp);
        root.addView(btnRow, lp(6));

        logView = new TextView(this);
        logView.setTextSize(11);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setMovementMethod(new ScrollingMovementMethod());
        logView.setTextIsSelectable(true);
        logView.setPadding(pad / 2, pad / 2, pad / 2, pad / 2);
        root.addView(logView, lp(8));

        setContentView(scroll);

        outDir = new File(getExternalFilesDir(null), "output");
        apkDir = new File(getExternalFilesDir(null), "apks");
        outDir.mkdirs();
        apkDir.mkdirs();
        log("输出目录: " + outDir.getAbsolutePath());
        log("APK 目录: " + apkDir.getAbsolutePath());

        startBtn.setOnClickListener(v -> start());
        stopBtn.setOnClickListener(v -> stop());
    }

    private LinearLayout.LayoutParams lp(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = top;
        return p;
    }

    private void log(String s) {
        ui.post(() -> {
            logView.append(s + "\n");
        });
    }

    private void start() {
        if (running.get()) return;
        List<String> urls = new ArrayList<>();
        for (String line : urlsInput.getText().toString().split("\\r?\\n")) {
            String s = line.trim();
            if (s.startsWith("http://") || s.startsWith("https://")) urls.add(s);
        }
        if (urls.isEmpty()) {
            Toast.makeText(this, "请先填入 APK 下载地址", Toast.LENGTH_SHORT).show();
            return;
        }
        int threads = 8;
        try { threads = Math.max(1, Math.min(32, Integer.parseInt(threadsInput.getText().toString().trim()))); } catch (Exception ignored) {}
        String phone = phoneInput.getText().toString().trim();
        boolean autoTest = testBox.isChecked() && phone.matches("\\+?[0-9]{6,15}");
        if (testBox.isChecked() && phone.isEmpty()) log("未填手机号，只做静态扫描，不实测。");

        running.set(true);
        startBtn.setEnabled(false);
        stopBtn.setEnabled(true);
        logView.setText("");
        log("开始: " + urls.size() + " 个 APK, 并发 " + threads + (autoTest ? ", 自动实测已开启" : ", 仅静态扫描"));

        pool = Executors.newFixedThreadPool(threads);
        for (final String u : urls) {
            pool.submit(() -> {
                if (!running.get()) return;
                try {
                    log("[下载] " + u);
                    File apk = downloadApk(u);
                    if (apk == null) return;
                    log("[完成] " + apk.getName() + " (" + (apk.length() / 1024 / 1024) + " MB)");
                    scanApk(apk, phone, autoTest);
                } catch (Exception e) {
                    log("[失败] " + u + " : " + e.getMessage());
                }
            });
        }
        pool.shutdown();
        new Thread(() -> {
            try { pool.awaitTermination(7, TimeUnit.DAYS); } catch (Exception ignored) {}
            ui.post(() -> {
                running.set(false);
                startBtn.setEnabled(true);
                stopBtn.setEnabled(false);
                log("全部完成，结果在: " + outDir.getAbsolutePath());
            });
        }).start();
    }

    private void stop() {
        running.set(false);
        if (pool != null) pool.shutdownNow();
        log("已停止");
        startBtn.setEnabled(true);
        stopBtn.setEnabled(false);
    }

    private File downloadApk(String urlStr) throws Exception {
        String cur = urlStr;
        for (int hop = 0; hop < 6; hop++) {
            if (!running.get()) return null;
            HttpURLConnection c = (HttpURLConnection) new URL(cur).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(60000);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "*/*");
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new IOException("redirect without Location");
                cur = new URL(new URL(cur), loc).toString();
                continue;
            }
            if (code < 200 || code >= 300) {
                c.disconnect();
                throw new IOException("HTTP " + code);
            }
            String name = "app_" + System.currentTimeMillis() + ".apk";
            String cd = c.getHeaderField("Content-Disposition");
            if (cd != null) {
                Matcher m = FILENAME_PATTERN.matcher(cd);
                if (m.find()) name = m.group(1);
            } else {
                String p = new URL(cur).getPath();
                int i = p.lastIndexOf('/');
                if (i >= 0 && i < p.length() - 1) name = p.substring(i + 1);
            }
            name = name.replaceAll("[^A-Za-z0-9._-]", "_");
            if (!name.toLowerCase().endsWith(".apk")) name = name + ".apk";
            if (name.length() > 80) name = name.substring(name.length() - 80);
            File f = new File(apkDir, name);
            if (f.exists()) f = new File(apkDir, System.currentTimeMillis() + "_" + name);
            long total = 0;
            InputStream in = c.getInputStream();
            FileOutputStream out = new FileOutputStream(f);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (!running.get()) { in.close(); out.close(); throw new IOException("已停止"); }
                out.write(buf, 0, n);
                total += n;
                if (total > 300L * 1024 * 1024) { in.close(); out.close(); throw new IOException("文件过大"); }
            }
            in.close();
            out.close();
            c.disconnect();
            return f;
        }
        throw new IOException("重定向过多");
    }

    private void scanApk(File apk, String phone, boolean autoTest) throws Exception {
        String app = apk.getName().replaceAll("(?i)\\.apk$", "").replaceAll("[^A-Za-z0-9._-]", "_");
        Set<String> cand = new TreeSet<>();
        ZipFile zf = new ZipFile(apk);
        try {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                if (!running.get()) break;
                ZipEntry e = en.nextElement();
                String n = e.getName();
                if (!n.matches("classes\\d*\\.dex") && !n.equals("resources.arsc")) continue;
                if (e.getSize() > 60L * 1024 * 1024) continue;
                byte[] data = readEntry(zf, e, 60 * 1024 * 1024);
                if (data == null || data.length == 0) continue;
                String text = new String(data, StandardCharsets.ISO_8859_1);
                Matcher m = URL_PATTERN.matcher(text);
                while (m.find()) {
                    String u = m.group();
                    if (KW_PATTERN.matcher(u).find()) {
                        while (u.endsWith(")") || u.endsWith(",") || u.endsWith(";") || u.endsWith("]") || u.endsWith(".")) {
                            u = u.substring(0, u.length() - 1);
                        }
                        if (u.length() >= 12) cand.add(u);
                    }
                }
            }
        } finally {
            zf.close();
        }
        List<String> urls = new ArrayList<>(cand);
        if (urls.size() > 1500) urls = new ArrayList<>(urls.subList(0, 1500));
        File poolFile = new File(outDir, "ai_" + app + ".json");
        writeRawPool(poolFile, app, urls);
        log("[" + app + "] 候选 " + urls.size() + " 条 -> " + poolFile.getName());

        if (autoTest && phone != null && !phone.isEmpty() && !urls.isEmpty()) {
            List<String[]> verified = testUrls(app, urls, phone);
            if (!verified.isEmpty()) {
                File vf = new File(outDir, "ai_" + app + "_verified.json");
                writeVerified(vf, app, verified);
                log("[" + app + "] 实测通过 " + verified.size() + " 条 -> " + vf.getName());
            } else {
                log("[" + app + "] 实测没有通过的接口");
            }
        }
    }

    private byte[] readEntry(ZipFile zf, ZipEntry e, int limit) {
        try {
            InputStream in = zf.getInputStream(e);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n, total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > limit) break;
                bos.write(buf, 0, n);
            }
            in.close();
            return bos.toByteArray();
        } catch (Exception ex) {
            return null;
        }
    }

    private List<String[]> testUrls(String app, List<String> urls, String phone) {
        List<String[]> ok = new ArrayList<>();
        int limit = Math.min(urls.size(), 60);
        for (int i = 0; i < limit; i++) {
            if (!running.get()) break;
            String u = fillPhone(urls.get(i), phone);
            String[] r1 = request("GET", u, null, null);
            if (isGood(r1)) {
                ok.add(new String[]{"GET", u.replace(phone, "[phone]"), ""});
                continue;
            }
            String body = "phone=" + phone + "&mobile=" + phone + "&tel=" + phone + "&phoneNumber=" + phone;
            String[] r2 = request("POST", u, body, "application/x-www-form-urlencoded");
            if (isGood(r2)) ok.add(new String[]{"POST", u.replace(phone, "[phone]"), body.replace(phone, "[phone]")});
        }
        return ok;
    }

    private String fillPhone(String u, String phone) {
        Matcher m = PHONE_PARAM.matcher(u);
        StringBuffer sb = new StringBuffer();
        boolean hit = false;
        while (m.find()) {
            m.appendReplacement(sb, m.group(1) + phone);
            hit = true;
        }
        m.appendTail(sb);
        if (hit) return sb.toString();
        return u + (u.contains("?") ? "&" : "?") + "phone=" + phone + "&mobile=" + phone + "&tel=" + phone;
    }

    private boolean isGood(String[] r) {
        if (r == null) return false;
        try {
            int code = Integer.parseInt(r[0]);
            if (code < 200 || code >= 300) return false;
        } catch (Exception e) {
            return false;
        }
        String low = r[1].toLowerCase();
        for (String b : BAD_WORDS) if (low.contains(b)) return false;
        for (String g : GOOD_WORDS) if (low.contains(g)) return true;
        return false;
    }

    private String[] request(String method, String urlStr, String body, String contentType) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "*/*");
            if (contentType != null) c.setRequestProperty("Content-Type", contentType);
            if (body != null) {
                c.setDoOutput(true);
                c.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
                c.getOutputStream().close();
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String txt = "";
            if (in != null) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n, total = 0;
                while ((n = in.read(buf)) > 0 && total < 4096) { bos.write(buf, 0, n); total += n; }
                in.close();
                txt = new String(bos.toByteArray(), StandardCharsets.UTF_8);
            }
            return new String[]{String.valueOf(code), txt};
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String js(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\': b.append("\\\\"); break;
                case '"': b.append("\\\""); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.toString();
    }

    private void writeRawPool(File f, String app, List<String> urls) throws IOException {
        StringBuilder sb = new StringBuilder("[\n");
        for (int i = 0; i < urls.size(); i++) {
            if (i > 0) sb.append(",\n");
            sb.append("  {\"desc\":\"").append(js(app)).append("\",\"url\":\"").append(js(urls.get(i)))
              .append("\",\"method\":\"GET\",\"header\":{},\"data\":{}}");
        }
        sb.append("\n]\n");
        FileOutputStream out = new FileOutputStream(f);
        out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        out.close();
    }

    private void writeVerified(File f, String app, List<String[]> items) throws IOException {
        StringBuilder sb = new StringBuilder("[\n");
        for (int i = 0; i < items.size(); i++) {
            String[] it = items.get(i);
            if (i > 0) sb.append(",\n");
            String header = it[0].equals("POST")
                    ? "{\"Content-Type\":\"application/x-www-form-urlencoded\"}"
                    : "{}";
            String data = it[2].isEmpty() ? "{}" : "\"" + js(it[2]) + "\"";
            sb.append("  {\"desc\":\"").append(js(app)).append("\",\"url\":\"").append(js(it[1]))
              .append("\",\"method\":\"").append(it[0]).append("\",\"header\":").append(header)
              .append(",\"data\":").append(data).append("}");
        }
        sb.append("\n]\n");
        FileOutputStream out = new FileOutputStream(f);
        out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        out.close();
    }
}
