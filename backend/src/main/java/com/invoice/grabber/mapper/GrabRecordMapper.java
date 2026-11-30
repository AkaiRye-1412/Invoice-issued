package com.invoice.grabber.mapper;

import org.apache.ibatis.annotations.Mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.invoice.grabber.entity.GrabRecordEntity;

/**
 * grab_record 表的数据访问（M6 专用）。
 *
 * <p>纪律：去重查询只在 M6 发生一次（批量），M3/M4 一律不碰 Mapper（02 §3.1 DB-31）。
 */
@Mapper
public interface GrabRecordMapper extends BaseMapper<GrabRecordEntity> {
}
