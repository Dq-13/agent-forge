package com.agentforge.config;

import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.jsontype.impl.LaissezFaireSubTypeValidator;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;

/**
 * Redis 配置。
 * <p>
 * ⚠️ 这个类不只是"配置序列化"，它还是
 * RedisTemplate&lt;String, Object&gt; 这个 Bean 的【唯一来源】。
 * <p>
 * Spring Boot 自动配置只提供 RedisTemplate&lt;Object, Object&gt; 和 StringRedisTemplate，
 * 泛型不同就算不同类型，所以 JwtAuthenticationFilter 注入
 * RedisTemplate&lt;String, Object&gt; 时，没有本类就会启动失败。
 * <p>
 * 序列化器说明：默认 JDK 序列化会把内容存成二进制乱码（\xAC\xED...），
 * redis-cli 里看不懂，也没法和别的语言互通。改成 key 用 String、value 用 JSON。
 */
@Configuration
public class RedisConfig {

    /**
     * 专门给 Redis 用的 ObjectMapper。
     * <p>
     * ⚠️ 不要注入 Spring MVC 的全局 ObjectMapper ——
     * 那个是给 HTTP 用的，我们这里要开启类型信息，
     * 会让 HTTP 的 JSON 里多出 @class 字段，前端会莫名其妙。
     */
    private ObjectMapper redisObjectMapper() {
        ObjectMapper mapper = new ObjectMapper();

        // 1. 支持 Java 8 时间类型（LocalDateTime 等）
        //    不注册这个模块，缓存 User 对象时会抛 InvalidDefinitionException
        mapper.registerModule(new JavaTimeModule());

        // 2. 时间序列化成字符串而不是时间戳数组
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        // 3. 写入类型信息，反序列化时才能还原成原来的类（User 而不是 LinkedHashMap）
        mapper.activateDefaultTyping(
                LaissezFaireSubTypeValidator.instance,
                ObjectMapper.DefaultTyping.NON_FINAL,
                JsonTypeInfo.As.PROPERTY
        );

        return mapper;
    }

    /**
     * 供业务代码使用的 RedisTemplate。
     * <p>
     * 泛型 &lt;String, Object&gt;：key 是字符串（如 "jwt:blacklist:xxx"），
     * value 是任意对象。
     */
    @Bean
    public RedisTemplate<String, Object> redisTemplate(RedisConnectionFactory factory) {
        RedisTemplate<String, Object> template = new RedisTemplate<>();
        template.setConnectionFactory(factory);

        StringRedisSerializer keySerializer = new StringRedisSerializer();
        Jackson2JsonRedisSerializer<Object> valueSerializer =
                new Jackson2JsonRedisSerializer<>(redisObjectMapper(), Object.class);

        template.setKeySerializer(keySerializer);
        template.setHashKeySerializer(keySerializer);
        template.setValueSerializer(valueSerializer);
        template.setHashValueSerializer(valueSerializer);

        template.afterPropertiesSet();
        return template;
    }
}