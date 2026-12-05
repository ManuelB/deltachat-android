package org.thoughtcrime.securesms.payments;

import android.content.Context;
import android.util.Log;
import androidx.annotation.NonNull;
import chat.delta.rpc.Rpc;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import org.thoughtcrime.securesms.payments.solana.Base64;
import org.thoughtcrime.securesms.payments.solana.SolanaKeypair;
import org.thoughtcrime.securesms.payments.solana.SolanaPublicKey;

/**
 * Gets the wallets that belong to OpenPGP keys, see {@link OpenPgpEd25519}. Blocking, to be called
 * from background threads.
 */
public final class OpenPgpWalletKeys {
  private static final String TAG = OpenPgpWalletKeys.class.getSimpleName();
  private static final String VCARD_KEY_PREFIX = "KEY:data:application/pgp-keys;base64\\,";

  private OpenPgpWalletKeys() {}

  /**
   * Returns the wallet belonging to the OpenPGP key of the profile.
   *
   * @throws OpenPgpEd25519.UnsupportedKeyException if the key is not an Ed25519 key
   */
  public static @NonNull SolanaKeypair ownKeypair(
      @NonNull Context context, @NonNull Rpc rpc, int accountId) throws Exception {
    // the core exports keys to files only; use a private directory and remove it at once
    File dir = new File(context.getCacheDir(), "wallet-key-" + System.nanoTime());
    try {
      if (!dir.mkdirs()) {
        throw new IOException("Cannot create " + dir);
      }
      rpc.exportSelfKeys(accountId, dir.getAbsolutePath(), null);
      File[] files = dir.listFiles();
      if (files != null) {
        for (File file : files) {
          if (file.getName().startsWith("private-key-") && file.getName().contains("default")) {
            byte[] key = OpenPgpEd25519.dearmor(readFile(file));
            return SolanaKeypair.fromSeed(OpenPgpEd25519.secretSeed(key));
          }
        }
      }
      throw new IOException("The private key was not exported");
    } finally {
      File[] files = dir.listFiles();
      if (files != null) {
        for (File file : files) {
          if (!file.delete()) {
            Log.e(TAG, "Cannot delete temporary key file");
          }
        }
      }
      dir.delete();
    }
  }

  /**
   * Returns the address of the wallet belonging to the OpenPGP key of the contact. Money sent to it
   * can be claimed by the contact with their OpenPGP key.
   *
   * @throws OpenPgpEd25519.UnsupportedKeyException if the key is not an Ed25519 key
   */
  public static @NonNull SolanaPublicKey contactAddress(
      @NonNull Rpc rpc, int accountId, int contactId) throws Exception {
    String vcard = rpc.makeVcard(accountId, Collections.singletonList(contactId));
    for (String line : vcard.split("\r?\n")) {
      if (line.startsWith(VCARD_KEY_PREFIX)) {
        byte[] key = Base64.decode(line.substring(VCARD_KEY_PREFIX.length()));
        return new SolanaPublicKey(OpenPgpEd25519.publicKey(key));
      }
    }
    throw new OpenPgpEd25519.UnsupportedKeyException("the contact has no key");
  }

  private static String readFile(File file) throws IOException {
    byte[] data = new byte[(int) file.length()];
    try (FileInputStream in = new FileInputStream(file)) {
      int offset = 0;
      while (offset < data.length) {
        int read = in.read(data, offset, data.length - offset);
        if (read < 0) {
          break;
        }
        offset += read;
      }
    }
    return new String(data, StandardCharsets.ISO_8859_1);
  }
}
