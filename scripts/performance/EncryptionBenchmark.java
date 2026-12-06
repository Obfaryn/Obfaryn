import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.management.ManagementFactory;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * JDK 21 launcher measuring the steady-state per-call cost of a method whose body decodes an
 * encrypted string or number literal, against the same method with the literal left plain. The
 * measured {@code bench.Crypto} method is selected by args[4] ({@code text} or {@code number}); each
 * returns a single literal, so the warm per-call delta reflects the decode work string/number
 * obfuscation adds on every call (it is not cached), isolated from control flow, renaming and
 * constant-field extraction, which the harness disables. Dead-code elimination is blocked by folding
 * every result into a volatile sink and a checksum that must match between the plain and encrypted
 * jars (a behavioural-equivalence guard). Reports warm percentiles, cold first call and per-call
 * thread allocation, the same shape as VmBenchmark.
 */
class EncryptionBenchmark {
  static volatile int sink;
  public static void main(String[] args) throws Throwable {
    int warmup = Integer.parseInt(args[1]), measured = Integer.parseInt(args[2]);
    long warmupMillis = args.length > 3 ? Long.parseLong(args[3]) : 1000;
    String method = args.length > 4 ? args[4] : "text";
    if (warmup < 1 || measured < 100 || warmupMillis < 1) throw new IllegalArgumentException("Invalid sample sizes");
    try (var loader = new URLClassLoader(new URL[]{Path.of(args[0]).toUri().toURL()}, ClassLoader.getPlatformClassLoader())) {
      Class<?> type = loader.loadClass("bench.Crypto");
      // invoke() (not invokeExact) so one driver measures both the String and int return shapes; the
      // adaptation/boxing cost is identical across the plain and encrypted jars, so the ratio holds.
      MethodHandle handle = MethodHandles.publicLookup().unreflect(type.getMethod(method));

      long coldBegin = System.nanoTime();
      sink = Object.class.cast(handle.invoke()).hashCode();
      long cold = System.nanoTime() - coldBegin;

      int actualWarmup = 0;
      long warmupUntil = System.nanoTime() + warmupMillis * 1000000L;
      int acc = 0;
      while (actualWarmup < warmup || System.nanoTime() < warmupUntil) {
        acc ^= Object.class.cast(handle.invoke()).hashCode(); actualWarmup++;
      }
      sink = acc;

      // Fixed-count checksum so every jar performs identical work and must agree bit-for-bit.
      int checksum = 0;
      for (int i = 0; i < measured; i++) checksum = checksum * 31 + Object.class.cast(handle.invoke()).hashCode();

      long[] samples = new long[measured];
      var rawBean = ManagementFactory.getThreadMXBean();
      var allocationBean = rawBean instanceof com.sun.management.ThreadMXBean ? (com.sun.management.ThreadMXBean) rawBean : null;
      boolean allocations = allocationBean != null && allocationBean.isThreadAllocatedMemorySupported();
      if (allocations && !allocationBean.isThreadAllocatedMemoryEnabled()) allocationBean.setThreadAllocatedMemoryEnabled(true);
      long thread = Thread.currentThread().threadId();

      long before = allocations ? allocationBean.getThreadAllocatedBytes(thread) : 0;
      acc = 0;
      for (int i = 0; i < measured; i++) {
        long begin = System.nanoTime();
        acc ^= Object.class.cast(handle.invoke()).hashCode();
        samples[i] = System.nanoTime() - begin;
      }
      long bytes = allocations ? allocationBean.getThreadAllocatedBytes(thread) - before : -1;
      sink = acc;

      Arrays.sort(samples);
      System.out.printf(java.util.Locale.ROOT,
        "{\"warmupActualCalls\":%d,\"coldNs\":%d,\"p50Ns\":%d,\"p95Ns\":%d,\"p99Ns\":%d,\"maxNs\":%d,\"allocatedBytesPerCall\":%.3f,\"checksum\":%d,\"sink\":%d}%n",
        actualWarmup, cold, samples[measured/2], samples[(int)(measured*0.95)], samples[(int)(measured*0.99)], samples[measured-1],
        bytes < 0 ? -1.0 : bytes/(double)measured, checksum, sink);
    }
  }
}
