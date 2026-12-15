package com.yuli.yulight;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 郁光图片编辑器的应用入口。 */
@EnableScheduling
@SpringBootApplication
public class YulightApplication {

    /** 启动 Web API 和后台任务。 */
    public static void main(String[] args) {
        SpringApplication.run(YulightApplication.class, args);
    }
}
