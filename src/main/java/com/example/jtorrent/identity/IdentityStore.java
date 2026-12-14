package com.example.jtorrent.identity;

import com.example.jtorrent.util.Base32;
import com.example.jtorrent.util.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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

/** Keeps the node identity in the state directory. */
public final class IdentityStore {

  public static final String FILE_NAME = "identity.json";
  private static final int VERSION = 1;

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
  public synchronized NodeIdentity loadOrCreate() throws IOException {
    if (Files.exists(file)) {
      return read();
    }
    return create();
  }

  /**
   * Replace the identity by a new one, keeping the old file as identity.json.bak. Call it only when the user said so.
   *
   * @return the new identity
   * @throws IOException if the files cannot be written
   */
  public synchronized NodeIdentity reset() throws IOException {
    if (Files.exists(file)) {
      Files.move(file, file.resolveSibling(FILE_NAME + ".bak"), StandardCopyOption.REPLACE_EXISTING);
    }
    return create();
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
    Files.createDirectories(dir);
    Path temp = dir.resolve(FILE_NAME + ".tmp");
    Files.deleteIfExists(temp);
    Files.createFile(temp);
    try {
      permissions.restrict(temp); // before the keys are written
      Files.writeString(temp, Json.writePretty(doc), StandardCharsets.UTF_8);
      Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (IOException | RuntimeException e) {
      Files.deleteIfExists(temp);
      throw e;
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
