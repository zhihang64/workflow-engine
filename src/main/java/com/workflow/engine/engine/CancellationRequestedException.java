package com.workflow.engine.engine;



public class CancellationRequestedException extends RuntimeException {

    public CancellationRequestedException(String message) {
        super(message);
    }
}
