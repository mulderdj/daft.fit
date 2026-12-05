package app.soigneur.studio.phonelink;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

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
