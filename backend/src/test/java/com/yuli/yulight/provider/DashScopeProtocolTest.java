package com.yuli.yulight.provider;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DashScopeProtocolTest {

    @Test
    void extractsOnlyImageContentFromACompletedTask() {
        var input = JsonMapper.builder().build().readTree("""
                {"output":{"choices":[{"message":{"content":[
                  {"type":"text","text":"生成完成"},
                  {"type":"image","image":"https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/a.png?Expires=123"}
                ]}}]}}
                """);

        assertThat(DashScopeProtocol.imageUris(input.path("output")))
                .containsExactly(URI.create("https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/a.png?Expires=123"));
    }

    @Test
    void rejectsImageUrlsOutsideTheSupplierObjectStore() {
        for (String url : new String[]{"http://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/a.png",
                "https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com.example.org/a.png",
                "https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com@127.0.0.1/a.png",
                "https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com:8080/a.png"}) {
            assertThatThrownBy(() -> DashScopeProtocol.imageUri(url)).isInstanceOf(ProviderException.class);
        }
    }
}
