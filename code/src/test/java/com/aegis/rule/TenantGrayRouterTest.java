package com.aegis.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TenantGrayRouterTest {

    @Test
    void bucketIsDeterministicAndWithinRange() {
        TenantGrayRouter router = new TenantGrayRouter(10);

        for (int i = 0; i < 1000; i++) {
            String tenant = "tenant-" + i;
            int bucket = router.bucket(tenant);
            assertTrue(bucket >= 0 && bucket < 100, "bucket out of range: " + bucket);
            assertEquals(bucket, router.bucket(tenant), "bucket must be stable for " + tenant);
        }
    }

    @Test
    void zeroPercentNeverRoutesToGray() {
        TenantGrayRouter router = new TenantGrayRouter(0);

        for (int i = 0; i < 500; i++) {
            assertFalse(router.isGray("tenant-" + i));
            assertEquals("v1", router.resolve("tenant-" + i, "v1", "v2"));
        }
    }

    @Test
    void hundredPercentAlwaysRoutesToGray() {
        TenantGrayRouter router = new TenantGrayRouter(100);

        for (int i = 0; i < 500; i++) {
            assertTrue(router.isGray("tenant-" + i));
            assertEquals("v2", router.resolve("tenant-" + i, "v1", "v2"));
        }
    }

    @Test
    void distributionIsApproximatelyGrayPercent() {
        TenantGrayRouter router = new TenantGrayRouter(20);
        int gray = 0;
        int total = 10000;

        for (int i = 0; i < total; i++) {
            if (router.isGray("acme-tenant-" + i)) {
                gray++;
            }
        }

        double ratio = (double) gray / total;
        assertTrue(ratio > 0.17 && ratio < 0.23, "gray ratio out of expected band: " + ratio);
    }

    @Test
    void missingGrayVersionFallsBackToActive() {
        TenantGrayRouter router = new TenantGrayRouter(100);

        assertEquals("v1", router.resolve("tenant-a", "v1", null));
        assertEquals("v1", router.resolve("tenant-a", "v1", " "));
    }

    @Test
    void rejectsInvalidPercentAndBlankTenant() {
        assertThrows(IllegalArgumentException.class, () -> new TenantGrayRouter(-1));
        assertThrows(IllegalArgumentException.class, () -> new TenantGrayRouter(101));
        assertThrows(IllegalArgumentException.class, () -> new TenantGrayRouter(10).bucket(" "));
        assertThrows(IllegalArgumentException.class, () -> new TenantGrayRouter(10).resolve("t", "", "v2"));
    }

    @Test
    void differentTenantsSpreadAcrossBuckets() {
        TenantGrayRouter router = new TenantGrayRouter(50);
        Set<Integer> buckets = new HashSet<>();

        for (int i = 0; i < 200; i++) {
            buckets.add(router.bucket("tenant-" + i));
        }

        assertTrue(buckets.size() > 50, "poor bucket distribution: " + buckets.size());
    }
}
