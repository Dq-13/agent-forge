package com.agentforge.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.agentforge.entity.User;

/**
 * 用户 Mapper。
 * <p>
 * 继承 BaseMapper 就自动获得常用 CRUD：
 * insert / deleteById / updateById / selectById / selectList / selectCount / selectPage ...
 * <p>
 * 现在不需要写任何方法 —— 第 1 步的查询用 QueryWrapper 就够了。
 * 等以后需要复杂 SQL（多表关联、统计聚合）时，再在这里加方法或写 XML。
 */
public interface UserMapper extends BaseMapper<User> {

}