package com.agentforge.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MyBatis-Plus 配置。
 * <p>
 * ⚠️ 这个类【必须】有，而且里面的分页插件【必须】注册。
 * <p>
 * 漏了它的后果很隐蔽：
 * {@code selectPage(...)} 不会报错，但也不会分页 —— 它会静默地返回【全部数据】。
 * 你以为在翻页，其实每次都把整张表拉出来了。
 * 数据量小的时候完全看不出来，等表大了才发现性能异常，而且很难联想到是这个原因。
 */
@Configuration
public class MyBatisPlusConfig {

    /**
     * MyBatis-Plus 拦截器链。
     * <p>
     * 分页插件必须显式指定数据库类型（DbType.MYSQL），
     * 否则它不知道用哪种方言生成 LIMIT 语句。
     */
    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
        return interceptor;
    }
}
