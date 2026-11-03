package com.workflow.engine.executor;


import com.workflow.engine.engine.NodeExecutor;
import com.workflow.engine.model.NodeResult;
import com.workflow.engine.model.enums.NodeType;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;

@Component
public class HttpExecutor implements NodeExecutor {
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();


    public HttpExecutor(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public NodeType type(){
        return NodeType.HTTP;
    }

    @Override
    public NodeResult execute(String input) {
        long start = System.currentTimeMillis();

        try {
            JsonNode cfg = objectMapper.readTree(input);
            String method = cfg.path("method").asString("GET");
            String url = cfg.path("url").asString(null);
            if (url == null || url.isBlank()) {
                return NodeResult.failure("HTTP节点缺少url",System.currentTimeMillis()-start);

            }
            String body = cfg.path("bodyTemplate").isMissingNode() ? null : cfg.path("bodyTemplate").asString(null);


            HttpRequest.Builder rb =  HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(10));

            if (cfg.has("headers")) {
                cfg.path("headers").properties().forEach(e -> rb.header(e.getKey(),e.getValue().asString("")));
            }
            if ("POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method)) {
                rb.method(method.toUpperCase(),
                        body ==null
                                ? HttpRequest.BodyPublishers.noBody()
                                : HttpRequest.BodyPublishers.ofString(body));
            }else {
                rb.method(method.toUpperCase(),
                        HttpRequest.BodyPublishers.noBody());
            }

            HttpResponse<String> resp = httpClient.send(rb.build(),
                    HttpResponse.BodyHandlers.ofString());

            if (resp.statusCode() / 100 ==2){
                return NodeResult.success(resp.body(),System.currentTimeMillis()-start);
            }
            return NodeResult.failure("HTTP"+resp.statusCode() + ":" + resp.body(),
                    System.currentTimeMillis()-start);
        }catch (Exception e){
            return NodeResult.failure("HTTP请求异常"+e.getMessage(),System.currentTimeMillis()-start);
        }
    }
}
