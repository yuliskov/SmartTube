package com.liskovsoft.smartyoutubetv2.common.misc;

import org.junit.Test;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class DialServerRecoveryTest {
    @Test
    public void retryDelayDoublesAndIsCapped() {
        int delay = 3_000;
        for (int expected : new int[]{6_000, 12_000, 24_000, 30_000, 30_000}) {
            delay = DialServer.nextRetry(delay);
            assertEquals(expected, delay);
        }
    }

    @Test
    public void selectMostSpecificMatchingLan() throws UnknownHostException {
        DialServer.LanAddress broad = lan("192.168.0.1", 16);
        DialServer.LanAddress specific = lan("192.168.100.50", 24);
        assertEquals(specific.address,
                DialServer.replyAddress(Arrays.asList(broad, specific), InetAddress.getByName("192.168.100.37")));
        assertEquals(broad.address,
                DialServer.replyAddress(Arrays.asList(broad, specific), InetAddress.getByName("192.168.2.10")));
    }

    @Test
    public void noMatchingSubnetDoesNotAdvertiseUnrelatedAddress() throws UnknownHostException {
        DialServer.LanAddress address = lan("192.168.100.50", 24);
        assertNull(DialServer.replyAddress(Collections.singletonList(address), InetAddress.getByName("10.0.0.37")));
        assertNull(DialServer.replyAddress(Collections.singletonList(address), InetAddress.getByName("::1")));
        assertNull(DialServer.replyAddress(Collections.emptyList(), InetAddress.getByName("192.168.100.37")));
    }

    @Test
    public void subnetMatchingHandlesNonByteAlignedPrefixes() throws UnknownHostException {
        DialServer.LanAddress address = lan("192.168.100.50", 27);
        assertTrue(address.contains(InetAddress.getByName("192.168.100.62")));
        assertFalse(address.contains(InetAddress.getByName("192.168.100.65")));
        assertFalse(lan("192.168.100.50", -1).contains(InetAddress.getByName("192.168.100.50")));
    }

    @Test
    public void isolatedFailureDoesNotRenewMembership() {
        DialServer.ReplyFailures failures = new DialServer.ReplyFailures();
        assertFalse(failures.record(0));
        assertFalse(failures.record(500));
        assertTrue(failures.record(1_000));
    }

    @Test
    public void repeatedFailuresOutsideWindowDoNotTriggerRenewal() {
        DialServer.ReplyFailures failures = new DialServer.ReplyFailures();
        assertFalse(failures.record(0));
        assertFalse(failures.record(11_000));
        assertFalse(failures.record(11_500));
        assertTrue(failures.record(12_000));
    }

    @Test
    public void repeatedRenewalsAreRateLimited() {
        DialServer.ReplyFailures failures = new DialServer.ReplyFailures();
        assertFalse(failures.record(0));
        assertFalse(failures.record(1));
        assertTrue(failures.record(2));
        assertFalse(failures.record(3));
        assertFalse(failures.record(4));
        assertFalse(failures.record(5));
        assertFalse(failures.record(15_003));
        assertFalse(failures.record(15_004));
        assertTrue(failures.record(15_005));
    }

    private static DialServer.LanAddress lan(String ip, int prefix) throws UnknownHostException {
        // Address-selection tests do not need a physical network interface.
        return new DialServer.LanAddress(null, (Inet4Address) InetAddress.getByName(ip), (short) prefix);
    }
}
