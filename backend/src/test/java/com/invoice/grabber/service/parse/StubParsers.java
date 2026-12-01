package com.invoice.grabber.service.parse;

import java.io.IOException;
import java.io.InputStream;

/** 测试专用：固定返回一张「油票 / 100.00」的发票，隔离真实 PDF 解析。 */
public final class StubParsers {

    public static final String CATEGORY = "油票";
    public static final String AMOUNT = "100.00";

    private StubParsers() {
    }

    /** 金额随字节内容变化：内容不同则文件名不同，避免测试里被误判成"同内容重复"。 */
    private static InvoiceInfo infoOf(byte[] pdfBytes) {
        int hash = 0;
        for (byte b : pdfBytes) {
            hash = hash * 31 + b;
        }
        String amount = String.format("%d.00", Math.abs(hash % 100000));
        return new InvoiceInfo("雅科贝思 成品油", true, CATEGORY, amount);
    }

    public static InvoiceParser hit() {
        return new InvoiceParser() {
            @Override
            public InvoiceInfo parse(byte[] pdfBytes) throws IOException {
                return infoOf(pdfBytes);
            }

            @Override
            public InvoiceInfo parse(InputStream in) throws IOException {
                return infoOf(in.readAllBytes());
            }
        };
    }

    /** 内容不含目标抬头：用于验证过滤跳过、不落盘的用例。 */
    public static InvoiceParser miss() {
        return new InvoiceParser() {
            @Override
            public InvoiceInfo parse(byte[] pdfBytes) throws IOException {
                return new InvoiceInfo("", false, CATEGORY, AMOUNT);
            }

            @Override
            public InvoiceInfo parse(InputStream in) throws IOException {
                return new InvoiceInfo("", false, CATEGORY, AMOUNT);
            }
        };
    }

    private static InvoiceInfo info() {
        return new InvoiceInfo("雅科贝思 成品油", true, CATEGORY, AMOUNT);
    }

    /**
     * 固定发票号码的桩：用于验证"不同邮件同一张发票只留一份"。
     * 金额随字节变化，保证两份内容不是同名同大小，从而真正走到"号码去重"这条分支。
     */
    public static InvoiceParser withInvoiceNo(String invoiceNo) {
        return new InvoiceParser() {
            @Override
            public InvoiceInfo parse(byte[] pdfBytes) throws IOException {
                int hash = 0;
                for (byte b : pdfBytes) {
                    hash = hash * 31 + b;
                }
                String amount = String.format("%d.00", Math.abs(hash % 100000));
                return new InvoiceInfo("雅科贝思 成品油 发票号码：" + invoiceNo, invoiceNo, true,
                        CATEGORY, amount, null);
            }

            @Override
            public InvoiceInfo parse(InputStream in) throws IOException {
                return parse(in.readAllBytes());
            }
        };
    }
}
