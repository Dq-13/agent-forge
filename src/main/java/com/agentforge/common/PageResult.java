package com.agentforge.common;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.util.List;

/**
 * 通用分页结果。
 * <p>
 * ⚠️ 为什么不直接把 MyBatis-Plus 的 {@code Page<T>} 返回给前端：
 * <ul>
 *   <li>{@code Page} 里有 {@code orders}、{@code optimizeCountSql}、
 *       {@code searchCount}、{@code countId} 等一堆内部参数，
 *       返回出去等于把实现细节暴露给前端（前端会以为这些字段有意义）</li>
 *   <li>换 ORM 或换分页方式时，前端契约会被迫跟着变</li>
 *   <li>暴露越多字段，未来改动越不敢动（兼容性包袱）</li>
 * </ul>
 * 所以只挑前端真正需要的五个字段，其余一律不出去。
 * <p>
 * ⚠️ 字段命名对齐前端的常见约定（records / total / page / size / pages），
 * 而不是 Java 风格的 getContent/getTotalElements。
 *
 * @param <T> 记录类型
 */
@Data
@AllArgsConstructor
public class PageResult<T> {

    /** 当前页的数据 */
    private List<T> records;

    /** 符合条件的总记录数 */
    private long total;

    /** 当前页码（从 1 开始） */
    private long page;

    /** 每页条数 */
    private long size;

    /** 总页数 */
    private long pages;
}
