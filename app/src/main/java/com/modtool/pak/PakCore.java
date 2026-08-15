package com.modtool.pak;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.Adler32;

/**
 * Dead Cells PAK 文件核心逻辑 (纯 Java, 可独立于 Android 运行)。
 *
 * 格式说明 (已用真实文件验证):
 *   头部: "PAK" + 版本(1字节) + 头大小(4LE, 含 DATA 标记) + 数据大小(4LE) + 密钥(64字节ASCII)
 *   根目录: 名称长度(0) + 标志(0x01 目录) + 条目数(4LE)
 *   条目: 名称长度 + 名称 + 标志 | 目录: 条目数+子条目 / 文件: 位置+大小+Adler32校验(各4LE)
 *   "DATA" 标记后为文件数据, 文件数据起始偏移 = 头大小 + 位置
 */
public final class PakCore {
    public static final int V1_HEADER_LEN = 76;
    private static final int CHUNK = 1 << 20;
    private static final Pattern STAMP_RE = Pattern.compile("[0-9a-fA-F]{64}");

    public static class PakError extends Exception {
        public PakError(String message) {
            super(message);
        }
    }

    public static class Entry {
        public String path;
        public boolean isDir;
        public long position;
        public long size;
        public long checksum;
    }

    public static class PakInfo {
        public int version;
        public long headerSize;
        public long dataSize;
        public String stamp; // v0 为 null
        public final List<Entry> entries = new ArrayList<>();
    }

    /** 解包时输出文件的接口 (App 用 SAF, 测试用本地文件)。 */
    public interface FileSink {
        OutputStream open(String path) throws IOException;
    }

    /** 打包时读取目录的接口。 */
    public interface PackSource {
        List<String> listFiles() throws IOException;

        InputStream open(String path) throws IOException;
    }

    private PakCore() {
    }

    // ------------------------------------------------------------ 基础工具

    private static long u32(int v) {
        return v & 0xFFFFFFFFL;
    }

    private static int le32(byte[] b, int off) {
        return (b[off] & 0xFF)
                | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16)
                | ((b[off + 3] & 0xFF) << 24);
    }

    private static void writeLE32(OutputStream out, long v) throws IOException {
        out.write((int) (v & 0xFF));
        out.write((int) ((v >>> 8) & 0xFF));
        out.write((int) ((v >>> 16) & 0xFF));
        out.write((int) ((v >>> 24) & 0xFF));
    }

    private static byte[] readN(InputStream in, int n) throws IOException {
        byte[] buf = new byte[n];
        int got = 0;
        while (got < n) {
            int r = in.read(buf, got, n - got);
            if (r < 0) {
                break;
            }
            got += r;
        }
        if (got < n) {
            byte[] small = new byte[got];
            System.arraycopy(buf, 0, small, 0, got);
            return small;
        }
        return buf;
    }

    private static void copy(InputStream in, OutputStream out, long n) throws IOException {
        byte[] buf = new byte[CHUNK];
        long remaining = n;
        while (remaining > 0) {
            int want = (int) Math.min(CHUNK, remaining);
            int r = in.read(buf, 0, want);
            if (r < 0) {
                throw new IOException("数据区不完整");
            }
            out.write(buf, 0, r);
            remaining -= r;
        }
    }

    private static void copyAll(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[CHUNK];
        int r;
        while ((r = in.read(buf)) > 0) {
            out.write(buf, 0, r);
        }
    }

    private static long adler32(InputStream in) throws IOException {
        Adler32 a = new Adler32();
        byte[] buf = new byte[CHUNK];
        int r;
        while ((r = in.read(buf)) > 0) {
            a.update(buf, 0, r);
        }
        return a.getValue();
    }

    public static String normalizeStamp(String s) throws PakError {
        if (s == null || s.trim().isEmpty()) {
            throw new PakError("密钥为空");
        }
        Matcher m = STAMP_RE.matcher(s.trim());
        if (!m.find()) {
            throw new PakError("找不到 64 位十六进制密钥, 请检查输入");
        }
        return m.group().toLowerCase();
    }

    // ------------------------------------------------------------ 解析

    /**
     * 解析 PAK 头部与条目。调用后输入流停留在数据区起始位置(头大小处)。
     */
    public static PakInfo parse(InputStream in) throws IOException, PakError {
        byte[] head = readN(in, V1_HEADER_LEN);
        if (head.length < 12) {
            throw new PakError("文件太短, 不是有效的 PAK");
        }
        if (head[0] != 'P' || head[1] != 'A' || head[2] != 'K') {
            throw new PakError("魔数错误, 不是 Dead Cells PAK 文件");
        }
        int version = head[3] & 0xFF;
        if (version != 0 && version != 1) {
            throw new PakError("不支持的 PAK 版本: " + version + " (仅支持 v0/v1)");
        }
        int hdrSize = le32(head, 4);
        int dataSize = le32(head, 8);
        if (hdrSize < 16 || (version == 1 && hdrSize < V1_HEADER_LEN)) {
            throw new PakError("头部大小字段异常: " + hdrSize);
        }

        PakInfo info = new PakInfo();
        info.version = version;
        info.headerSize = u32(hdrSize);
        info.dataSize = u32(dataSize);

        if (version == 1) {
            if (head.length < V1_HEADER_LEN) {
                throw new PakError("PAK v1 文件缺少密钥(Stamp)字段");
            }
            info.stamp = new String(head, 12, 64, StandardCharsets.US_ASCII);
            if (!info.stamp.matches("[0-9a-fA-F]{64}")) {
                throw new PakError("密钥字段不是 64 位十六进制字符串");
            }
        }

        byte[] buf = new byte[hdrSize];
        int got = Math.min(head.length, hdrSize);
        System.arraycopy(head, 0, buf, 0, got);
        while (got < hdrSize) {
            int r = in.read(buf, got, hdrSize - got);
            if (r < 0) {
                throw new PakError("文件不完整: 头部区被截断");
            }
            got += r;
        }
        if (buf[hdrSize - 4] != 'D' || buf[hdrSize - 3] != 'A'
                || buf[hdrSize - 2] != 'T' || buf[hdrSize - 1] != 'A') {
            throw new PakError("找不到 \"DATA\" 数据区标记");
        }

        int end = hdrSize - 4;
        int start = (version == 1) ? V1_HEADER_LEN : 12;
        parseEntries(buf, start, end, "", info);

        long total = 0;
        for (Entry e : info.entries) {
            if (!e.isDir) {
                if (e.position + e.size > info.dataSize) {
                    throw new PakError("文件 " + e.path + " 超出数据区范围");
                }
                total += e.size;
            }
        }
        if (total != info.dataSize) {
            throw new PakError("条目大小总和(" + total + ") 与数据区大小(" + info.dataSize + ") 不一致");
        }
        return info;
    }

    private static int parseEntries(byte[] buf, int offset, int end, String prefix, PakInfo info) throws PakError {
        while (offset < end) {
            if (offset + 1 > end) {
                throw new PakError("条目区越界(名称长度)");
            }
            int nlen = buf[offset] & 0xFF;
            offset++;
            if (offset + nlen > end) {
                throw new PakError("条目区越界(名称)");
            }
            String name = new String(buf, offset, nlen, StandardCharsets.US_ASCII);
            offset += nlen;
            if (offset >= end) {
                throw new PakError("条目 " + prefix + name + " 缺少标志字节");
            }
            int flags = buf[offset] & 0xFF;
            offset++;
            String path = prefix + name;

            Entry e = new Entry();
            e.path = path;
            if ((flags & 0x01) != 0) {
                if (offset + 4 > end) {
                    throw new PakError("目录 " + path + "/ 缺少条目数");
                }
                e.isDir = true;
                int count = le32(buf, offset);
                offset += 4;
                info.entries.add(e);
                offset = parseEntries(buf, offset, end, path + "/", info);
            } else {
                if (offset + 12 > end) {
                    throw new PakError("文件 " + path + " 元数据不完整");
                }
                e.position = u32(le32(buf, offset));
                e.size = u32(le32(buf, offset + 4));
                e.checksum = u32(le32(buf, offset + 8));
                offset += 12;
                info.entries.add(e);
            }
        }
        if (offset != end) {
            throw new PakError("条目区解析结束位置不一致: " + offset + " != " + end);
        }
        return offset;
    }

    // ------------------------------------------------------------ 转换密钥

    /** 更换密钥(Stamp): 原样复制文件, 仅替换头部第 12~75 字节。 */
    public static PakInfo convert(InputStream in, OutputStream out, String newStamp)
            throws IOException, PakError {
        byte[] head = readN(in, V1_HEADER_LEN);
        if (head.length < 12) {
            throw new PakError("文件太短, 不是有效的 PAK");
        }
        if (head[0] != 'P' || head[1] != 'A' || head[2] != 'K') {
            throw new PakError("魔数错误, 不是 Dead Cells PAK 文件");
        }
        int version = head[3] & 0xFF;
        if (version == 0) {
            throw new PakError("输入 PAK 是 v0 版本, 没有密钥字段, 无法转换");
        }
        if (head.length < V1_HEADER_LEN) {
            throw new PakError("文件不完整");
        }
        String ns = normalizeStamp(newStamp);
        out.write(head, 0, 12);
        out.write(ns.getBytes(StandardCharsets.US_ASCII));
        copyAll(in, out); // 输入流已越过 76 字节头
        out.flush();
        PakInfo info = new PakInfo();
        info.version = version;
        info.headerSize = u32(le32(head, 4));
        info.dataSize = u32(le32(head, 8));
        info.stamp = ns;
        return info;
    }

    // ------------------------------------------------------------ 解包

    /** 解包到 FileSink, 返回文件数。 */
    public static int extract(InputStream in, FileSink sink) throws IOException, PakError {
        PakInfo info = parse(in); // 解析后流位于数据区起始
        long current = 0; // 相对数据区起点的位置
        int count = 0;
        for (Entry e : info.entries) {
            if (e.isDir) {
                continue;
            }
            if (e.position < current) {
                throw new PakError("文件 " + e.path + " 位置异常(顺序错乱)");
            }
            skip(in, e.position - current);
            OutputStream os = sink.open(e.path);
            try {
                copy(in, os, e.size);
            } finally {
                os.close();
            }
            current = e.position + e.size;
            count++;
        }
        return count;
    }

    private static void skip(InputStream in, long n) throws IOException {
        long remaining = n;
        while (remaining > 0) {
            long skipped = in.skip(remaining);
            if (skipped <= 0) {
                if (in.read() < 0) {
                    throw new IOException("数据区不完整(skip)");
                }
                skipped = 1;
            }
            remaining -= skipped;
        }
    }

    // ------------------------------------------------------------ 打包

    private static final class Node {
        final Map<String, Node> dirs = new TreeMap<>();
        final Map<String, String> files = new TreeMap<>();
    }

    /** 把目录打包为 PAK (带密钥)。返回条目信息。 */
    public static PakInfo pack(PackSource src, OutputStream out, String stamp)
            throws IOException, PakError {
        String ns = normalizeStamp(stamp);
        List<String> files = new ArrayList<>(src.listFiles());
        if (files.isEmpty()) {
            throw new PakError("目录为空");
        }
        Collections.sort(files);

        Map<String, long[]> meta = new LinkedHashMap<>(); // path -> {pos, size, cks}
        long pos = 0;
        for (String p : files) {
            InputStream is = src.open(p);
            long size;
            long cks;
            try {
                size = 0;
                Adler32 a = new Adler32();
                byte[] buf = new byte[CHUNK];
                int r;
                while ((r = is.read(buf)) > 0) {
                    a.update(buf, 0, r);
                    size += r;
                }
                cks = a.getValue();
            } finally {
                is.close();
            }
            meta.put(p, new long[]{pos, size, cks});
            pos += size;
        }
        if (pos > 0x7FFFFFFFL) {
            throw new PakError("数据区超过 2GB, 超出 PAK 格式支持范围");
        }
        long dataSize = pos;

        // 构建目录树
        Node root = new Node();
        for (String p : files) {
            String[] parts = p.split("/");
            Node node = root;
            for (int i = 0; i < parts.length - 1; i++) {
                node = node.dirs.computeIfAbsent(parts[i], k -> new Node());
            }
            node.files.put(parts[parts.length - 1], p);
        }

        // 序列化条目
        ByteArrayOutputStream rootBytes = new ByteArrayOutputStream();
        int rootCount = writeNode(root, meta, rootBytes);
        long hdrSize = V1_HEADER_LEN + 6 + rootBytes.size() + 4;

        out.write('P');
        out.write('A');
        out.write('K');
        out.write(1);
        writeLE32(out, hdrSize);
        writeLE32(out, dataSize);
        out.write(ns.getBytes(StandardCharsets.US_ASCII));
        out.write(0); // 根目录名长度
        out.write(1); // 根目录标志
        writeLE32(out, rootCount);
        out.write(rootBytes.toByteArray());
        out.write('D');
        out.write('A');
        out.write('T');
        out.write('A');

        for (String p : files) {
            InputStream is = src.open(p);
            try {
                copyAll(is, out);
            } finally {
                is.close();
            }
        }
        out.flush();

        PakInfo info = new PakInfo();
        info.version = 1;
        info.headerSize = hdrSize;
        info.dataSize = dataSize;
        info.stamp = ns;
        for (String p : files) {
            long[] m = meta.get(p);
            Entry e = new Entry();
            e.path = p;
            e.position = m[0];
            e.size = m[1];
            e.checksum = m[2];
            info.entries.add(e);
        }
        return info;
    }

    private static int writeNode(Node node, Map<String, long[]> meta, OutputStream out)
            throws IOException, PakError {
        int count = 0;
        for (Map.Entry<String, Node> en : node.dirs.entrySet()) {
            count++;
            byte[] nb = en.getKey().getBytes(StandardCharsets.US_ASCII);
            if (nb.length > 255) {
                throw new PakError("文件名过长: " + en.getKey());
            }
            out.write(nb.length);
            out.write(nb);
            out.write(1);
            ByteArrayOutputStream sub = new ByteArrayOutputStream();
            int subCount = writeNode(en.getValue(), meta, sub);
            writeLE32(out, subCount);
            out.write(sub.toByteArray());
        }
        for (Map.Entry<String, String> en : node.files.entrySet()) {
            count++;
            byte[] nb = en.getKey().getBytes(StandardCharsets.US_ASCII);
            if (nb.length > 255) {
                throw new PakError("文件名过长: " + en.getKey());
            }
            long[] m = meta.get(en.getValue());
            out.write(nb.length);
            out.write(nb);
            out.write(0);
            writeLE32(out, m[0]);
            writeLE32(out, m[1]);
            writeLE32(out, m[2]);
        }
        return count;
    }
}
