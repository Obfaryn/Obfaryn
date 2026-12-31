package com.peco2282.obfaryn.runtime;

import java.io.IOException;
import java.io.InputStream;

/**
 * Runtime reader for the externalized constant store, the resource-backed storage mode of string
 * encryption: instead of carrying each encrypted payload as an inline constant-pool entry, payloads
 * are concatenated into one archive resource and each use site reconstructs its payload by byte
 * {@code offset} and UTF-16 code-unit {@code length}.
 *
 * <p>Each stored string occupies {@code 2 * length} bytes, each code unit written big-endian. This
 * fixed-width UTF-16 layout round-trips every {@code char} exactly, including lone surrogates that a
 * UTF-8 encoding would corrupt.
 *
 * <p>The class is dependency-free and Java 8, so the obfuscator embeds it into any output archive
 * exactly as it embeds the prelink runtime. The absolute path keeps the lookup independent of this
 * class's package, which renaming may rewrite, and lets a named module on the module path read it
 * without a package being opened. The lookup goes through the class loader, so it resolves this
 * archive's resource only when the archive owns that path on its loader: if several independently
 * obfuscated archives that each externalize constants share one class loader, the first one found
 * wins for all of them. Keep such archives on separate class loaders, or externalize constants in at
 * most one of them. (A cross-artifact {@code assemble} run avoids this automatically: it gives each
 * externalizing artifact its own store path and a distinctly named reader, so their stores coexist on
 * one loader.)
 */
public final class ConstantStore {

  /**
   * Absolute archive path of the constant store resource. Absolute (not package-relative) so the
   * lookup is independent of this class's package, which renaming may rewrite; under {@code META-INF}
   * so it is outside any named package on the module path.
   */
  public static final String RESOURCE = "/META-INF/obfaryn/c0";

  private static volatile byte[] data;

  private ConstantStore() {
  }

  /** Reconstructs the string stored at {@code offset} with {@code length} UTF-16 code units. */
  public static String string(int offset, int length) {
    return decode(data(), offset, length);
  }

  /**
   * Resource-free decode of one record at {@code offset} spanning {@code length} UTF-16 code units.
   * Used by {@link #string(int, int)} and directly exercisable without an archive on the classpath.
   */
  public static String decode(byte[] store, int offset, int length) {
    char[] chars = new char[length];
    int position = offset;
    for (int i = 0; i < length; i++) {
      chars[i] = (char) (((store[position] & 0xFF) << 8) | (store[position + 1] & 0xFF));
      position += 2;
    }
    return new String(chars);
  }

  /** Reads the 4-byte big-endian {@code int} stored at {@code offset}. */
  public static int intAt(int offset) {
    return readInt(data(), offset);
  }

  /** Reads the 8-byte big-endian {@code long} stored at {@code offset}. */
  public static long longAt(int offset) {
    return readLong(data(), offset);
  }

  /** Reads the {@code float} stored at {@code offset} (its raw 4-byte big-endian bits). */
  public static float floatAt(int offset) {
    return Float.intBitsToFloat(readInt(data(), offset));
  }

  /** Reads the {@code double} stored at {@code offset} (its raw 8-byte big-endian bits). */
  public static double doubleAt(int offset) {
    return Double.longBitsToDouble(readLong(data(), offset));
  }

  /** Resource-free big-endian 4-byte read; exercisable without an archive on the classpath. */
  public static int readInt(byte[] store, int offset) {
    return ((store[offset] & 0xFF) << 24)
        | ((store[offset + 1] & 0xFF) << 16)
        | ((store[offset + 2] & 0xFF) << 8)
        | (store[offset + 3] & 0xFF);
  }

  /** Resource-free big-endian 8-byte read; exercisable without an archive on the classpath. */
  public static long readLong(byte[] store, int offset) {
    long value = 0L;
    for (int i = 0; i < 8; i++) {
      value = (value << 8) | (store[offset + i] & 0xFF);
    }
    return value;
  }

  private static byte[] data() {
    byte[] local = data;
    if (local == null) {
      synchronized (ConstantStore.class) {
        local = data;
        if (local == null) {
          local = load();
          data = local;
        }
      }
    }
    return local;
  }

  private static byte[] load() {
    InputStream in = ConstantStore.class.getResourceAsStream(RESOURCE);
    if (in == null) {
      throw new IllegalStateException("Obfaryn constant store missing: " + RESOURCE);
    }
    try {
      byte[] chunk = new byte[8192];
      byte[] out = new byte[8192];
      int total = 0;
      int read;
      while ((read = in.read(chunk)) != -1) {
        if (total + read > out.length) {
          int size = out.length << 1;
          while (size < total + read) {
            size <<= 1;
          }
          byte[] grown = new byte[size];
          System.arraycopy(out, 0, grown, 0, total);
          out = grown;
        }
        System.arraycopy(chunk, 0, out, total, read);
        total += read;
      }
      if (total == out.length) {
        return out;
      }
      byte[] exact = new byte[total];
      System.arraycopy(out, 0, exact, 0, total);
      return exact;
    } catch (IOException e) {
      throw new IllegalStateException("Obfaryn constant store unreadable: " + RESOURCE, e);
    } finally {
      try {
        in.close();
      } catch (IOException ignored) {
        // closing a fully read resource stream cannot affect the loaded bytes
      }
    }
  }
}
