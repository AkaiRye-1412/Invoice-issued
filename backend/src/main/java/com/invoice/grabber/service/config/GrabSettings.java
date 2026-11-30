package com.invoice.grabber.service.config;

import com.invoice.grabber.infra.mail.MailCredentials;
import com.invoice.grabber.service.filter.FilterCriteria;

/**
 * 一轮抓取使用的配置快照（04 §3.5 业务规则 3 / Q2）。
 *
 * <p>为什么要快照而不是每步现读库：用户完全可能在抓取过程中打开配置页改条件并保存，
 * 若中途现读，会出现"前半轮按旧条件筛、后半轮按新条件筛"的错乱，甚至把刚改掉的
 * 保存目录用到一半。快照在 {@code start} 那一刻固定，本轮不再变，只影响下一轮。
 *
 * @param credentials 邮箱 + 已解密授权码（明文只在内存流转）
 * @param criteria    发件人/关键词/时间范围三元组
 * @param saveDir     保存根目录原值；可能为空，由预检阶段判定并中止
 */
public record GrabSettings(MailCredentials credentials, FilterCriteria criteria, String saveDir) {
}
