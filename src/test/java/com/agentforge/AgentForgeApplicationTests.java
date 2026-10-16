package com.agentforge;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
@MapperScan("com.agentforge.mapper")
class AgentForgeApplicationTests {

    public static void main(String[] args) {
        SpringApplication.run(AgentForgeApplicationTests.class, args);
    }


}
