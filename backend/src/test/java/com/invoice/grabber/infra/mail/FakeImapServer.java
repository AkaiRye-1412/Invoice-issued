package com.invoice.grabber.infra.mail;

import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 一台最小的假 IMAP 服务器：只实现测试用得到的命令，用来验证"客户端到底发了什么"。
 *
 * <p>为什么需要它：单测只能验证"给定响应怎么解析"，而下面这些只有真跑协议才暴露——
 * <ul>
 *   <li>组合命令 {@code FETCH n:m (UID INTERNALDATE ENVELOPE BODYSTRUCTURE)} 有没有发出去；</li>
 *   <li>扫描阶段有没有偷偷发 {@code BODY[]}/{@code RFC822}（那就等于把正文和附件都拉下来了）；</li>
 *   <li>下载阶段是不是只取目标附件的 section（{@code BODY.PEEK[2]}），而不是整封；</li>
 *   <li>{@code SEARCH SINCE/BEFORE} 的日期是否按放宽后的口径发出。</li>
 * </ul>
 *
 * <p>支持多连接（Jakarta Mail 连接池会按需再开一条，只 accept 一次会报
 * {@code StoreClosedException: failed to create new store connection}，看着像"连接失效"）。
 */
public final class FakeImapServer implements Closeable {

    /** 一封假邮件：头部三件套 + 各 section 的"线上原始字节"（编过码的，如 base64 文本）。 */
    public record Mail(long uid, String internalDate, String envelope, String bodyStructure,
            Map<String, byte[]> sections) {

        public Mail {
            sections = sections == null ? Map.of() : new LinkedHashMap<>(sections);
        }

        public static Mail of(long uid, String internalDate, String envelope, String bodyStructure) {
            return new Mail(uid, internalDate, envelope, bodyStructure, Map.of());
        }
    }

    private final ServerSocket serverSocket = new ServerSocket(0);
    private final List<String> commands = Collections.synchronizedList(new ArrayList<>());

    public FakeImapServer() throws IOException {
        // 端口交给系统分配，避免与开发机上真实占用的 993/143 冲突
    }

    private volatile List<Mail> mails = List.of();
    private volatile String searchResult;

    public int port() {
        return serverSocket.getLocalPort();
    }

    public void setMessages(List<Mail> mails) {
        this.mails = List.copyOf(mails);
    }

    /** {@code null} 时按"全部命中"回应（{@code * SEARCH 1 2 3 …}）。 */
    public void setSearchResult(String searchResult) {
        this.searchResult = searchResult;
    }

    public void start() {
        Thread acceptor = new Thread(this::acceptLoop, "fake-imap-accept");
        acceptor.setDaemon(true);
        acceptor.start();
    }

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

    // ------------------------------------------------------------------ 会话

    private void serve(Socket client) {
        try (Socket socket = client) {
            socket.setSoTimeout(15_000);
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
            OutputStream raw = client.getOutputStream();
            BufferedWriter out = new BufferedWriter(new OutputStreamWriter(raw, StandardCharsets.UTF_8));

            write(out, "* OK [CAPABILITY IMAP4rev1] fake imap ready");
            String line;
            while ((line = in.readLine()) != null) {
                commands.add(line);
                String[] first = line.split(" ", 3);
                String tag = first[0];
                String firstVerb = first.length > 1 ? first[1] : "";
                String rest = first.length > 2 ? first[2] : "";
                boolean uidMode = "UID".equalsIgnoreCase(firstVerb);
                String command;
                String args;
                if (uidMode) {
                    String[] second = rest.split(" ", 2);
                    command = second[0].toUpperCase(Locale.ROOT);
                    args = second.length > 1 ? second[1] : "";
                } else {
                    command = firstVerb.toUpperCase(Locale.ROOT);
                    args = rest;
                }

                switch (command) {
                    case "CAPABILITY" -> {
                        write(out, "* CAPABILITY IMAP4rev1");
                        ok(out, tag, "CAPABILITY");
                    }
                    case "LOGIN" -> ok(out, tag, "LOGIN");
                    case "EXAMINE", "SELECT" -> {
                        write(out, "* " + mails.size() + " EXISTS");
                        write(out, "* 0 RECENT");
                        write(out, "* FLAGS (\\Seen \\Answered \\Flagged \\Deleted \\Draft)");
                        write(out, "* OK [UIDVALIDITY 1] UIDs valid");
                        write(out, "* OK [UIDNEXT " + (100 + mails.size()) + "] Predicted next UID");
                        write(out, tag + " OK [READ-ONLY] " + command + " completed");
                    }
                    case "SEARCH" -> {
                        write(out, searchResult != null ? searchResult : allSequenceNumbers());
                        ok(out, tag, "SEARCH");
                    }
                    case "FETCH" -> {
                        handleFetch(raw, out, tag, uidMode, args);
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

    private String allSequenceNumbers() {
        StringBuilder sb = new StringBuilder("* SEARCH");
        for (int i = 1; i <= mails.size(); i++) {
            sb.append(' ').append(i);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ FETCH

    private void handleFetch(OutputStream raw, BufferedWriter out, String tag, boolean uidMode, String args)
            throws IOException {
        String setToken = args.isEmpty() ? "" : args.split(" ")[0];
        String items = itemsOf(args);
        List<Integer> seqs = uidMode ? seqsForUids(setToken) : parseSet(setToken);

        if (items.contains("BODY.PEEK[") || items.contains("BODY[")) {
            serveBody(raw, out, seqs, items);
            return;
        }
        for (int seq : seqs) {
            Mail mail = mails.get(seq - 1);
            if (items.equalsIgnoreCase("UID")) {
                write(out, "* " + seq + " FETCH (UID " + mail.uid() + ")");
            } else if (items.equalsIgnoreCase("BODYSTRUCTURE")) {
                write(out, "* " + seq + " FETCH (BODYSTRUCTURE " + mail.bodyStructure() + ")");
            } else {
                write(out, "* " + seq + " FETCH (UID " + mail.uid()
                        + " INTERNALDATE \"" + mail.internalDate() + "\""
                        + " ENVELOPE " + mail.envelope()
                        + " BODYSTRUCTURE " + mail.bodyStructure() + ")");
            }
        }
    }

    /** 取 {@code FETCH 1 (…)} 里括号中的条目串。 */
    private static String itemsOf(String args) {
        int left = args.indexOf('(');
        int right = args.lastIndexOf(')');
        return left >= 0 && right > left ? args.substring(left + 1, right) : "";
    }

    /**
     * 按 section 回一段字面量。
     *
     * <p>线上格式：{@code * 1 FETCH (UID 101 BODY[2]<0> {123}<CRLF><123 字节>)}。
     * 字面量必须写原始字节（base64 文本），否则中文附件的字节会被 Writer 的字符集改坏。
     */
    private void serveBody(OutputStream raw, BufferedWriter out, List<Integer> seqs, String items)
            throws IOException {
        int left = items.indexOf('[');
        int right = items.indexOf(']', left);
        String section = left >= 0 && right > left ? items.substring(left + 1, right) : "";
        int offset = 0;
        int length = Integer.MAX_VALUE;
        if (right > 0 && right + 1 < items.length() && items.charAt(right + 1) == '<') {
            int close = items.indexOf('>', right);
            String[] range = items.substring(right + 2, close).split("\\.");
            offset = Integer.parseInt(range[0]);
            if (range.length > 1) {
                length = Integer.parseInt(range[1]);
            }
        }

        for (int seq : seqs) {
            Mail mail = mails.get(seq - 1);
            byte[] body = mail.sections().getOrDefault(section, new byte[0]);
            int start = Math.min(offset, body.length);
            int end = Math.min(body.length, start + length);
            byte[] chunk = Arrays.copyOfRange(body, start, end);

            write(out, "* " + seq + " FETCH (UID " + mail.uid()
                    + " BODY[" + section + "]<" + start + "> {" + chunk.length + "}");
            out.flush();
            raw.write(chunk);
            raw.flush();
            // 字面量结束后同一个响应还没收尾，需要补 ")"
            write(out, ")");
        }
    }

    private List<Integer> seqsForUids(String uidSet) {
        List<Integer> out = new ArrayList<>();
        for (String token : uidSet.split(",")) {
            String value = token.contains(":") ? token.substring(0, token.indexOf(':')) : token;
            long uid = Long.parseLong(value);
            for (int i = 0; i < mails.size(); i++) {
                if (mails.get(i).uid() == uid) {
                    out.add(i + 1);
                }
            }
        }
        return out;
    }

    private static List<Integer> parseSet(String set) {
        List<Integer> out = new ArrayList<>();
        for (String part : set.split(",")) {
            if (part.isBlank()) {
                continue;
            }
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

    // ------------------------------------------------------------------ 输出

    private void ok(BufferedWriter out, String tag, String text) throws IOException {
        write(out, tag + " OK " + text + " completed");
    }

    private void write(BufferedWriter out, String line) throws IOException {
        out.write(line + "\r\n");
        out.flush();
    }

    // ---------------------------------------------------------------- 断言辅助

    public boolean hasCommandMatching(String regex) {
        return commands.stream().anyMatch(c -> c.matches("(?i).*" + regex + ".*"));
    }

    public boolean anyCommandContains(String text) {
        return commands.stream().anyMatch(c -> c.toUpperCase(Locale.ROOT)
                .contains(text.toUpperCase(Locale.ROOT)));
    }

    public List<String> commands() {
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
