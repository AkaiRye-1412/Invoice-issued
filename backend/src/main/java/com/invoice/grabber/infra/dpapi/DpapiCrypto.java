package com.invoice.grabber.infra.dpapi;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.WString;

/**
 * Windows DPAPI 加解密（M1 使用）：密文按当前 Windows 用户绑定，库被拷走也解不开。
 *
 * <p>对应设计：01 §二 M1「加密实现」、02 §1.1。密文 Base64 后存 {@code config.auth_code}（TEXT）。
 * 解密失败必须报 {@code 3003}（不是 {@code 3001}），见 04 §3.5 业务规则 2。
 *
 * <p>为什么用 JNA 而不是 JNI：不需要编译 C 代码，原生库随 jar 走；
 * 但打包时 JNA 的 {@code jna.dll} 需能被解压到临时目录，属 M0 冒烟验证项。
 */
public final class DpapiCrypto {

    /** 不弹任何 UI（后台服务场景必须加，否则首次调用可能卡在系统对话框）。 */
    private static final int CRYPTPROTECT_UI_FORBIDDEN = 0x1;

    private DpapiCrypto() {
    }

    public interface Crypt32 extends Library {
        Crypt32 INSTANCE = Native.load("crypt32", Crypt32.class);

        boolean CryptProtectData(DATA_BLOB pDataIn, WString szDataDescr, DATA_BLOB pOptionalEntropy,
                                 Pointer pvReserved, Pointer pPromptStruct, int dwFlags, DATA_BLOB pDataOut);

        boolean CryptUnprotectData(DATA_BLOB pDataIn, Pointer ppszDataDescr, DATA_BLOB pOptionalEntropy,
                                   Pointer pvReserved, Pointer pPromptStruct, int dwFlags, DATA_BLOB pDataOut);
    }

    public interface Kernel32 extends Library {
        Kernel32 INSTANCE = Native.load("kernel32", Kernel32.class);

        Pointer LocalFree(Pointer hMem);
    }

    /** Win32 DATA_BLOB。字段顺序即内存布局，不能调整。 */
    public static class DATA_BLOB extends Structure {
        public int cbData;
        public Pointer pbData;

        @Override
        protected List<String> getFieldOrder() {
            return List.of("cbData", "pbData");
        }
    }

    public static boolean supported() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    /** 加密并返回 Base64 文本；空串按空串返回（配置里"留空 = 保持原值"由上层判断）。 */
    public static String encrypt(String plain) {
        if (plain == null || plain.isEmpty()) {
            return "";
        }
        byte[] bytes = plain.getBytes(StandardCharsets.UTF_8);
        Memory buffer = new Memory(bytes.length);
        buffer.write(0, bytes, 0, bytes.length);

        DATA_BLOB in = new DATA_BLOB();
        in.cbData = bytes.length;
        in.pbData = buffer;
        DATA_BLOB out = new DATA_BLOB();

        if (!Crypt32.INSTANCE.CryptProtectData(in, null, null, null, null, CRYPTPROTECT_UI_FORBIDDEN, out)) {
            throw new IllegalStateException("DPAPI 加密失败，错误码 " + Native.getLastError());
        }
        try {
            return Base64.getEncoder().encodeToString(out.pbData.getByteArray(0, out.cbData));
        } finally {
            Kernel32.INSTANCE.LocalFree(out.pbData);
        }
    }

    /**
     * 解密 Base64 密文。
     *
     * @throws IllegalStateException 换机器 / 换 Windows 用户 / 密文损坏；调用方转成 {@code 3003}
     */
    public static String decrypt(String cipherBase64) {
        if (cipherBase64 == null || cipherBase64.isEmpty()) {
            return "";
        }
        byte[] cipher;
        try {
            cipher = Base64.getDecoder().decode(cipherBase64);
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("授权码密文不是合法 Base64", ex);
        }
        Memory buffer = new Memory(cipher.length);
        buffer.write(0, cipher, 0, cipher.length);

        DATA_BLOB in = new DATA_BLOB();
        in.cbData = cipher.length;
        in.pbData = buffer;
        DATA_BLOB out = new DATA_BLOB();

        if (!Crypt32.INSTANCE.CryptUnprotectData(in, null, null, null, null, CRYPTPROTECT_UI_FORBIDDEN, out)) {
            throw new IllegalStateException("授权码无法解密（换机或密文损坏），错误码 " + Native.getLastError());
        }
        try {
            return new String(out.pbData.getByteArray(0, out.cbData), StandardCharsets.UTF_8);
        } finally {
            Kernel32.INSTANCE.LocalFree(out.pbData);
        }
    }
}
