package com.invoice.grabber.service.save;

/**
 * 一次落盘的结局：真的写了新文件，还是判定"内容已在盘上"而跳过。
 *
 * @param file      最终存放这份内容的文件（{@code duplicate=true} 时是原来那个文件，不是新写的）
 * @param duplicate 是否因"同名且同大小"而跳过写入
 */
public record SaveOutcome(SavedFile file, boolean duplicate) {

    public static SaveOutcome written(SavedFile file) {
        return new SaveOutcome(file, false);
    }

    public static SaveOutcome reused(SavedFile file) {
        return new SaveOutcome(file, true);
    }
}
