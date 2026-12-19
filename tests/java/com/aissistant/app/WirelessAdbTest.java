package com.aissistant.app;

import com.aissistant.app.runtime.WirelessAdbParsing;
import com.aissistant.app.runtime.WirelessAdbParsing.GrantDiagnosis;
import com.aissistant.app.runtime.WirelessAdbParsing.GrantOutcome;
import com.aissistant.app.runtime.WirelessAdbParsing.ReplyInput;
import com.aissistant.core.NativeCore;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONObject;

/** Host reliability tests for pure-Java Wireless ADB parsing and Rust bridge contract. */
public final class WirelessAdbTest {
    private WirelessAdbTest() {}

    public static void run() throws Exception {
        testInlineReplyParsing();
        testHostCandidatesOrdering();
        testGrantCommandAndDiagnosis();
        testNativeWirelessAdbBridge();
        System.out.println("WirelessAdbTest: PASS");
    }

    private static void testInlineReplyParsing() {
        ReplyInput codeOnly = WirelessAdbParsing.parseInlineReply("123456", 37123);
        check(codeOnly.valid && codeOnly.port == 37123 && "123456".equals(codeOnly.code)
                        && !codeOnly.explicitPort,
                "code-only reply must inherit discovered pairing port");

        ReplyInput codeNoDiscovery = WirelessAdbParsing.parseInlineReply("123456", -1);
        check(!codeNoDiscovery.valid, "code-only reply without discovered port must be invalid");

        ReplyInput portThenCode = WirelessAdbParsing.parseInlineReply("41235 654321", -1);
        check(portThenCode.valid && portThenCode.port == 41235 && "654321".equals(portThenCode.code)
                        && portThenCode.explicitPort,
                "port+code must parse cleanly without mDNS discovery");

        ReplyInput colonFormat = WirelessAdbParsing.parseInlineReply("39001:112233", 0);
        check(colonFormat.valid && colonFormat.port == 39001 && "112233".equals(colonFormat.code),
                "port:code format must parse cleanly");

        ReplyInput hostPortCode = WirelessAdbParsing.parseInlineReply("192.168.1.9:42100 998877", 0);
        check(hostPortCode.valid && hostPortCode.port == 42100 && "998877".equals(hostPortCode.code),
                "host:port code format must extract port cleanly");

        ReplyInput swapped = WirelessAdbParsing.parseInlineReply("123456 37890", -1);
        check(swapped.valid && swapped.port == 37890 && "123456".equals(swapped.code),
                "6-digit code followed by 5-digit port must swap accurately");

        ReplyInput bad = WirelessAdbParsing.parseInlineReply("   ", 37123);
        check(!bad.valid, "blank reply must be rejected");
    }

    private static void testHostCandidatesOrdering() throws Exception {
        InetAddress lanV4 = InetAddress.getByName("192.168.1.50");
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        InetAddress linkLocalV6 = InetAddress.getByName("fe80::1234");
        InetAddress globalV6 = InetAddress.getByName("2001:db8::9");
        InetAddress ifaceV4 = InetAddress.getByName("10.0.0.7");

        List<String> list = WirelessAdbParsing.buildHostCandidates(
                "192.168.1.99",
                Arrays.asList(linkLocalV6, lanV4, loopback, globalV6),
                Arrays.asList(ifaceV4, lanV4));

        check(list.size() == 6, "unexpected candidate list size: " + list);
        check("192.168.1.99".equals(list.get(0)), "preferred host should come first: " + list);
        check("127.0.0.1".equals(list.get(1)), "loopback must come before mDNS LAN IPs: " + list);
        check("192.168.1.50".equals(list.get(2)), "mDNS IPv4 must precede interface IPv4: " + list);
        check("10.0.0.7".equals(list.get(3)), "interface IPv4 missing: " + list);
        check("::1".equals(list.get(4)), "::1 must precede public IPv6: " + list);
        check("2001:db8:0:0:0:0:0:9".equals(list.get(5)), "non-link-local IPv6 expected: " + list);

        List<String> minimal = WirelessAdbParsing.buildHostCandidates(
                "", Collections.<InetAddress>emptyList(), Collections.<InetAddress>emptyList());
        check(minimal.equals(Arrays.asList("127.0.0.1", "::1")),
                "minimal candidates must fall back to loopback IPv4+IPv6: " + minimal);
    }

    private static void testGrantCommandAndDiagnosis() {
        String cmd = WirelessAdbParsing.grantWriteSecureSettingsCommand("com.aissistant.app");
        check(cmd.contains("pm grant com.aissistant.app android.permission.WRITE_SECURE_SETTINGS")
                        && cmd.contains("cmd package grant com.aissistant.app android.permission.WRITE_SECURE_SETTINGS"),
                "grant command must include pm + cmd fallback: " + cmd);

        GrantDiagnosis ok = WirelessAdbParsing.diagnoseExecResult("{\"ok\":true,\"exit_code\":0}", true);
        check(ok.outcome == GrantOutcome.GRANTED, "verified grant must report GRANTED");

        GrantDiagnosis oem = WirelessAdbParsing.diagnoseExecResult(
                "{\"ok\":true,\"exit_code\":255,\"stderr\":\"java.lang.SecurityException: Permission denial\"}",
                false);
        check(oem.outcome == GrantOutcome.OEM_SECURITY_BLOCKED,
                "SecurityException must diagnose OEM_SECURITY_BLOCKED");

        GrantDiagnosis notPaired = WirelessAdbParsing.diagnoseExecResult(
                "{\"ok\":false,\"error_kind\":\"not_paired\",\"error\":\"untrusted\"}", false);
        check(notPaired.outcome == GrantOutcome.NOT_PAIRED, "not_paired error_kind must propagate");

        GrantDiagnosis connFail = WirelessAdbParsing.diagnoseExecResult(
                "{\"ok\":false,\"error_kind\":\"connect_failed\",\"error\":\"refused\"}", false);
        check(connFail.outcome == GrantOutcome.CONNECT_FAILED,
                "connect_failed error_kind must propagate");
    }

    private static void testNativeWirelessAdbBridge() throws Exception {
        if (!NativeCore.isLoaded()) {
            return;
        }
        String validJson = NativeCore.callString(
                "platform.wireless_adb", "validatePairInput", "654321", 37123);
        JSONObject validObj = new JSONObject(validJson);
        check(validObj.optBoolean("ok", false)
                        && "654321".equals(validObj.optString("code"))
                        && validObj.optInt("port", -1) == 37123,
                "Rust validatePairInput should accept valid code+port: " + validJson);

        String invalidJson = NativeCore.callString(
                "platform.wireless_adb", "validatePairInput", "12 34", 70000);
        JSONObject invalidObj = new JSONObject(invalidJson);
        check(!invalidObj.optBoolean("ok", true),
                "Rust validatePairInput should reject invalid code/port: " + invalidJson);
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }
}
