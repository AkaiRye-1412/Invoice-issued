package com.invoice.grabber.service.save;

import java.nio.file.Path;

/**
 * 一个已落盘的文件。
 *
 * @param path         绝对路径
 * @param relativePath 相对保存根目录的路径，形如 {@code 2026/11/发票.pdf}（03 §3.2：入库只存相对路径）
 * @param fileName     实际落盘文件名（已清洗、必要时带重名序号）
 * @param size         字节数
 */
public record SavedFile(Path path, String relativePath, String fileName, long size) {
}
