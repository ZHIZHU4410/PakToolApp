package com.modtool.pak;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.method.ScrollingMovementMethod;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final String TUTORIAL_URL =
            "https://www.bilibili.com/video/BV1NUg36iEvL/";
    private static final String QQ_NUMBER = "744122858";

    private static final int REQ_CONV_IN = 1;
    private static final int REQ_CONV_GAME = 2;
    private static final int REQ_CONV_OUT = 3;
    private static final int REQ_INFO_IN = 4;

    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private Uri convIn, convGame, convOut;
    private Uri infoIn;

    private TextView[] tabs;
    private ScrollView[] views;

    private RadioButton rbAuto, rbManual;
    private EditText etConvKey;
    private Button btnConvGame;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        tabs = new TextView[]{
                findViewById(R.id.tabConvert),
                findViewById(R.id.tabInfo),
                findViewById(R.id.tabIntro)
        };
        views = new ScrollView[]{
                findViewById(R.id.viewConvert),
                findViewById(R.id.viewInfo),
                findViewById(R.id.viewIntro)
        };
        for (int i = 0; i < tabs.length; i++) {
            final int idx = i;
            tabs[i].setOnClickListener(v -> setTab(idx));
        }
        setTab(0);

        rbAuto = findViewById(R.id.rbAuto);
        rbManual = findViewById(R.id.rbManual);
        etConvKey = findViewById(R.id.etConvKey);
        btnConvGame = findViewById(R.id.btnConvGame);
        RadioGroup rg = findViewById(R.id.rgKeySource);
        rg.setOnCheckedChangeListener((group, checkedId) -> updateKeyMode());
        updateKeyMode();

        setLogScroll(findViewById(R.id.tvLogConv));

        findViewById(R.id.btnConvIn).setOnClickListener(v -> pickFile(REQ_CONV_IN));
        findViewById(R.id.btnConvGame).setOnClickListener(v -> pickFile(REQ_CONV_GAME));
        findViewById(R.id.btnConvOut).setOnClickListener(v -> pickCreate(REQ_CONV_OUT, "转换结果.pak"));
        findViewById(R.id.btnConvGo).setOnClickListener(v -> doConvert());

        findViewById(R.id.btnInfoIn).setOnClickListener(v -> pickFile(REQ_INFO_IN));
        findViewById(R.id.btnInfoGo).setOnClickListener(v -> doInfo());

        findViewById(R.id.btnIntroTutorial).setOnClickListener(v -> openTutorial());
        findViewById(R.id.btnIntroQQ).setOnClickListener(v -> copyQq());
    }

    // ------------------------------------------------------------ 界面基础

    private void setLogScroll(TextView tv) {
        tv.setMovementMethod(new ScrollingMovementMethod());
    }

    private void setTab(int idx) {
        for (int i = 0; i < tabs.length; i++) {
            boolean active = i == idx;
            tabs[i].setTextColor(active ? 0xFFFFFFFF : 0xFF333333);
            tabs[i].setBackgroundColor(active ? 0xFF2E4A62 : 0xFFDDDDDD);
            views[i].setVisibility(active ? View.VISIBLE : View.GONE);
        }
    }

    private void updateKeyMode() {
        boolean auto = rbAuto.isChecked();
        btnConvGame.setEnabled(auto);
        etConvKey.setVisibility(auto ? View.GONE : View.VISIBLE);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private void log(TextView tv, String s) {
        tv.append(s + "\n");
        int offset = tv.getLineCount() * tv.getLineHeight();
        if (offset > tv.getHeight()) {
            tv.scrollTo(0, offset - tv.getHeight());
        }
    }

    private void runBg(String title, TextView log, CheckedRunnable task) {
        log(log, "---- " + title + " ----");
        bg.execute(() -> {
            try {
                task.run(log);
                ui.post(() -> log(log, "完成"));
            } catch (Exception e) {
                ui.post(() -> log(log, "[失败] " + e.getMessage()));
            }
        });
    }

    private interface CheckedRunnable {
        void run(TextView log) throws Exception;
    }

    // ------------------------------------------------------------ 介绍页

    private void openTutorial() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(TUTORIAL_URL)));
        } catch (Exception e) {
            toast("无法打开浏览器");
        }
    }

    private void copyQq() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("QQ", QQ_NUMBER));
            toast("QQ号已复制: " + QQ_NUMBER);
        }
    }

    // ------------------------------------------------------------ 文件选择

    private void pickFile(int req) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, req);
    }

    private void pickCreate(int req, String name) {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/octet-stream");
        i.putExtra(Intent.EXTRA_TITLE, name);
        startActivityForResult(i, req);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        switch (requestCode) {
            case REQ_CONV_IN:
                convIn = uri;
                ((TextView) findViewById(R.id.tvConvIn)).setText(displayName(uri));
                break;
            case REQ_CONV_GAME:
                convGame = uri;
                ((TextView) findViewById(R.id.tvConvGame)).setText(displayName(uri));
                break;
            case REQ_CONV_OUT:
                convOut = uri;
                ((TextView) findViewById(R.id.tvConvOut)).setText(displayName(uri));
                break;
            case REQ_INFO_IN:
                infoIn = uri;
                ((TextView) findViewById(R.id.tvInfoIn)).setText(displayName(uri));
                break;
        }
    }

    private String displayName(Uri uri) {
        String name = null;
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (c != null && c.moveToFirst()) {
                name = c.getString(0);
            }
        } catch (Exception ignored) {
        }
        if (name == null || name.isEmpty()) {
            List<String> seg = uri.getPathSegments();
            name = seg.isEmpty() ? uri.toString() : seg.get(seg.size() - 1);
        }
        return name;
    }

    // ------------------------------------------------------------ 密钥转换

    private void doConvert() {
        if (convIn == null) {
            toast("请先选择旧 mod PAK");
            return;
        }
        if (rbManual.isChecked() && etConvKey.getText().toString().trim().isEmpty()) {
            toast("请输入 64 位密钥");
            return;
        }
        if (rbAuto.isChecked() && convGame == null) {
            toast("请先选择游戏 res.pak");
            return;
        }
        if (convOut == null) {
            toast("请先选择输出位置");
            return;
        }
        boolean manual = rbManual.isChecked();
        String manualKey = etConvKey.getText().toString();
        TextView log = findViewById(R.id.tvLogConv);
        runBg("密钥转换", log, l -> {
            ContentResolver cr = getContentResolver();
            String newStamp;
            if (!manual) {
                try (InputStream in = cr.openInputStream(convGame)) {
                    newStamp = PakCore.parse(in).stamp;
                }
                if (newStamp == null) {
                    throw new PakCore.PakError("游戏 res.pak 是 v0 版本, 没有密钥");
                }
                l.post(() -> log(l, "从游戏 res.pak 提取到密钥: " + newStamp));
            } else {
                newStamp = PakCore.normalizeStamp(manualKey);
            }
            String oldStamp;
            try (InputStream in = cr.openInputStream(convIn)) {
                oldStamp = PakCore.parse(in).stamp;
            }
            try (InputStream in = cr.openInputStream(convIn);
                 OutputStream out = cr.openOutputStream(convOut, "w")) {
                PakCore.convert(in, out, newStamp);
            }
            l.post(() -> {
                log(l, "旧密钥: " + oldStamp);
                log(l, "新密钥: " + newStamp);
                log(l, "输出  : " + displayName(convOut));
            });
        });
    }

    // ------------------------------------------------------------ 查看信息

    private void doInfo() {
        if (infoIn == null) {
            toast("请先选择 PAK 文件");
            return;
        }
        TextView log = findViewById(R.id.tvInfo);
        log(log, "---- 读取信息 ----");
        bg.execute(() -> {
            try (InputStream in = getContentResolver().openInputStream(infoIn)) {
                PakCore.PakInfo info = PakCore.parse(in);
                StringBuilder sb = new StringBuilder();
                sb.append("文件名   : ").append(displayName(infoIn)).append('\n');
                sb.append("PAK 版本 : v").append(info.version).append('\n');
                sb.append("头部大小 : ").append(info.headerSize).append(" 字节\n");
                sb.append("数据大小 : ").append(info.dataSize).append(" 字节\n");
                sb.append("密钥     : ").append(info.stamp == null ? "(无, v0 版本)" : info.stamp).append('\n');
                sb.append("条目数   : ").append(info.entries.size()).append('\n');
                for (PakCore.Entry e : info.entries) {
                    if (e.isDir) {
                        sb.append("  [目录] ").append(e.path).append('\n');
                    } else {
                        sb.append("  [文件] ").append(e.path)
                                .append("  大小=").append(e.size)
                                .append("  校验=").append(String.format("%08x", e.checksum)).append('\n');
                    }
                }
                String text = sb.toString();
                ui.post(() -> log.setText(text));
            } catch (Exception e) {
                ui.post(() -> log(log, "[失败] " + e.getMessage()));
            }
        });
    }
}
