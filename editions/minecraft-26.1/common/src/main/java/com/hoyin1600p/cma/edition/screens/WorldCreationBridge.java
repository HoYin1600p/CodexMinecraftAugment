package com.hoyin1600p.cma.edition.screens;

/** Typed access to the vanilla creation request and settings not exposed by its UI. */
public interface WorldCreationBridge {
    void cma$creationOptions(WorldCreationOptions options);
    void cma$requestCreation();
}
