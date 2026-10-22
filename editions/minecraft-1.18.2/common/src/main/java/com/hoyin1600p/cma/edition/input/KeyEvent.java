package com.hoyin1600p.cma.edition.input;

/** Edition-local value passed to trace helpers; vanilla handlers receive primitive arguments. */
public record KeyEvent(int key, int scancode, int modifiers) { }
