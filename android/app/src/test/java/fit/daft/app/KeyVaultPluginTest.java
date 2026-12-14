package fit.daft.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.crypto.AEADBadTagException;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

public class KeyVaultPluginTest {

    private static SecretKey testKey() throws Exception {
        KeyGenerator gen = KeyGenerator.getInstance("AES");
        gen.init(256);
        return gen.generateKey();
    }

    @Test
    public void sealAndOpenRoundTripWithDistinctRandomIvs() throws Exception {
        SecretKey key = testKey();
        byte[] plain = "nsec1testsecretpayload".getBytes(StandardCharsets.UTF_8);

        byte[] a = KeyVaultPlugin.sealBytes(plain, key);
        byte[] b = KeyVaultPlugin.sealBytes(plain, key);

        assertFalse("distinct encryptions must use fresh IVs", Arrays.equals(a, b));
        assertArrayEquals(plain, KeyVaultPlugin.openBytes(a, key));
        assertArrayEquals(plain, KeyVaultPlugin.openBytes(b, key));
    }

    @Test
    public void rejectsNullShortTamperedOrWrongKeyInputs() throws Exception {
        SecretKey key = testKey();
        SecretKey wrong = testKey();
        byte[] sealed = KeyVaultPlugin.sealBytes("secret".getBytes(StandardCharsets.UTF_8), key);

        assertThrows(IllegalArgumentException.class, () -> KeyVaultPlugin.sealBytes(null, key));
        assertThrows(IllegalArgumentException.class, () -> KeyVaultPlugin.openBytes(null, key));
        assertThrows(IllegalArgumentException.class, () -> KeyVaultPlugin.openBytes(new byte[28], key));

        byte[] tampered = sealed.clone();
        tampered[tampered.length - 1] ^= 0x01;
        assertThrows(AEADBadTagException.class, () -> KeyVaultPlugin.openBytes(tampered, key));
        assertThrows(AEADBadTagException.class, () -> KeyVaultPlugin.openBytes(sealed, wrong));
    }

    @Test
    public void concurrentResolveKeyGeneratesOnce() throws Exception {
        KeyVaultPlugin plugin = new KeyVaultPlugin();
        SecretKey generated = testKey();
        AtomicReference<SecretKey> stored = new AtomicReference<>();
        AtomicInteger creations = new AtomicInteger();

        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<SecretKey>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await(5, TimeUnit.SECONDS);
                    return plugin.resolveKey(stored::get, () -> {
                        creations.incrementAndGet();
                        Thread.sleep(25);
                        stored.set(generated);
                        return generated;
                    });
                }));
            }
            ready.await(5, TimeUnit.SECONDS);
            go.countDown();
            for (Future<SecretKey> f : futures) {
                assertSame(generated, f.get(5, TimeUnit.SECONDS));
            }
            assertEquals(1, creations.get());
        } finally {
            pool.shutdownNow();
        }
    }
}
