package com.workflow.engine.engine.sse;


import com.workflow.engine.engine.event.ExecutionStatusEvent;
import com.workflow.engine.engine.event.NodeStatusEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

@Slf4j
@Component
public class SseEventHub {
    private final Map<Long, List<SseEmitter>> subscribers = new ConcurrentHashMap<>();


    public SseEmitter subscribe(Long executionId,long timeoutMs) {
        SseEmitter emitter = new SseEmitter(timeoutMs);

        subscribers.computeIfAbsent(executionId,k -> new CopyOnWriteArrayList<>()).add(emitter);

        emitter.onCompletion(() -> remove(executionId,emitter));
        emitter.onTimeout(() -> {remove(executionId,emitter);emitter.complete();});
        emitter.onError(e -> remove(executionId,emitter));

        log.info("SSE订阅建立:executionId={},当前订阅者 = ｛｝",executionId,subscribers.getOrDefault(executionId,List.of()).size());
        return emitter;
    }


    public void broadcastNodeStatus(NodeStatusEvent event){
        broadcast(event.executionId(),"NODE_STATUS",event);
    }


    /**
     * 广播一条 Agent 单步事件（ReAct 的 Thought/Action/Observation/FinalAnswer）。
     *
     * <p><b>为什么单独开一个方法而不是复用 {@link #broadcastNodeStatus}</b>：
     * 事件名不同（{@code AGENT_STEP} vs {@code NODE_STATUS}），前端靠事件名分派渲染逻辑。
     * 单步事件是「过程流」，节点状态是「节点生命周期」，语义不同就不该挤同一个通道。
     *
     * <p>注意：本方法<b>不</b>调用 {@code complete} —— Agent 单步只是过程中的小事件，
     * 只有整个执行到终态（{@link #broadcastExecutionStatus}）才关流。
     *
     * @param event Agent 步骤事件
     */
    public void broadcastAgentStep(com.workflow.engine.engine.event.AgentStepEvent event){
        broadcast(event.executionId(),"AGENT_STEP",event);
    }


    public void broadcastExecutionStatus(ExecutionStatusEvent event){
        broadcast(event.executionId(),"EXECUTION_STATUS",event);
        complete(event.executionId());
    }


    private void broadcast(Long executionId,String eventName,Object data){
        List<SseEmitter> emitters = subscribers.get(executionId);
        if(emitters==null || emitters.isEmpty()){
            return;
        }

        for (SseEmitter emitter : emitters) {
            try{
                emitter.send(SseEmitter.event().name(eventName).data(data));
            } catch (IOException | IllegalStateException e) {
                log.warn("SSE推送失败，移除订阅者：executionId={},原因={}",executionId,e.getMessage());
                remove(executionId,emitter);
            }
        }
    }


    private void complete(Long executionId){
        // 用 remove 而不是 get：执行到终态后这条流不会再有事件，
        // 必须把该执行的整条订阅记录从表里摘掉，否则 emitter 永久残留 → 内存泄漏。
        List<SseEmitter> emitters = subscribers.remove(executionId);
        if(emitters != null){
            for (SseEmitter emitter : emitters) {
                try {
                    emitter.complete();
                } catch (Exception e) {
                    log.warn("关闭SSE时异常，忽略：executionId={}",executionId,e);
                }
            }
        }
    }


    private void remove(Long executionId,SseEmitter emitter){
        List<SseEmitter> emitters = subscribers.get(executionId);
        if(emitters != null){
            emitters.remove(emitter);
            if(emitters.isEmpty()){
                subscribers.remove(executionId);
            }
        }
    }

    @Scheduled(fixedRate = 15_000)
    public void heatbeat(){
        for (Map.Entry<Long, List<SseEmitter>> entry : subscribers.entrySet()) {
            for(SseEmitter emitter : entry.getValue()){
                try{
                    emitter.send(SseEmitter.event().comment("ping"));
                } catch (Exception e) {
                    remove(entry.getKey(),emitter);
                }
            }
        }
    }
    public int subscriberCount(Long executionId){
        List<SseEmitter> emitters = subscribers.get(executionId);
        return emitters == null ? 0 : emitters.size();
    }
}
