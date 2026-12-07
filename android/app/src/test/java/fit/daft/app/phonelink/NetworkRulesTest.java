package fit.daft.app.phonelink;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** PrivateNetwork and LocalNetworkAccess: the same rules as pairing-v2.ts, and the API 37 guard. */
public class NetworkRulesTest {

    @Test
    public void privateIPv4MatchesThePairingLinkRule() {
        for (String ok : new String[]{"10.0.0.1", "10.255.255.255", "172.16.0.1", "172.31.255.255", "192.168.0.1", "192.168.1.173"}) {
            assertTrue(ok, PrivateNetwork.isPrivateIPv4(ok));
        }
        for (String no : new String[]{"8.8.8.8", "172.15.0.1", "172.32.0.1", "192.169.0.1", "100.64.0.1", "127.0.0.1",
                "169.254.1.1", "010.0.0.1", "10.0.0", "10.0.0.1.2", "10.0.0.256", "", "a.b.c.d", "10.0.0.-1", null, "::1"}) {
            assertFalse(String.valueOf(no), PrivateNetwork.isPrivateIPv4(no));
        }
    }

    @Test
    public void tailscaleHasItsOwnRange() {
        for (String ok : new String[]{"100.64.0.1", "100.99.1.2", "100.101.102.103", "100.127.255.255"}) assertTrue(ok, PrivateNetwork.isTailnetIPv4(ok));
        for (String no : new String[]{"100.63.0.1", "100.128.0.1", "100.64.0.256", "100.64.01.1", "100.64.0", "10.0.0.1", "192.168.1.2", "", null}) {
            assertFalse(String.valueOf(no), PrivateNetwork.isTailnetIPv4(no));
        }
    }

    @Test
    public void theLinkHoldsTwoAddressesOneOfThemTailscale() {
        List<String> lan = Arrays.asList("192.168.1.20", "192.168.43.1", "10.0.0.2");
        List<String> none = Collections.emptyList();
        assertEquals(Arrays.asList("192.168.1.20", "192.168.43.1"), PrivateNetwork.choose(lan, none));
        assertEquals(Arrays.asList("192.168.1.20", "100.64.0.1"), PrivateNetwork.choose(lan, Collections.singletonList("100.64.0.1")));
        assertEquals(Collections.singletonList("100.64.0.1"), PrivateNetwork.choose(none, Collections.singletonList("100.64.0.1")));
        assertEquals(none, PrivateNetwork.choose(none, none));
    }

    @Test
    public void localNetworkPermissionOnlyFromApi37() {
        String[] declared = {"android.permission.INTERNET", LocalNetworkAccess.PERMISSION};
        String[] notDeclared = {"android.permission.INTERNET"};

        // API 36 and below (the OnePlus test phone): never asked, whatever the manifest says
        assertEquals(LocalNetworkAccess.Need.NOTHING, LocalNetworkAccess.need(36, 37, declared, false));
        assertEquals(LocalNetworkAccess.Need.NOTHING, LocalNetworkAccess.need(36, 37, notDeclared, false));
        assertEquals(LocalNetworkAccess.Need.NOTHING, LocalNetworkAccess.need(26, 37, null, false));
        // API 37, but the app targets below 37: INTERNET is still enough
        assertEquals(LocalNetworkAccess.Need.NOTHING, LocalNetworkAccess.need(37, 36, notDeclared, false));

        // API 37 targeting 37
        assertEquals(LocalNetworkAccess.Need.ASK, LocalNetworkAccess.need(37, 37, declared, false));
        assertEquals(LocalNetworkAccess.Need.NOTHING, LocalNetworkAccess.need(37, 37, declared, true));
        assertEquals("a build without the permission says so instead of failing silently",
            LocalNetworkAccess.Need.UNDECLARED, LocalNetworkAccess.need(37, 37, notDeclared, false));
        assertEquals(LocalNetworkAccess.Need.UNDECLARED, LocalNetworkAccess.need(38, 37, null, false));
    }
}
