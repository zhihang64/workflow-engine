package com.workflow.engine.executor;


import com.workflow.engine.engine.NodeExecutor;
import com.workflow.engine.model.NodeResult;
import com.workflow.engine.model.enums.NodeType;
import org.springframework.stereotype.Component;

@Component
public class ConditionExecutor implements NodeExecutor {

    @Override
    public NodeType type() {
        return NodeType.CONDITION;
    }

    @Override
    public NodeResult execute(String input){
        long start = System.currentTimeMillis();

        boolean truthy = input != null
                && !input.isBlank()
                && !input.trim().equalsIgnoreCase("false")
                && !input.trim().equals("0");

        String out = truthy ? "true" : "false";

        return NodeResult.success(out,System.currentTimeMillis()-start);
    }
}
