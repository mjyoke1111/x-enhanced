package app.morphe.extension.instagram.entity;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.junit.Test;

public class PonytailInstagramAuditTest {

    public static final class FakeUniversalIdHelper {
        public static int A00(long specifier) {
            return (int) (specifier >>> 32);
        }
    }

    private static void installHelperClass() throws Exception {
        Field clsField = DeveloperOptionsItem.class.getDeclaredField("universalIdHelperClassCache");
        clsField.setAccessible(true);
        clsField.set(null, FakeUniversalIdHelper.class);
        Field mField = DeveloperOptionsItem.class.getDeclaredField("universalIdHelperMethodCache");
        mField.setAccessible(true);
        mField.set(null, null);
    }

    @Test
    public void developerOptionsItemResolvesUniversalAndParamIdsAccurately() throws Exception {
        installHelperClass();
        long specSmall = (130063L << 32) | (4L << 16);
        DeveloperOptionsItem itemSmall = new DeveloperOptionsItem(specSmall);
        assertEquals("130063", itemSmall.getUniversalId());
        assertEquals("4", itemSmall.getParamId());
        assertEquals("130063::4", itemSmall.getConfigId());

        // High flag bit (bit 62) switches param mask from 0xfff to 0xffff
        long specWide = (1L << 62) | (76757L << 32) | (0x2345L << 16);
        DeveloperOptionsItem itemWide = new DeveloperOptionsItem(specWide);
        assertEquals("0x2345=" + Integer.toString(0x2345), "0x2345=" + itemWide.getParamId());
    }

    @Test
    public void benchmarkCachedUniversalIdMethodVsPerCallReflection() throws Exception {
        installHelperClass();
        long[] specs = new long[]{
                (130063L << 32) | (4L << 16),
                (76757L << 32) | (0L << 16),
                (1L << 62) | (58467L << 32) | (20L << 16),
                (80010L << 32) | (12L << 16)
        };
        int iters = 200_000;

        // Warmup
        for (int i = 0; i < 10_000; i++) {
            legacyResolve(FakeUniversalIdHelper.class, specs[i & 3]);
            new DeveloperOptionsItem(specs[i & 3]).getConfigId();
        }

        int sumBefore = 0;
        long t0 = System.nanoTime();
        for (int i = 0; i < iters; i++) {
            sumBefore += legacyResolve(FakeUniversalIdHelper.class, specs[i & 3]).length();
        }
        long beforeNs = System.nanoTime() - t0;

        int sumAfter = 0;
        long t1 = System.nanoTime();
        for (int i = 0; i < iters; i++) {
            sumAfter += new DeveloperOptionsItem(specs[i & 3]).getConfigId().length();
        }
        long afterNs = System.nanoTime() - t1;

        assertEquals(sumBefore, sumAfter);
        System.out.printf("BENCH_IG_MOBILECONFIG_RESOLVE before_ms=%.2f after_ms=%.2f speedup=%.2fx%n",
                beforeNs / 1e6, afterNs / 1e6, (double) beforeNs / Math.max(1L, afterNs));
    }

    private static String legacyResolve(Class<?> helperCls, long specifier) throws Exception {
        Method m = helperCls.getMethod("A00", new Class<?>[]{long.class});
        int uid = (int) m.invoke(null, specifier);
        long shifted = specifier >>> 16;
        boolean flag = ((specifier >>> 62) & 1L) == 1L;
        Object paramId = flag ? (shifted & 0xffff) : (shifted & 0xfff);
        return String.valueOf(uid) + "::" + String.valueOf(paramId);
    }
}
