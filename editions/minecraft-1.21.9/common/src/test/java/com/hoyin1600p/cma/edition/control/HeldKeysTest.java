package com.hoyin1600p.cma.edition.control;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HeldKeysTest {
    private static final KeyMapping ATTACK = new KeyMapping("key.attack", InputConstants.Type.MOUSE, 0, KeyMapping.Category.GAMEPLAY);
    private static final KeyMapping JUMP = new KeyMapping("key.jump", 32, KeyMapping.Category.MOVEMENT);

    private final HeldKeys heldKeys = new HeldKeys();

    @AfterEach
    void releaseEverything() {
        heldKeys.releaseAll();
    }

    @Test
    void attackHeldOnlyWhileCmaHoldsTheAttackMapping() {
        assertFalse(HeldKeys.isAttackHeldByCma());
        heldKeys.press(ATTACK);
        assertTrue(HeldKeys.isAttackHeldByCma());
        assertTrue(ATTACK.isDown());
        heldKeys.release(ATTACK);
        assertFalse(HeldKeys.isAttackHeldByCma());
        assertFalse(ATTACK.isDown());
    }

    @Test
    void otherHeldKeysDoNotCountAsAttack() {
        heldKeys.press(JUMP);
        assertFalse(HeldKeys.isAttackHeldByCma());
    }

    @Test
    void releaseAllClearsHeldAttack() {
        heldKeys.press(ATTACK);
        heldKeys.press(JUMP);
        heldKeys.releaseAll();
        assertFalse(HeldKeys.isAttackHeldByCma());
        assertFalse(ATTACK.isDown());
        assertFalse(JUMP.isDown());
    }
}
