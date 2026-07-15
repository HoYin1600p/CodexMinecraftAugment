package com.hoyin1600p.cma.api;

import com.hoyin1600p.cma.control.ControlContext;

public interface ControlAction {
    String type();

    String describe();

    ActionExecution start(ControlContext context) throws Exception;
}
