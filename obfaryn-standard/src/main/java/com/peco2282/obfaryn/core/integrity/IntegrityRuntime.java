package com.peco2282.obfaryn.core.integrity;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.security.CodeSource;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Provides runtime integrity verification of JAR files based on a manifest and
 * signature mechanism. The integrity verification ensures the authenticity and
 * consistency of the application JAR contents, including its associated integrity
 * metadata.
 * This class is final and cannot be instantiated.
 *
 * @see IntegrityProtection#inject 
 */
@SuppressWarnings("unused")
public final class IntegrityRuntime {
  private static final String MANIFEST = "META-INF/obfaryn/integrity.bin";
  private static final String SIGNATURE = "META-INF/obfaryn/integrity.sig";
  private static final Set<String> VERIFIED = new HashSet<>();

  private IntegrityRuntime() {}

  public static synchronized void verify(Class<?> anchor, String publicKeyBase64) {
    try {
      CodeSource codeSource = anchor.getProtectionDomain().getCodeSource();
      URL location = codeSource == null ? null : codeSource.getLocation();
      if (location == null) {
        throw new SecurityException(
            "Cannot verify integrity: the anchor class " + anchor.getName()
                + " has no code-source location, so this launch path does not expose a JAR to verify."
                + " This is not a sealing failure; integrity verification is unsupported on this launch path.");
      }
      if (!"file".equals(location.getProtocol())) {
        throw new SecurityException(
            "Cannot verify integrity: the anchor class " + anchor.getName()
                + " was loaded from a non-file code source <" + location + ">,"
                + " which cannot be resolved to a local JAR on this launch path."
                + " This is not a sealing failure; integrity verification needs a file-backed JAR.");
      }
      File file = new File(location.toURI());
      if (!file.isFile()) {
        throw new SecurityException(
            "Cannot verify integrity: the code source <" + location + "> of the anchor class "
                + anchor.getName() + " does not resolve to a JAR file (it is "
                + (file.isDirectory()
                    ? "a directory, e.g. an exploded/unpacked plugin or a classes directory"
                    : "absent or not a regular file")
                + "). This is not a sealing failure; this launch path does not load the sealed JAR"
                + " (for example a loader that supplies the plugin by a path other than its real JAR).");
      }
      String identity = file.getCanonicalPath() + '\n' + file.length() + '\n' + file.lastModified() + '\n' + publicKeyBase64;
      if (VERIFIED.contains(identity)) return;
      PublicKey key = KeyFactory.getInstance("RSA").generatePublic(
          new X509EncodedKeySpec(Base64.getDecoder().decode(publicKeyBase64)));
      try (JarFile jar = new JarFile(file, false)) {
        Set<String> names = new HashSet<>();
        Map<String, JarEntry> entries = new HashMap<>();
        JarEntry manifestEntry = null;
        JarEntry signatureEntry = null;
        Enumeration<JarEntry> enumeration = jar.entries();
        while (enumeration.hasMoreElements()) {
          JarEntry entry = enumeration.nextElement();
          String name = entry.getName();
          if (!names.add(name)) {
            throw new SecurityException("Duplicate JAR entry: " + name);
          }
          if (MANIFEST.equals(name)) {
            manifestEntry = entry;
          } else if (SIGNATURE.equals(name)) {
            signatureEntry = entry;
          } else if (!entry.isDirectory()) {
            entries.put(name, entry);
          }
        }
        if (manifestEntry == null || signatureEntry == null
            || manifestEntry.isDirectory() || signatureEntry.isDirectory()) {
          throw new SecurityException(
              "No Obfaryn integrity metadata in " + file + " ("
                  + describeMissingMetadata(manifestEntry, signatureEntry)
                  + "): the JAR opened but is not sealed, or this launch path loaded a JAR that is"
                  + " not the sealed artifact.");
        }
        byte[] manifest = readBytes(jar, manifestEntry);
        byte[] signature = readBytes(jar, signatureEntry);
        Signature verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(key);
        verifier.update(manifest);
        if (!verifier.verify(signature)) {
          throw new SecurityException("Invalid integrity signature");
        }
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(manifest))) {
          if (input.readInt() != 0x56424931) {
            throw new SecurityException("Invalid integrity manifest magic");
          }
          int count = input.readInt();
          if (count < 0 || count != entries.size()) {
            throw new SecurityException("Integrity entry count mismatch");
          }
          Set<String> manifestNames = new HashSet<>();
          MessageDigest digest = MessageDigest.getInstance("SHA-256");
          byte[] buffer = new byte[8192];
          for (int i = 0; i < count; i++) {
            String name = input.readUTF();
            if (!manifestNames.add(name) || MANIFEST.equals(name) || SIGNATURE.equals(name)) {
              throw new SecurityException("Invalid or duplicate manifest entry: " + name);
            }
            if (input.readInt() != 32) {
              throw new SecurityException("Invalid integrity digest length");
            }
            byte[] expected = new byte[32];
            input.readFully(expected);
            JarEntry entry = entries.remove(name);
            if (entry == null) {
              throw new SecurityException("Missing JAR entry: " + name);
            }
            digest.reset();
            try (InputStream content = jar.getInputStream(entry)) {
              int length;
              while ((length = content.read(buffer)) != -1) {
                digest.update(buffer, 0, length);
              }
            }
            if (!MessageDigest.isEqual(expected, digest.digest())) {
              throw new SecurityException("Integrity digest mismatch: " + name);
            }
          }
          if (input.read() != -1 || !entries.isEmpty()) {
            throw new SecurityException("Unexpected integrity manifest data or JAR entries");
          }
        }
      }
      VERIFIED.add(identity);
    } catch (SecurityException exception) {
      throw exception;
    } catch (Exception exception) {
      throw new SecurityException("JAR integrity verification failed", exception);
    }
  }

  /**
   * Recomputes this archive's integrity digest from its own bytes and folds it into an int key seed.
   *
   * This is the simple reference implementation: it XOR-folds the SHA-256 of each eligible entry
   * (every non-directory entry except the integrity metadata and the listed key-material carriers)
   * in sorted order. A build computes the same value as {@code D_build} and bakes {@code secret ^
   * D_build} into the carrier, so an untampered archive yields {@code D_runtime == D_build} and the
   * seed term cancels; any tampering changes the digest and corrupts every key derived through it.
   * Key material carriers and this helper are excluded so the digest does not depend on values that
   * are themselves derived from it. Requires a file-backed archive, like {@link #verify}.
   *
   * @param anchor class whose code source locates the archive to digest.
   * @param excluded entry names to skip (the carrier classes and this helper); metadata is always skipped.
   */
  public static synchronized int keySeed(Class<?> anchor, String[] excluded) {
    try {
      CodeSource codeSource = anchor.getProtectionDomain().getCodeSource();
      URL location = codeSource == null ? null : codeSource.getLocation();
      if (location == null || !"file".equals(location.getProtocol())) {
        throw new SecurityException(
            "Cannot derive the integrity key seed: the anchor class " + anchor.getName()
                + " has no file-backed code source, so integrity key binding is unsupported on this launch path.");
      }
      File file = new File(location.toURI());
      if (!file.isFile()) {
        throw new SecurityException(
            "Cannot derive the integrity key seed: the code source <" + location + "> of the anchor class "
                + anchor.getName() + " does not resolve to a JAR file on this launch path.");
      }
      Set<String> skip = new HashSet<>(Arrays.asList(excluded));
      skip.add(MANIFEST);
      skip.add(SIGNATURE);
      try (JarFile jar = new JarFile(file, false)) {
        List<String> names = new ArrayList<>();
        Enumeration<JarEntry> enumeration = jar.entries();
        while (enumeration.hasMoreElements()) {
          JarEntry entry = enumeration.nextElement();
          if (entry.isDirectory()) {
            continue;
          }
          String name = entry.getName();
          if (!skip.contains(name)) {
            names.add(name);
          }
        }
        Collections.sort(names);
        int accumulator = 0;
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[8192];
        for (String name : names) {
          digest.reset();
          try (InputStream content = jar.getInputStream(jar.getJarEntry(name))) {
            int length;
            while ((length = content.read(buffer)) != -1) {
              digest.update(buffer, 0, length);
            }
          }
          byte[] hash = digest.digest();
          int contentInt = ((hash[0] & 0xFF) << 24) | ((hash[1] & 0xFF) << 16)
              | ((hash[2] & 0xFF) << 8) | (hash[3] & 0xFF);
          accumulator = seedMix(accumulator, name.hashCode());
          accumulator = seedMix(accumulator, contentInt);
        }
        return accumulator;
      }
    } catch (SecurityException exception) {
      throw exception;
    } catch (Exception exception) {
      throw new SecurityException("Integrity key-seed derivation failed", exception);
    }
  }

  private static int seedMix(int accumulator, int value) {
    return Integer.rotateLeft(accumulator ^ value, 7) * -1640531527;
  }

  private static String describeMissingMetadata(JarEntry manifest, JarEntry signature) {
    boolean noManifest = manifest == null || manifest.isDirectory();
    boolean noSignature = signature == null || signature.isDirectory();
    if (noManifest && noSignature) {
      return "neither " + MANIFEST + " nor " + SIGNATURE + " is present";
    }
    return (noManifest ? MANIFEST : SIGNATURE) + " is missing";
  }

  private static byte[] readBytes(JarFile jar, JarEntry entry) throws IOException {
    try (InputStream input = jar.getInputStream(entry);
        ByteArrayOutputStream output = new ByteArrayOutputStream()) {
      byte[] buffer = new byte[8192];
      int length;
      while ((length = input.read(buffer)) != -1) {
        output.write(buffer, 0, length);
      }
      return output.toByteArray();
    }
  }
}
