package org.thoughtcrime.securesms.payments.solana;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import net.i2p.crypto.eddsa.EdDSAEngine;
import net.i2p.crypto.eddsa.EdDSAPrivateKey;
import net.i2p.crypto.eddsa.spec.EdDSANamedCurveTable;
import net.i2p.crypto.eddsa.spec.EdDSAParameterSpec;
import net.i2p.crypto.eddsa.spec.EdDSAPrivateKeySpec;

/** An Ed25519 key pair given by its 32 bytes seed, the secret of a Solana wallet. */
public final class SolanaKeypair {
  public static final int SEED_LENGTH = 32;
  public static final int SIGNATURE_LENGTH = 64;

  private static final EdDSAParameterSpec ED25519 = EdDSANamedCurveTable.getByName("Ed25519");

  private final byte[] seed;
  private final EdDSAPrivateKeySpec privateKeySpec;
  private final SolanaPublicKey publicKey;

  private SolanaKeypair(byte[] seed) {
    if (seed == null || seed.length != SEED_LENGTH) {
      throw new IllegalArgumentException("the seed must have 32 bytes");
    }
    this.seed = seed.clone();
    this.privateKeySpec = new EdDSAPrivateKeySpec(this.seed, ED25519);
    this.publicKey = new SolanaPublicKey(privateKeySpec.getA().toByteArray());
  }

  public static SolanaKeypair fromSeed(byte[] seed) {
    return new SolanaKeypair(seed);
  }

  public static SolanaKeypair generate() {
    byte[] seed = new byte[SEED_LENGTH];
    new SecureRandom().nextBytes(seed);
    return new SolanaKeypair(seed);
  }

  /**
   * Reads the format used by other Solana wallets for exporting and importing: Base58 of the seed
   * followed by the public key (64 bytes); the bare seed (32 bytes) is accepted as well.
   *
   * @throws IllegalArgumentException if the text is not a secret key
   */
  public static SolanaKeypair fromSecretKeyBase58(String text) {
    byte[] bytes = Base58.decode(text.trim());
    if (bytes.length != SEED_LENGTH && bytes.length != SEED_LENGTH + SolanaPublicKey.LENGTH) {
      throw new IllegalArgumentException("not a Solana secret key");
    }
    byte[] seed = new byte[SEED_LENGTH];
    System.arraycopy(bytes, 0, seed, 0, SEED_LENGTH);
    SolanaKeypair keypair = new SolanaKeypair(seed);
    if (bytes.length > SEED_LENGTH) {
      byte[] publicKey = new byte[SolanaPublicKey.LENGTH];
      System.arraycopy(bytes, SEED_LENGTH, publicKey, 0, publicKey.length);
      if (!keypair.publicKey.equals(new SolanaPublicKey(publicKey))) {
        throw new IllegalArgumentException("the public key does not belong to the secret key");
      }
    }
    return keypair;
  }

  /** The secret key as other Solana wallets import it: Base58 of seed and public key. */
  public String toSecretKeyBase58() {
    byte[] bytes = new byte[SEED_LENGTH + SolanaPublicKey.LENGTH];
    System.arraycopy(seed, 0, bytes, 0, SEED_LENGTH);
    System.arraycopy(publicKey.toBytes(), 0, bytes, SEED_LENGTH, SolanaPublicKey.LENGTH);
    return Base58.encode(bytes);
  }

  public byte[] getSeed() {
    return seed.clone();
  }

  public SolanaPublicKey getPublicKey() {
    return publicKey;
  }

  public byte[] sign(byte[] message) {
    try {
      EdDSAEngine engine = new EdDSAEngine(MessageDigest.getInstance(ED25519.getHashAlgorithm()));
      engine.initSign(new EdDSAPrivateKey(privateKeySpec));
      return engine.signOneShot(message);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
