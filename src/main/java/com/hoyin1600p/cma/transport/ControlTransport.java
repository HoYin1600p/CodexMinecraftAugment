package com.hoyin1600p.cma.transport;

import com.hoyin1600p.cma.api.ControlGateway;

/** Lifecycle boundary for a future authenticated local control transport. */
public interface ControlTransport extends AutoCloseable {
    String name();

    void start(ControlGateway gateway) throws Exception;

    boolean isRunning();

    @Override
    void close();
}
