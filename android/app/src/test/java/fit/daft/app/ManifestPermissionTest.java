package fit.daft.app;

import static org.junit.Assert.assertTrue;

import fit.daft.app.phonelink.LocalNetworkAccess;

import org.junit.Test;
import org.w3c.dom.NodeList;

import java.io.File;
import java.util.HashSet;
import java.util.Set;

import javax.xml.parsers.DocumentBuilderFactory;

/**
 * Permissions the code asks for must be in the manifest of every build. One that is
 * only in the debug manifest works in every test and fails in the release.
 */
public class ManifestPermissionTest {
    private static Set<String> declared() throws Exception {
        // Gradle runs the unit tests in the app module's folder
        NodeList list = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(new File("src/main/AndroidManifest.xml")).getElementsByTagName("uses-permission");
        Set<String> out = new HashSet<>();
        for (int i = 0; i < list.getLength(); i++) out.add(list.item(i).getAttributes().getNamedItem("android:name").getNodeValue());
        return out;
    }

    @Test
    public void theMainManifestDeclaresWhatTheAppAsksFor() throws Exception {
        Set<String> declared = declared();
        for (String p : new String[] {
            LocalNetworkAccess.PERMISSION,
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.CAMERA",
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.BLUETOOTH_SCAN",
            "android.permission.BLUETOOTH_CONNECT",
        }) assertTrue(p, declared.contains(p));
    }
}
