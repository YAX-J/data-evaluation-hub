package com.hub.pipeline.controller.pipeline;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.hub.pipeline.service.pipeline.PipelineService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 通过真实 MVC 请求绑定检查流水线节点错误的安全边界。 */
class PipelineExceptionHandlerTest {

    /**
     * 运行时标识、空值和缺失值均返回字段路径，其他字段错误保持通用提示。
     *
     * @throws Exception MVC 请求失败。
     */
    @Test
    void onlyExposesRegisteredPluginPath() throws Exception {
        var service = mock(PipelineService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new PipelineController(service))
                .setControllerAdvice(new PipelineExceptionHandler())
                .build();
        String body = """
                {"name":"test","description":"","edges":[],"nodes":[
                  {"id":"one","label":"first","pluginId":"8b2714e0-6591-4c23-af12-77df73300eee","position":{},"config":{}},
                  {"id":"two","label":"second","pluginId":%s,"position":{},"config":{"secret":"private-value"}}
                ]}
                """;
        for (String plugin : new String[] {"\"hub.normalize.text\"", "\"\"", "null"}) {
            mvc.perform(post("/api/v1/projects/p/pipelines")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body.formatted(plugin)))
                    .andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.code").value("INVALID_PAYLOAD"))
                    .andExpect(jsonPath("$.message", containsString("nodes[1].pluginId")))
                    .andExpect(content().string(not(containsString("hub.normalize.text"))))
                    .andExpect(content().string(not(containsString("private-value"))));
        }

        mvc.perform(post("/api/v1/projects/p/pipelines")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body.formatted("\"registered-id\"").replace("second", "")))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.message").value("请求字段不满足接口约束"));
        verifyNoInteractions(service);
    }
}
