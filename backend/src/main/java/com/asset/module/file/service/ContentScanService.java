package com.asset.module.file.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * 上传内容的威胁扫描。
 *
 * <p>这里**没有假装接入杀毒软件**：本项目不依赖任何商业引擎，默认跑的是
 * 「文件头 + 内容特征」的启发式检查（{@link Heuristics}），
 * 能挡掉的是一类最常见的东西——把可执行文件、脚本、带宏的文档改名成图片/PDF：
 *
 * <ul>
 *   <li>可执行头：`MZ`(PE) / `ELF` / Mach-O / Java class / `#!` 脚本；</li>
 *   <li>PDF 里带 `/JavaScript` `/JS` `/OpenAction` `/Launch` `/EmbeddedFile`：打开即执行脚本或释放附件；</li>
 *   <li>OLE2 容器里出现 `VBA` / `_VBA_PROJECT`：带宏的 Office 文档；</li>
 *   <li>图片前 2KB 里出现 `<script` / `<?php` / `<%`：图片马（polyglot）；</li>
 *   <li>ZIP 内嵌 `vbaProject.bin`。</li>
 * </ul>
 *
 * <p>如果需要真正的病毒库比对，把 {@code app.scan.clamav.enabled} 打开即可走
 * ClamAV 的 INSTREAM 协议（本机 3310 端口），引擎返回 FOUND 一律拒绝。
 * 生产环境**必须**开启并设 {@code fail-closed=true}：引擎连不上时宁可拒绝上传，
 * 也不能让"扫描器挂了"变成绕过检查的后门。
 *
 * <p>结论会落到 `sys_upload_file.scan_status`（CLEAN / INFECTED / UNAVAILABLE），
 * 让"这个材料当初扫过没有"可追溯——只在内存里判一次、事后无从查证等于没做。
 */
@Service
public class ContentScanService {

    private static final Logger log = LoggerFactory.getLogger(ContentScanService.class);

    public static final String CLEAN = "CLEAN";
    public static final String INFECTED = "INFECTED";
    public static final String UNAVAILABLE = "UNAVAILABLE";

    /** @param status CLEAN / INFECTED / UNAVAILABLE；@param reason 命中原因或引擎异常，便于排查 */
    public record ScanResult(String status, String engine, String reason) {
        public boolean infected() {
            return INFECTED.equals(status);
        }
    }

    private final boolean clamavEnabled;
    private final String clamavHost;
    private final int clamavPort;
    private final int clamavTimeoutMs;
    private final boolean failClosed;

    public ContentScanService(
            @Value("${app.scan.clamav.enabled:false}") boolean clamavEnabled,
            @Value("${app.scan.clamav.host:127.0.0.1}") String clamavHost,
            @Value("${app.scan.clamav.port:3310}") int clamavPort,
            @Value("${app.scan.clamav.timeout-ms:3000}") int clamavTimeoutMs,
            @Value("${app.scan.clamav.fail-closed:false}") boolean failClosed) {
        this.clamavEnabled = clamavEnabled;
        this.clamavHost = clamavHost;
        this.clamavPort = clamavPort;
        this.clamavTimeoutMs = Math.max(500, clamavTimeoutMs);
        this.failClosed = failClosed;
    }

    /**
     * 扫描一个已经落盘的文件。
     *
     * @param file 磁盘路径（大小已在 {@code FileStorageService} 卡过 5MB，可以直接读进内存）
     */
    public ScanResult scan(Path file, String ext) {
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file);
        } catch (IOException e) {
            log.warn("读取待扫描文件失败：{} - {}", file, e.toString());
            return new ScanResult(UNAVAILABLE, "none", "读取文件失败");
        }
        return scan(bytes, ext);
    }

    public ScanResult scan(byte[] bytes, String ext) {
        // ① 先跑本地启发式：不依赖外部进程，永远可用的第一道闸
        String hit = Heuristics.check(bytes, ext);
        if (hit != null) {
            return new ScanResult(INFECTED, "heuristic", hit);
        }
        // ② 再看有没有真引擎
        if (!clamavEnabled) {
            return new ScanResult(CLEAN, "heuristic", null);
        }
        try {
            String reply = clamavInstream(bytes);
            if (reply.contains("FOUND")) {
                return new ScanResult(INFECTED, "clamav", reply.trim());
            }
            return new ScanResult(CLEAN, "clamav", null);
        } catch (Exception e) {
            log.warn("ClamAV 扫描不可用：{}", e.toString());
            if (failClosed) {
                // 失败闭合：引擎挂了不等于文件干净
                return new ScanResult(INFECTED, "clamav", "扫描引擎不可用，已按安全策略拒绝");
            }
            return new ScanResult(UNAVAILABLE, "clamav", "扫描引擎不可用：" + e.getMessage());
        }
    }

    /** ClamAV INSTREAM：`zINSTREAM\\0` + 分块(4 字节大端长度 + 数据) + `zEND` */
    private String clamavInstream(byte[] bytes) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(clamavHost, clamavPort), clamavTimeoutMs);
            socket.setSoTimeout(clamavTimeoutMs);
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            out.write("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII));
            int chunk = 64 * 1024;
            for (int offset = 0; offset < bytes.length; offset += chunk) {
                int len = Math.min(chunk, bytes.length - offset);
                out.writeInt(len);
                out.write(bytes, offset, len);
            }
            out.writeInt(0);
            out.flush();
            byte[] buffer = new byte[512];
            int read = socket.getInputStream().read(buffer);
            return read > 0 ? new String(buffer, 0, read, StandardCharsets.US_ASCII) : "";
        }
    }

    /**
     * 启发式规则集合。
     *
     * <p>为什么按"命中即拒绝"而不是"打分"：这些特征在正常证照/合同图片里**不应出现**，
     * 一旦出现就是蓄意构造；宁可让人重传一张正常图，也不要把可疑文件存进库。
     * 每条命中的原因会写进拒绝文案与 `scan_status` 的相邻字段，便于运营判断。
     */
    static final class Heuristics {

        private Heuristics() {
        }

        static String check(byte[] b, String ext) {
            if (b == null || b.length == 0) return null;
            String e = ext == null ? "" : ext.toLowerCase(Locale.ROOT);

            String exec = executableMagic(b);
            if (exec != null) return "可执行文件特征：" + exec;

            // PDF 允许扩展名带脚本/附件：浏览器打开就会执行，属于"文档即程序"
            if ("pdf".equals(e) || startsWith(b, "%PDF".getBytes(StandardCharsets.US_ASCII))) {
                String pdf = pdfActiveContent(b);
                if (pdf != null) return "PDF 含可执行内容：" + pdf;
            }

            // OLE2（老版 Office 容器）里带 VBA 工程 = 宏文档
            if (startsWith(b, new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0})) {
                String macro = indexOfAscii(b, "_VBA_PROJECT") >= 0 || indexOfAscii(b, "VBA") >= 0
                        ? "VBA" : null;
                if (macro != null) return "Office 文档含宏工程";
            }

            // ZIP 容器内嵌宏
            if (startsWith(b, new byte[]{0x50, 0x4B, 0x03, 0x04}) && indexOfAscii(b, "vbaProject.bin") >= 0) {
                return "压缩包内含宏工程";
            }

            // 图片马：只查前 2KB。缩小范围是为了避开大文件里偶然出现的字节序列，
            // 而"图片 + 脚本"这类构造一定要把脚本放在文件头附近才能被解析器执行。
            int head = Math.min(2048, b.length);
            String headText = new String(b, 0, head, StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
            if (headText.contains("<script") || headText.contains("<?php") || headText.contains("<%")) {
                return "文件头附近含脚本代码";
            }
            return null;
        }

        private static String executableMagic(byte[] b) {
            if (startsWith(b, new byte[]{0x4D, 0x5A})) return "PE/MZ";
            if (startsWith(b, new byte[]{0x7F, 0x45, 0x4C, 0x46})) return "ELF";
            if (startsWith(b, new byte[]{(byte) 0xCF, (byte) 0xFA, (byte) 0xED, (byte) 0xFE})) return "Mach-O";
            if (startsWith(b, new byte[]{(byte) 0xCE, (byte) 0xFA, (byte) 0xED, (byte) 0xFE})) return "Mach-O";
            if (startsWith(b, new byte[]{(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE})) return "Java class";
            if (startsWith(b, new byte[]{0x23, 0x21})) return "脚本 shebang";
            return null;
        }

        private static String pdfActiveContent(byte[] b) {
            // 只在前 512KB 内找：正常合同的这些关键字也就在头部；再往后扫收益很低、耗时线性上升
            int limit = Math.min(b.length, 512 * 1024);
            String text = new String(b, 0, limit, StandardCharsets.ISO_8859_1);
            for (String token : new String[]{"/JavaScript", "/JS", "/OpenAction", "/Launch", "/EmbeddedFile"}) {
                if (text.contains(token)) return token;
            }
            return null;
        }

        private static boolean startsWith(byte[] b, byte[] prefix) {
            if (b.length < prefix.length) return false;
            for (int i = 0; i < prefix.length; i++) {
                if (b[i] != prefix[i]) return false;
            }
            return true;
        }

        private static int indexOfAscii(byte[] b, String needle) {
            byte[] n = needle.getBytes(StandardCharsets.US_ASCII);
            outer:
            for (int i = 0; i <= b.length - n.length; i++) {
                for (int j = 0; j < n.length; j++) {
                    if (b[i + j] != n[j]) continue outer;
                }
                return i;
            }
            return -1;
        }
    }
}
