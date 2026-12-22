package com.example.jtorrent.identity;

import com.example.jtorrent.util.Base32;
import com.example.jtorrent.util.Json;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/** Keeps the node identity in the state directory. */
public final class IdentityStore {

  public static final String FILE_NAME = "identity.json";
  private static final int VERSION = 1;
  // An overlapping file lock in the same JVM throws instead of waiting for the owner.
  private static final ReentrantLock PROCESS_LOCK = new ReentrantLock();

  private final Path file;
  private final OwnerOnlyFiles permissions;

  public IdentityStore(Path stateDir) {
    this(stateDir, OwnerOnlyFiles.system());
  }

  public IdentityStore(Path stateDir, OwnerOnlyFiles permissions) {
    this.file = stateDir.resolve(FILE_NAME);
    this.permissions = permissions;
  }

  /**
   * Load the identity, creating it on first run.
   *
   * @return the identity
   * @throws IdentityCorruptedException if the file exists but cannot be trusted
   * @throws IOException if the file cannot be read or written
   */
  public NodeIdentity loadOrCreate() throws IOException {
    try {
      return read();
    } catch (NoSuchFileException absent) {
      return withFileLock(() -> Files.notExists(file, LinkOption.NOFOLLOW_LINKS) ? create() : read());
    }
  }

  /**
   * Replace the identity by a new one, keeping the old file as identity.json.bak. Call it only when the user said so.
   *
   * @return the new identity
   * @throws IOException if the files cannot be written
   */
  public NodeIdentity reset() throws IOException {
    return withFileLock(() -> {
      if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
        Files.move(file, file.resolveSibling(FILE_NAME + ".bak"), StandardCopyOption.REPLACE_EXISTING);
      }
      return create();
    });
  }

  private interface IdentityOperation {
    NodeIdentity run() throws IOException;
  }

  @SuppressWarnings("try") // Closing the lock releases it after the operation.
  private NodeIdentity withFileLock(IdentityOperation operation) throws IOException {
    PROCESS_LOCK.lock();
    try {
      Path directory = file.toAbsolutePath().getParent();
      if (Files.notExists(directory)) {
        Files.createDirectories(directory);
      }
      // Keep the lock file in place so a waiting process always locks the same file.
      try (FileChannel channel = FileChannel.open(file.resolveSibling(FILE_NAME + ".lock"),
          StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
          var lock = channel.lock()) {
        return operation.run();
      }
    } finally {
      PROCESS_LOCK.unlock();
    }
  }

  private NodeIdentity create() throws IOException {
    try {
      NodeIdentity identity = new NodeIdentity(KeyPairGenerator.getInstance("Ed25519").generateKeyPair(),
          KeyPairGenerator.getInstance("X25519").generateKeyPair());
      write(identity);
      return identity;
    } catch (GeneralSecurityException e) {
      throw new IOException("This Java runtime cannot generate Ed25519/X25519 keys: " + e.getMessage(), e);
    }
  }

  private void write(NodeIdentity identity) throws IOException {
    Map<String, Object> doc = new LinkedHashMap<>();
    doc.put("version", VERSION);
    doc.put("signingPrivate", Base64.getEncoder().encodeToString(identity.signingPair().getPrivate().getEncoded()));
    doc.put("signingPublic", Base32.encode(identity.nodeId()));
    doc.put("agreementPrivate",
        Base64.getEncoder().encodeToString(identity.agreementPair().getPrivate().getEncoded()));
    doc.put("agreementPublic", Base32.encode(identity.agreementPublicKey()));
    Path dir = file.toAbsolutePath().getParent();
    Path temp = Files.createTempFile(dir, ".identity-", ".tmp");
    try {
      permissions.restrict(temp); // before the keys are written
      Files.writeString(temp, Json.writePretty(doc), StandardCharsets.UTF_8);
      Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  @SuppressWarnings("unchecked")
  private NodeIdentity read() throws IOException {
    try {
      Object parsed = Json.parse(Files.readString(file, StandardCharsets.UTF_8));
      if (!(parsed instanceof Map<?, ?>)) {
        throw new IllegalArgumentException("not an object");
      }
      Map<String, Object> doc = (Map<String, Object>) parsed;
      KeyPair signing = pair("Ed25519", text(doc, "signingPrivate"), Base32.decode(text(doc, "signingPublic")),
          true);
      KeyPair agreement = pair("X25519", text(doc, "agreementPrivate"), Base32.decode(text(doc, "agreementPublic")),
          false);
      return new NodeIdentity(signing, agreement);
    } catch (IllegalArgumentException | GeneralSecurityException | ClassCastException e) {
      throw damaged(e);
    }
  }

  private IdentityCorruptedException damaged(Throwable cause) {
    return new IdentityCorruptedException("The identity file " + file + " is damaged (" + cause.getMessage()
        + "). Nothing was changed. Restore it from a backup, or make a new identity with --reset-identity "
        + "(links made with the old identity will no longer lead to this node).", cause);
  }

  private static String text(Map<String, Object> doc, String key) {
    if (!(doc.get(key) instanceof String value)) {
      throw new IllegalArgumentException("missing " + key);
    }
    return value;
  }

  /** Rebuild a pair and prove the two halves belong together. */
  private static KeyPair pair(String algorithm, String privateBase64, byte[] publicRaw, boolean signing)
      throws GeneralSecurityException {
    PrivateKey privateKey = KeyFactory.getInstance(algorithm)
        .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(privateBase64)));
    var publicKey = signing ? NodeIdentity.signingPublic(publicRaw) : NodeIdentity.agreementPublic(publicRaw);
    if (signing) {
      byte[] probe = "peernexus identity check".getBytes(StandardCharsets.UTF_8);
      Signature signature = Signature.getInstance("Ed25519");
      signature.initSign(privateKey);
      signature.update(probe);
      byte[] sig = signature.sign();
      Signature verifier = Signature.getInstance("Ed25519");
      verifier.initVerify(publicKey);
      verifier.update(probe);
      if (!verifier.verify(sig)) {
        throw new GeneralSecurityException("the signing keys do not belong together");
      }
    } else {
      KeyPair ephemeral = KeyPairGenerator.getInstance("X25519").generateKeyPair();
      byte[] one = NodeIdentity.agree(privateKey, NodeIdentity.raw(ephemeral.getPublic()));
      byte[] two = NodeIdentity.agree(ephemeral.getPrivate(), publicRaw);
      if (!Arrays.equals(one, two)) {
        throw new GeneralSecurityException("the transport keys do not belong together");
      }
    }
    return new KeyPair(publicKey, privateKey);
  }
}
