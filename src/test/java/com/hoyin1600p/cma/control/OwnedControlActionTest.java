package com.hoyin1600p.cma.control;
import com.hoyin1600p.cma.api.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
class OwnedControlActionTest {
    @Test void queuedLegacyMutationCannotStartUnderNewOwner() {
        var ownership=new ControlOwnership();var calls=new AtomicInteger();
        var action=new OwnedControlAction(action(calls),ownership,null,false);
        ownership.claim(UUID.randomUUID().toString(),UUID.randomUUID().toString());
        assertThrows(IllegalStateException.class,()->action.start(null));assertEquals(0,calls.get());
    }
    @Test void revocationStopsNextTickButPermitsCleanup() throws Exception {
        var ownership=new ControlOwnership();String token=ownership.claim(UUID.randomUUID().toString(),UUID.randomUUID().toString()).get("leaseToken").toString();
        var calls=new AtomicInteger();var execution=new OwnedControlAction(action(calls),ownership,token,false).start(null);
        ownership.revoke("takeover");assertThrows(IllegalStateException.class,()->execution.tick(null));
        execution.cancel(null);assertEquals(2,calls.get());
    }
    private ControlAction action(AtomicInteger calls) {
        return new ControlAction() {
            public String type(){return "test";}public String describe(){return "test";}
            public ActionExecution start(ControlContext ctx){calls.incrementAndGet();return new ActionExecution(){
                public ActionOutcome tick(ControlContext ignored){calls.incrementAndGet();return null;}
                public void cancel(ControlContext ignored){calls.incrementAndGet();}
            };}
        };
    }
}
