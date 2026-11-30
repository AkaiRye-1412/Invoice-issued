package com.invoice.grabber.infra.mail;

import java.net.SocketTimeoutException;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.invoice.grabber.common.BizException;

import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.Folder;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Store;

/**
 * Jakarta Mail（imaps）连接实现（M2）。
 *
 * <p>三个必须守住的点：
 * <ol>
 *   <li><b>证书校验</b>：{@code mail.imaps.ssl.checkserveridentity=true}。JavaMail 默认是
 *       {@code false}，只校验证书链不校验主机名，等于给中间人留了口子。</li>
 *   <li><b>连接 + 登录 10s</b>：socket 连接超时交给 {@code connectiontimeout}；登录阶段
 *       可能卡在"TCP 通了但不回话"，用提交任务 + 超时等待兜死。</li>
 *   <li><b>读 60s</b>：{@code mail.imaps.timeout} 管单次 socket 读，不是总时长——
 *       首次全量扫描上千封也不会被总时长误杀。</li>
 * </ol>
 *
 * <p>超时后的"迟到连接"会被关闭而不是泄漏（{@code abandoned} 标记）。
 */
public final class JakartaMailConnector implements MailConnector, AutoCloseable {

    private static final Logger sys = LoggerFactory.getLogger(JakartaMailConnector.class);

    private final MailEndpoint endpoint;
    private final ExecutorService loginGate = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "imap-login");
        t.setDaemon(true);
        return t;
    });

    public JakartaMailConnector(MailEndpoint endpoint) {
        this.endpoint = endpoint;
    }

    @Override
    public MailConnection connect(MailCredentials credentials) {
        Session session = buildSession();
        AtomicBoolean abandoned = new AtomicBoolean(false);
        long started = System.currentTimeMillis();

        Future<MailConnection> future = loginGate.submit(() -> open(session, credentials, abandoned));
        try {
            MailConnection connection = future.get(endpoint.loginTimeoutMs(), TimeUnit.MILLISECONDS);
            if (connection == null) {
                // 连接在超时后才建立，已被 open() 自己关掉
                throw MailErrors.unreachable(new SocketTimeoutException("登录超时"));
            }
            sys.info("IMAP 已连接：{}@{}:{}（{}ms）", credentials.account(), endpoint.host(),
                    endpoint.port(), System.currentTimeMillis() - started);
            return connection;
        } catch (TimeoutException ex) {
            abandoned.set(true);
            future.cancel(true);
            throw MailErrors.unreachable(new SocketTimeoutException(
                    "连接/登录超过 " + endpoint.loginTimeoutMs() + "ms"));
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof BizException biz) {
                throw biz;
            }
            if (cause instanceof MessagingException me) {
                throw MailErrors.translate(me, true);
            }
            throw new IllegalStateException("IMAP 连接出现未预期异常", cause);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            abandoned.set(true);
            future.cancel(true);
            throw MailErrors.unreachable(ex);
        }
    }

    /** 在 gate 线程里真正建连；任何失败都翻成业务异常抛出。 */
    private MailConnection open(Session session, MailCredentials credentials, AtomicBoolean abandoned)
            throws MessagingException {
        Store store = null;
        try {
            store = session.getStore("imaps");
            store.connect(endpoint.host(), endpoint.port(), credentials.account(), credentials.authCode());

            Folder inbox = store.getFolder(MailEndpoint.INBOX);
            // READ_ONLY：R18 不改动邮件（不改标志位、不删除、不 expunge）
            inbox.open(Folder.READ_ONLY);

            JakartaMailConnection connection = new JakartaMailConnection(store, inbox);
            if (abandoned.get()) {
                // 调用方已判超时，这个连接没人要了，立刻关掉避免泄漏
                connection.close();
                return null;
            }
            return connection;
        } catch (AuthenticationFailedException ex) {
            closeQuietly(store);
            throw MailErrors.translate(ex, true);
        } catch (MessagingException ex) {
            closeQuietly(store);
            throw MailErrors.translate(ex, true);
        } catch (RuntimeException ex) {
            closeQuietly(store);
            throw ex;
        }
    }

    /** 包可见：单测直接断言属性，防止有人"顺手清理"掉证书校验或超时。 */
    Session buildSession() {
        Properties props = new Properties();
        props.put("mail.store.protocol", "imaps");
        props.put("mail.imaps.host", endpoint.host());
        props.put("mail.imaps.port", String.valueOf(endpoint.port()));
        props.put("mail.imaps.ssl.enable", "true");
        // JavaMail 默认不校验主机名，这一行不能省
        props.put("mail.imaps.ssl.checkserveridentity", "true");
        props.put("mail.imaps.ssl.protocols", "TLSv1.2 TLSv1.3");
        props.put("mail.imaps.connectiontimeout", String.valueOf(endpoint.loginTimeoutMs()));
        props.put("mail.imaps.timeout", String.valueOf(endpoint.readTimeoutMs()));
        // 只取需要的部分，避免 M3 扫描时整封拉取（配合 M3 的 header-only 策略）
        props.put("mail.imaps.partialfetch", "true");
        // R18：下载附件用 BODY.PEEK，绝不能因为"取内容"而让服务端把邮件标成已读
        props.put("mail.imaps.peek", "true");
        // QQ 的附件名常带 RFC 2047 编码，不打开会得到一堆 =?UTF-8?B?...?=
        props.put("mail.mime.decodefilename", "true");
        return Session.getInstance(props);
    }

    private static void closeQuietly(Store store) {
        if (store == null) {
            return;
        }
        try {
            if (store.isConnected()) {
                store.close();
            }
        } catch (MessagingException | RuntimeException ignored) {
            // 建连阶段失败，关不掉属正常
        }
    }

    @Override
    public void close() {
        loginGate.shutdownNow();
    }
}
