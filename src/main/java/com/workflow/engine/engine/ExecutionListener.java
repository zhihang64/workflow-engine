package com.workflow.engine.engine;


import com.workflow.engine.model.enums.NodeStatus;

public interface ExecutionListener {

    ExecutionListener NOOP = new ExecutionListener() {

    };

    default void onNodeStart(String nodeKey){

    }


    default void onNodeFinish(String nodeKey, NodeStatus status,String output,String errorMessage){
    }


    default void onExecutionStart(Long executionId,NodeStatus status){
    }
    default void onExecutionFinish(Long executionId,NodeStatus status,String errorNode,String errorMessage){
    }
}
