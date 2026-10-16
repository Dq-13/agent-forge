package com.agentforge.config;

import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler;
import org.apache.ibatis.reflection.MetaObject;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 审计字段自动填充处理器。
 * <p>
 * 作用：让实体类里标注了 fill 的字段自动填值，业务代码不用每次手动 set。
 * <p>
 * ⚠️ 这个类是 {@code @TableField(fill = ...)} 的【另一半】：
 * 光在 User 实体上写 {@code @TableField(fill = FieldFill.INSERT)} 是没用的 ——
 * 那只是"声明这里要自动填充"，真正干活的是本类的方法。
 * 没有这个 Bean，createTime / updateTime 会一直是 null。
 * <p>
 * 不过即使本类失效，也不会插入失败 —— 因为数据库列是
 * {@code DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP}，数据库会兜底。
 * 这就是「应用层 + 数据库层双保险」的意义。
 */
@Component
public class MyMetaObjectHandler implements MetaObjectHandler {

    /**
     * 插入时填充。
     * <p>
     * 用 strictInsertFill 而不是 setFieldValByName：
     * strict 版本会检查字段是否标注了对应的 fill 类型，只填该填的，
     * 能避免误填（比如往没声明自动填充的字段塞值）。
     */
    @Override
    public void insertFill(MetaObject metaObject) {
        this.strictInsertFill(metaObject, "createTime", LocalDateTime.class, LocalDateTime.now());
        this.strictInsertFill(metaObject, "updateTime", LocalDateTime.class, LocalDateTime.now());
    }

    /**
     * 更新时填充。
     * <p>
     * 只填 updateTime，不碰 createTime —— 创建时间不该在更新时被改动。
     */
    @Override
    public void updateFill(MetaObject metaObject) {
        this.strictUpdateFill(metaObject, "updateTime", LocalDateTime.class, LocalDateTime.now());
    }
}
