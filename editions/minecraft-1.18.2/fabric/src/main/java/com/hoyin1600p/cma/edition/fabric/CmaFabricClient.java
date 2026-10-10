package com.hoyin1600p.cma.edition.fabric;

import net.fabricmc.api.ClientModInitializer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** Scaffold launcher; the common client core and action code are ported next. */
public final class CmaFabricClient implements ClientModInitializer {
    private static final Logger LOGGER = LogManager.getLogger("cma");

    @Override
    public void onInitializeClient() {
        LOGGER.info("CMA 1.18.2 fabric edition loaded");
    }
}
