package com.invoice.grabber.mapper;

import org.apache.ibatis.annotations.Mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.invoice.grabber.entity.ConfigEntity;

/** config 表的数据访问（M1）。 */
@Mapper
public interface ConfigMapper extends BaseMapper<ConfigEntity> {
}
