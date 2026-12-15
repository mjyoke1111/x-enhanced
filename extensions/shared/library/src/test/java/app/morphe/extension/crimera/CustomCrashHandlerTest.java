package app.morphe.extension.crimera;

import static org.junit.Assert.assertEquals;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public class CustomCrashHandlerTest {

    @Test
    public void nullDefaultHandlerDoesNotThrowNpe() {
        CustomCrashHandler handler = new CustomCrashHandler(null, null);
        handler.uncaughtException(Thread.currentThread(), new RuntimeException("boom"));
    }

    @Test
    public void delegatesEvenWhenCrashLoggingFailsWithError() {
        AtomicInteger calls = new AtomicInteger();
        CustomCrashHandler handler = new CustomCrashHandler(null, (t, e) -> calls.incrementAndGet());
        handler.uncaughtException(Thread.currentThread(), new OutOfMemoryError("oom"));
        assertEquals(1, calls.get());
    }

    @Test
    public void preventsInfiniteRecursionOnReentry() {
        AtomicInteger delegated = new AtomicInteger();
        CustomCrashHandler[] ref = new CustomCrashHandler[1];
        ref[0] = new CustomCrashHandler(null, (t, e) -> {
            if (delegated.incrementAndGet() == 1) {
                // Simulate re-entrant crash while delegating
                ref[0].uncaughtException(t, e);
            }
        });
        ref[0].uncaughtException(Thread.currentThread(), new RuntimeException("reenter"));
        assertEquals(2, delegated.get());
    }
}
