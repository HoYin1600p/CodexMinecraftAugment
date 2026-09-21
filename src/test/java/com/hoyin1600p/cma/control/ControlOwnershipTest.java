package com.hoyin1600p.cma.control;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;
class ControlOwnershipTest {
    private final AtomicLong time=new AtomicLong();
    private final ControlOwnership leases=new ControlOwnership(time::get);
    private String claim() {return leases.claim(UUID.randomUUID().toString(),UUID.randomUUID().toString()).get("leaseToken").toString();}
    @Test void legacyMutationIsBlockedWhileOwnedButReadOnlyWorks() {
        leases.require(null,false);var token=claim();
        assertThrows(IllegalStateException.class,()->leases.require(null,false));
        leases.require(null,true); leases.require(token,false);
        assertThrows(IllegalStateException.class,()->leases.claim(UUID.randomUUID().toString(),UUID.randomUUID().toString()));
    }
    @Test void expiryRetainsOwnershipUntilCleanupCompletes() {
        var token=claim(); time.set(10_000_000_000L);
        assertFalse(leases.valid(token));assertTrue(leases.releasing());assertTrue(leases.occupied());
        assertThrows(IllegalStateException.class,()->leases.require(null,false));
        assertThrows(IllegalStateException.class,()->leases.renew(token));
        assertEquals(false,leases.snapshot().get("cleanupComplete"));
        leases.cleanupComplete();assertFalse(leases.occupied());leases.require(null,false);
    }
    @Test void claimsAreIdempotentButDoNotExtendDeadline() {
        String owner=UUID.randomUUID().toString(),request=UUID.randomUUID().toString();
        var receipt=leases.claim(owner,request);time.set(9_000_000_000L);
        assertEquals(receipt.get("leaseToken"),leases.claim(owner,request).get("leaseToken"));
        time.set(10_000_000_000L);assertFalse(leases.active());
    }
    @Test void staleTokenCannotReleaseNewOwner() {
        var old=claim();leases.release(old,"done");leases.cleanupComplete();var fresh=claim();
        assertThrows(IllegalStateException.class,()->leases.release(old,"stale"));assertTrue(leases.valid(fresh));
        assertFalse(leases.snapshot().containsKey("leaseToken"));
    }
    @Test void renewalAndTakeoverCannotResurrectRevokedLease() {
        var token=claim();time.set(5_000_000_000L);leases.renew(token);time.set(12_000_000_000L);assertTrue(leases.active());
        leases.revoke("human_takeover");assertFalse(leases.valid(token));assertThrows(IllegalStateException.class,()->leases.renew(token));
    }
}
