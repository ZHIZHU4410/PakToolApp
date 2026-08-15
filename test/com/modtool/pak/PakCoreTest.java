package com.modtool.pak;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.Adler32;

public class PakCoreTest {

    private static void check(boolean ok, String msg) {
        if (!ok) {
            throw new RuntimeException("测试失败: " + msg);
        }
        System.out.println("[通过] " + msg);
    }

    private static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[1 << 20];
            int r;
            while ((r = in.read(buf)) > 0) {
                md.update(buf, 0, r);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    public static void main(String[] args) throws Exception {
        File oldPak = new File(args[0]);
        File newPak = new File(args[1]);

        // 1) 解析 3.5.2.pak
        PakCore.PakInfo info;
        try (InputStream in = new FileInputStream(oldPak)) {
            info = PakCore.parse(in);
        }
        check(info.version == 1, "版本为 v1");
        check("94284a032875dec0eb0de00a31996991983f7187e64023ba2bac68b5d7f0ff0c".equals(info.stamp),
                "解析出 3.5.2 密钥");
        check(info.entries.size() == 3, "条目数为 3 (根目录 + 2 文件)");
        long total = 0;
        for (PakCore.Entry e : info.entries) {
            if (!e.isDir) {
                total += e.size;
            }
        }
        check(total == info.dataSize, "条目大小总和 = 数据区大小 (" + total + ")");

        // 2) 读取 res5.pak 的密钥
        String newStamp;
        try (InputStream in = new FileInputStream(newPak)) {
            newStamp = PakCore.parse(in).stamp;
        }
        check("be9b51cab13f0a0c0f5ccf0512d5e2f6f8661b771743b050d1be108ed2460c7f".equals(newStamp),
                "解析出 3.5.14 密钥");

        // 3) 转换: 3.5.2.pak + 3.5.14 密钥 == res5.pak (逐字节一致)
        File conv = File.createTempFile("conv", ".pak");
        conv.deleteOnExit();
        try (InputStream in = new FileInputStream(oldPak);
             OutputStream out = new FileOutputStream(conv)) {
            PakCore.convert(in, out, newStamp);
        }
        check(sha256(conv).equals(sha256(newPak)), "转换结果与 res5.pak 完全一致");

        // 4) 解包 + 逐文件 Adler32 校验
        File dir = new File(conv.getParentFile(), "extract_test");
        deleteRecursive(dir);
        dir.mkdirs();
        try (InputStream in = new FileInputStream(oldPak)) {
            PakCore.extract(in, path -> {
                File f = new File(dir, path);
                f.getParentFile().mkdirs();
                return new FileOutputStream(f);
            });
        }
        check(new File(dir, "cardIcons.png").exists() && new File(dir, "data.cdb").exists(),
                "解包出 2 个文件");
        for (PakCore.Entry e : info.entries) {
            if (e.isDir) {
                continue;
            }
            Adler32 a = new Adler32();
            try (InputStream in = new FileInputStream(new File(dir, e.path))) {
                byte[] buf = new byte[1 << 20];
                int r;
                while ((r = in.read(buf)) > 0) {
                    a.update(buf, 0, r);
                }
            }
            check(a.getValue() == e.checksum, "校验和一致: " + e.path);
        }

        // 5) 重新打包 == 原文件 (逐字节一致)
        File rep = File.createTempFile("rep", ".pak");
        rep.deleteOnExit();
        List<String> paths = new ArrayList<>();
        collectFiles(dir, "", paths);
        try (OutputStream out = new FileOutputStream(rep)) {
            PakCore.pack(new PakCore.PackSource() {
                @Override
                public List<String> listFiles() {
                    return paths;
                }

                @Override
                public InputStream open(String path) throws java.io.IOException {
                    return new FileInputStream(new File(dir, path));
                }
            }, out, info.stamp);
        }
        check(sha256(rep).equals(sha256(oldPak)), "解包->打包往返与原始文件完全一致");

        // 6) 整行粘贴容错
        check("b11504fde06e80e074107ecc90345d16c4b6e64521e0e2fef9b9c1a7fe49649e"
                        .equals(PakCore.normalizeStamp(
                                "PAK 乱码字节 b11504FDE06E80E074107ECC90345D16C4B6E64521E0E2FEF9B9C1A7FE49649E 结尾")),
                "整行粘贴自动识别密钥(含大小写)");

        System.out.println("========== 全部测试通过 ==========");
    }

    private static void collectFiles(File dir, String prefix, List<String> out) {
        File[] fs = dir.listFiles();
        if (fs == null) {
            return;
        }
        for (File f : fs) {
            if (f.isDirectory()) {
                collectFiles(f, prefix + f.getName() + "/", out);
            } else {
                out.add(prefix + f.getName());
            }
        }
    }

    private static void deleteRecursive(File f) {
        if (f.isDirectory()) {
            File[] fs = f.listFiles();
            if (fs != null) {
                for (File c : fs) {
                    deleteRecursive(c);
                }
            }
        }
        f.delete();
    }
}
