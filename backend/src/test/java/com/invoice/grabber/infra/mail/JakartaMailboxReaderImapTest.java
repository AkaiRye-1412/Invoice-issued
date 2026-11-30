package com.invoice.grabber.infra.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import jakarta.mail.Folder;
import jakarta.mail.Session;
import jakarta.mail.Store;

/**
 * 用一台**本地假 IMAP 服务器**跑通扫描器的完整协议路径（不走 TLS、不走外网）。
 *
 * <p>为什么值得写这台假服务器：单测只能验证"给定响应怎么解析"，而下面这些只有真跑协议才暴露——
 * <ul>
 *   <li>组合命令 {@code FETCH n:m (UID INTERNALDATE ENVELOPE BODYSTRUCTURE)} 有没有发出去、语法对不对；</li>
 *   <li>有没有偷偷发出 {@code BODY[]} / {@code RFC822}（那就等于把正文和附件都拉下来了）；</li>
 *   <li>{@code SEARCH SINCE/BEFORE} 的日期是否真的按放宽后的日期发出；</li>
 *   <li>{@link org.eclipse.angus.mail.imap.IMAPFolder#doCommand} 里直接取协议是否会和文件夹锁打架。</li>
 * </ul>
 */
class JakartaMailboxReaderImapTest {

    private FakeImapServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = new FakeImapServer();
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.close();
    }

    private MailConnection connect() throws Exception {
        Properties props = new Properties();
        props.put("mail.store.protocol", "imap");
        props.put("mail.imap.host", "127.0.0.1");
        props.put("mail.imap.port", String.valueOf(server.port()));
        props.put("mail.imap.connectiontimeout", "3000");
        props.put("mail.imap.timeout", "5000");
        Session session = Session.getInstance(props);
        Store store = session.getStore("imap");
        store.connect("127.0.0.1", server.port(), "tester", "code");
        Folder inbox = store.getFolder(MailEndpoint.INBOX);
        inbox.open(Folder.READ_ONLY);
        return new JakartaMailConnection(store, inbox);
    }

    @Test
    @DisplayName("整箱扫描：一条 FETCH 取 3 封的头部，绝不发 BODY[]/RFC822")
    void scansAllWithoutFetchingBody() throws Exception {
        try (MailConnection connection = connect()) {
            HeaderScan scan = new JakartaMailboxReader(connection).readHeaders(ScanWindow.ALL, null, null);

            assertEquals(3, scan.scanned());
            assertEquals(3, scan.messages().size());
            assertFalse(scan.cancelled());

            MailMessage first = scan.messages().get(0);
            assertEquals(101L, first.uid());
            assertEquals("发票", first.subject());
            assertEquals(List.of("billing@meituan.com"), first.from());
            assertEquals("1:invoice.pdf", first.attachments().get(0).attachmentId());
            assertEquals("2:logo.jpg", first.attachments().get(1).attachmentId());
        }

        assertTrue(server.hasCommandMatching("FETCH 1:3 \\(UID INTERNALDATE ENVELOPE BODYSTRUCTURE\\)"),
                "应下发组合 FETCH，实际命令：" + server.commands());
        assertFalse(server.anyCommandContains("BODY[]"), "不能拉整封邮件");
        assertFalse(server.anyCommandContains("RFC822"), "不能拉整封邮件");
        assertFalse(server.anyCommandContains("BODY.PEEK"), "扫描阶段不取任何正文");
    }

    @Test
    @DisplayName("有日期范围：先 SEARCH SINCE/BEFORE（日粒度、已放宽），再 FETCH 候选集")
    void searchesBeforeFetching() throws Exception {
        long from = java.time.LocalDate.of(2026, 11, 10).atStartOfDay(java.time.ZoneId.systemDefault())
                .toInstant().toEpochMilli();
        long to = java.time.LocalDate.of(2026, 11, 30).atStartOfDay(java.time.ZoneId.systemDefault())
                .plusDays(1).minusNanos(1).toInstant().toEpochMilli();

        try (MailConnection connection = connect()) {
            HeaderScan scan = new JakartaMailboxReader(connection)
                    .readHeaders(ScanWindow.of(from, to), null, null);

            assertEquals(3, scan.scanned());
        }

        assertTrue(server.anyCommandContains("SEARCH SINCE 9-Nov-2026 BEFORE 2-Dec-2026"),
                "SEARCH 应放宽到 11-09 与 12-02，实际命令：" + server.commands());
        assertTrue(server.hasCommandMatching("FETCH 1:3"), "候选集应一次取完：" + server.commands());
    }

    @Test
    @DisplayName("候选集稀疏时按区间取，不会退化成整箱遍历")
    void sparseCandidatesUseRanges() throws Exception {
        server.setSearchResult("* SEARCH 1 3");

        long from = 1794240000000L;
        try (MailConnection connection = connect()) {
            HeaderScan scan = new JakartaMailboxReader(connection)
                    .readHeaders(ScanWindow.of(from, from + 86_400_000L), null, null);

            assertEquals(2, scan.scanned());
            assertEquals(List.of(101L, 103L), scan.messages().stream().map(MailMessage::uid).toList());
        }

        assertFalse(server.hasCommandMatching("FETCH 1:3 "), "不应把中间没命中的 2 号也取回来");
    }

    @Test
    @DisplayName("空收件箱：0 封，不发 FETCH")
    void emptyInbox() throws Exception {
        server.setMessages(List.of());

        try (MailConnection connection = connect()) {
            HeaderScan scan = new JakartaMailboxReader(connection).readHeaders(ScanWindow.ALL, null, null);
            assertEquals(0, scan.scanned());
            assertTrue(scan.messages().isEmpty());
        }

        assertFalse(server.anyCommandContains("FETCH"));
    }

    // ------------------------------------------------------------ 假服务器

    private static final class FakeImapServer implements Closeable {

        FakeImapServer() throws IOException {
            // 端口由系统分配，避免与开发机上真实占用的 993/143 冲突
        }

        private final ServerSocket serverSocket = new ServerSocket(0);
        private final List<String> commands = Collections.synchronizedList(new ArrayList<>());
        private volatile List<String> messages = List.of(
                "* 1 FETCH (UID 101 INTERNALDATE \"10-Nov-2026 09:00:00 +0800\" "
                + "ENVELOPE (NIL \"=?UTF-8?B?5Y+R56Wo?=\" "
                + "((\"Invoice\" NIL \"billing\" \"meituan.com\")) NIL NIL NIL NIL NIL NIL NIL) "
                + "BODYSTRUCTURE ((\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 20 1 NIL NIL NIL NIL)"
                + "(\"APPLICATION\" \"PDF\" (\"NAME\" \"invoice.pdf\") NIL NIL \"BASE64\" 4096 NIL "
                + "(\"ATTACHMENT\" (\"FILENAME\" \"invoice.pdf\")) NIL NIL)"
                + "(\"IMAGE\" \"JPEG\" (\"NAME\" \"logo.jpg\") NIL NIL \"BASE64\" 512 NIL "
                + "(\"INLINE\" (\"FILENAME\" \"logo.jpg\")) NIL NIL)"
                + " \"MIXED\" (\"BOUNDARY\" \"b1\") NIL NIL NIL))",
                "* 2 FETCH (UID 102 INTERNALDATE \"11-Nov-2026 10:00:00 +0800\" "
                + "ENVELOPE (NIL \"第二个\" NIL NIL NIL NIL NIL NIL NIL NIL) "
                + "BODYSTRUCTURE ((\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 5 1 NIL NIL NIL NIL)"
                + " \"MIXED\" (\"BOUNDARY\" \"b2\") NIL NIL NIL))",
                "* 3 FETCH (UID 103 INTERNALDATE \"12-Nov-2026 11:00:00 +0800\" "
                + "ENVELOPE (NIL \"第三个\" NIL NIL NIL NIL NIL NIL NIL NIL) "
                + "BODYSTRUCTURE ((\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 5 1 NIL NIL NIL NIL)"
                + "(\"APPLICATION\" \"PDF\" (\"NAME\" \"statement.pdf\") NIL NIL \"BASE64\" 10 NIL "
                + "(\"ATTACHMENT\" (\"FILENAME\" \"statement.pdf\")) NIL NIL)"
                + " \"MIXED\" (\"BOUNDARY\" \"b3\") NIL NIL NIL))");
        private volatile String searchResult;

        void setMessages(List<String> messages) {
            this.messages = List.copyOf(messages);
        }

        void setSearchResult(String searchResult) {
            this.searchResult = searchResult;
        }

        int port() {
            return serverSocket.getLocalPort();
        }

        void start() {
            Thread acceptor = new Thread(this::acceptLoop, "fake-imap-accept");
            acceptor.setDaemon(true);
            acceptor.start();
        }

        /** Jakarta Mail 会按需再开连接（连接池），所以必须一直接受，不能只 accept 一次。 */
        private void acceptLoop() {
            while (!serverSocket.isClosed()) {
                try {
                    Socket client = serverSocket.accept();
                    Thread handler = new Thread(() -> serve(client), "fake-imap-conn");
                    handler.setDaemon(true);
                    handler.start();
                } catch (IOException ex) {
                    return;
                }
            }
        }

        private void serve(Socket client) {
            try (Socket socket = client) {
                socket.setSoTimeout(15_000);
                BufferedReader in = new BufferedReader(
                        new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                BufferedWriter out = new BufferedWriter(
                        new OutputStreamWriter(client.getOutputStream(), StandardCharsets.UTF_8));

                write(out, "* OK [CAPABILITY IMAP4rev1] fake imap ready");
                String line;
                while ((line = in.readLine()) != null) {
                    commands.add(line);
                    String[] parts = line.split(" ", 3);
                    String tag = parts[0];
                    String command = parts.length > 1 ? parts[1].toUpperCase(Locale.ROOT) : "";
                    switch (command) {
                        case "CAPABILITY" -> {
                            write(out, "* CAPABILITY IMAP4rev1");
                            ok(out, tag, "CAPABILITY");
                        }
                        case "LOGIN" -> ok(out, tag, "LOGIN");
                        case "EXAMINE", "SELECT" -> {
                            write(out, "* " + messages.size() + " EXISTS");
                            write(out, "* 0 RECENT");
                            write(out, "* FLAGS (\\Seen \\Answered \\Flagged \\Deleted \\Draft)");
                            write(out, "* OK [UIDVALIDITY 1] UIDs valid");
                            write(out, "* OK [UIDNEXT " + (100 + messages.size()) + "] Predicted next UID");
                            write(out, tag + " OK [READ-ONLY] " + command + " completed");
                        }
                        case "SEARCH" -> {
                            write(out, searchResult != null ? searchResult : "* SEARCH 1 2 3");
                            ok(out, tag, "SEARCH");
                        }
                        case "FETCH" -> {
                            // 按请求的序号集合回应，否则"稀疏候选"用例会取到没被请求的邮件
                            for (int seq : parseSet(line.substring(line.indexOf("FETCH ") + 6).split(" ")[0])) {
                                if (seq >= 1 && seq <= messages.size()) {
                                    writeUnchecked(out, messages.get(seq - 1));
                                }
                            }
                            ok(out, tag, "FETCH");
                        }
                        case "LOGOUT" -> {
                            write(out, "* BYE");
                            ok(out, tag, "LOGOUT");
                            return;
                        }
                        default -> ok(out, tag, command.isEmpty() ? "CMD" : command);
                    }
                }
            } catch (IOException ex) {
                // 测试结束时客户端断开属正常
            }
        }

        private static List<Integer> parseSet(String set) {
            List<Integer> out = new ArrayList<>();
            for (String part : set.split(",")) {
                int colon = part.indexOf(':');
                if (colon < 0) {
                    out.add(Integer.parseInt(part));
                    continue;
                }
                int from = Integer.parseInt(part.substring(0, colon));
                String right = part.substring(colon + 1);
                int to = "*".equals(right) ? 1000 : Integer.parseInt(right);
                for (int i = from; i <= to; i++) {
                    out.add(i);
                }
            }
            return out;
        }

        private void writeUnchecked(BufferedWriter out, String line) {
            try {
                write(out, line);
            } catch (IOException ex) {
                throw new IllegalStateException(ex);
            }
        }

        private void ok(BufferedWriter out, String tag, String text) throws IOException {
            write(out, tag + " OK " + text + " completed");
        }

        private void write(BufferedWriter out, String line) throws IOException {
            out.write(line + "\r\n");
            out.flush();
        }

        boolean hasCommandMatching(String regex) {
            return commands.stream().anyMatch(c -> c.matches("(?i).*" + regex + ".*"));
        }

        boolean anyCommandContains(String text) {
            return commands.stream().anyMatch(c -> c.toUpperCase(Locale.ROOT)
                    .contains(text.toUpperCase(Locale.ROOT)));
        }

        List<String> commands() {
            return List.copyOf(commands);
        }

        @Override
        public void close() {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
                // 已关闭
            }
        }
    }
}
