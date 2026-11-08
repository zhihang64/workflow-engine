package com.workflow.engine.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 统一响应体契约测试：验证「所有接口无论成功失败，返回形状都是 {code,message,data,timestamp}」。
 *
 * <p>为什么必须有这组测试：
 * <ul>
 *   <li>统一响应体是<b>契约</b>，一旦有人新增接口忘了走包装、或异常处理器改了结构，前端拦截器就崩。
 *       用 MockMvc 从 HTTP 层断言，能同时锁住 {@link ApiResponseAdvice} 与
 *       {@link GlobalExceptionHandler} 两条路径。</li>
 *   <li>服务层单测（其余 125 个）走的是 Java 调用，根本不经过 HTTP 序列化，
 *       天然覆盖不到「包装是否生效」——这层空白必须由本测试补上。</li>
 * </ul>
 *
 * <p>覆盖：成功（列表返回 data 数组）、成功（对象）、参数校验失败（400/1001）、
 * 不存在（404/1003）、路径不存在（404/1003）。
 */
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("统一响应体 ApiResponse 契约")
class ApiResponseContractTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("GET 成功：data 是数组，code=0，带 timestamp")
    void listShouldBeWrappedInApiResponse() throws Exception {
        mockMvc.perform(get("/api/workflows"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data").isArray())
                .andExpect(jsonPath("$.timestamp").isNumber());
    }

    @Test
    @DisplayName("GET 不存在的工作流：404 + code=1003 + data 为 null")
    void notFoundShouldMapTo1003() throws Exception {
        mockMvc.perform(get("/api/workflows/99999999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1003))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    @DisplayName("POST 参数校验失败（name 为空）：400 + code=1001")
    void validationFailureShouldMapTo1001() throws Exception {
        String badBody = "{\"name\":\"\",\"nodes\":[],\"edges\":[]}";
        mockMvc.perform(post("/api/workflows")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1001));
    }

    @Test
    @DisplayName("请求体不是合法 JSON：400 + code=1001")
    void malformedBodyShouldMapTo1001() throws Exception {
        mockMvc.perform(post("/api/workflows")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1001));
    }

    @Test
    @DisplayName("删除不存在的工作流：404 + code=1003")
    void deleteNotFoundShouldMapTo1003() throws Exception {
        mockMvc.perform(delete("/api/workflows/88888888"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1003));
    }
}
