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
 * exactly as it embeds the prelink runtime. It reads only its own archive's resource through an
 * absolute path, so a renamed owning class still resolves the store, and a named module on the
 * module path reads it without a package being opened.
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
