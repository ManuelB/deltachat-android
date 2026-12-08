package org.thoughtcrime.securesms.payments;

import android.text.TextUtils;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.b44t.messenger.DcContext;
import org.thoughtcrime.securesms.payments.solana.SolanaKeypair;
import org.thoughtcrime.securesms.payments.solana.SolanaPublicKey;
import org.thoughtcrime.securesms.payments.solana.SolanaRpc;

/**
 * Stores the Solana wallet of a profile and the wallets known for its contacts.
 *
 * <p>Everything is kept in the database of the profile (as "ui." config values), next to the
 * OpenPGP key of the profile. The wallet is therefore part of backups and moves to other devices
 * together with the profile.
 */
public final class WalletStore {
  private static final String KEY_SECRET = "ui.solana.secret_key";
  private static final String KEY_FROM_OPENPGP = "ui.solana.from_openpgp_key";
  private static final String KEY_NETWORK = "ui.solana.network";
  private static final String KEY_RPC_URL = "ui.solana.rpc_url";
  private static final String KEY_CONTACT_WALLET = "ui.solana.contact_wallet.";
  private static final String KEY_CONTACT_WALLET_PROOF = "ui.solana.contact_wallet_proof.";
  private static final String PROOF_CONFIRMED = "confirmed";
  private static final String PROOF_CLAIMED = "claimed";

  /** The Solana networks. Mainnet is the default; money on Devnet is play money for testing. */
  public enum Network {
    DEVNET("devnet", "https://api.devnet.solana.com"),
    MAINNET("mainnet", "https://api.mainnet-beta.solana.com");

    public final String id;
    public final String defaultRpcUrl;

    Network(String id, String defaultRpcUrl) {
      this.id = id;
      this.defaultRpcUrl = defaultRpcUrl;
    }
  }

  private WalletStore() {}

  public static boolean hasWallet(@NonNull DcContext dcContext) {
    return !TextUtils.isEmpty(dcContext.getConfig(KEY_SECRET));
  }

  /** Returns the wallet of the profile or null if there is none. */
  public static @Nullable SolanaKeypair getKeypair(@NonNull DcContext dcContext) {
    String secret = dcContext.getConfig(KEY_SECRET);
    if (TextUtils.isEmpty(secret)) {
      return null;
    }
    try {
      return SolanaKeypair.fromSecretKeyBase58(secret);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  /**
   * Sets the wallet of the profile. An existing wallet is never replaced: remove it explicitly
   * before, so that money cannot become unreachable by accident.
   *
   * @return false if there is a wallet already
   */
  public static boolean setKeypair(
      @NonNull DcContext dcContext, @NonNull SolanaKeypair keypair, boolean fromOpenPgpKey) {
    if (hasWallet(dcContext)) {
      return false;
    }
    dcContext.setConfig(KEY_SECRET, keypair.toSecretKeyBase58());
    dcContext.setConfig(KEY_FROM_OPENPGP, fromOpenPgpKey ? "1" : "0");
    return true;
  }

  public static void removeWallet(@NonNull DcContext dcContext) {
    dcContext.setConfig(KEY_SECRET, null);
    dcContext.setConfig(KEY_FROM_OPENPGP, null);
  }

  /** Whether the wallet uses the key of the OpenPGP key of the profile. */
  public static boolean isFromOpenPgpKey(@NonNull DcContext dcContext) {
    return "1".equals(dcContext.getConfig(KEY_FROM_OPENPGP));
  }

  /** The network to use; Mainnet (real money) unless Devnet was chosen explicitly. */
  public static @NonNull Network getNetwork(@NonNull DcContext dcContext) {
    return networkOf(dcContext.getConfig(KEY_NETWORK));
  }

  /** The network for a stored setting; Mainnet if nothing or something unknown is stored. */
  static @NonNull Network networkOf(@Nullable String setting) {
    return Network.DEVNET.id.equals(setting) ? Network.DEVNET : Network.MAINNET;
  }

  public static void setNetwork(@NonNull DcContext dcContext, @NonNull Network network) {
    dcContext.setConfig(KEY_NETWORK, network.id);
    // a custom node belongs to one network
    dcContext.setConfig(KEY_RPC_URL, null);
  }

  /** The node to talk to: the custom one if set, otherwise the public node of the network. */
  public static @NonNull String getRpcUrl(@NonNull DcContext dcContext) {
    String custom = dcContext.getConfig(KEY_RPC_URL);
    return TextUtils.isEmpty(custom) ? getNetwork(dcContext).defaultRpcUrl : custom;
  }

  public static @NonNull String getCustomRpcUrl(@NonNull DcContext dcContext) {
    String custom = dcContext.getConfig(KEY_RPC_URL);
    return custom == null ? "" : custom;
  }

  public static void setCustomRpcUrl(@NonNull DcContext dcContext, @Nullable String url) {
    dcContext.setConfig(KEY_RPC_URL, TextUtils.isEmpty(url) ? null : url.trim());
  }

  public static @NonNull SolanaRpc getRpc(@NonNull DcContext dcContext) {
    return new SolanaRpc(getRpcUrl(dcContext));
  }

  /** Link showing the transaction in a block explorer. */
  public static @NonNull String getExplorerUrl(@NonNull DcContext dcContext, @NonNull String id) {
    String url = "https://explorer.solana.com/tx/" + id;
    return getNetwork(dcContext) == Network.DEVNET ? url + "?cluster=devnet" : url;
  }

  /**
   * Returns the wallet linked with the contact or null. Wallets are linked by {@link
   * PaymentIdentityExchange} when the contact proved to own them, and by {@link PaymentRequests}
   * when they were only mentioned in a signed message; see {@link #isContactWalletConfirmed}.
   */
  public static @Nullable SolanaPublicKey getContactWallet(
      @NonNull DcContext dcContext, int contactId) {
    String address = dcContext.getConfig(KEY_CONTACT_WALLET + contactId);
    if (TextUtils.isEmpty(address)) {
      return null;
    }
    try {
      return SolanaPublicKey.fromBase58(address);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  /**
   * Whether the contact proved to own the wallet linked with them, see {@link WalletBinding}.
   * Wallets linked by earlier versions count as not confirmed.
   */
  public static boolean isContactWalletConfirmed(@NonNull DcContext dcContext, int contactId) {
    return PROOF_CONFIRMED.equals(dcContext.getConfig(KEY_CONTACT_WALLET_PROOF + contactId));
  }

  /**
   * The names of the contacts whose wallets are known, by the address of the wallet. Reads a
   * setting per contact, so call it in the background.
   */
  public static @NonNull java.util.Map<String, String> getContactWalletNames(
      @NonNull DcContext dcContext) {
    java.util.Map<String, String> names = new java.util.LinkedHashMap<>();
    for (int contactId : dcContext.getContacts(0, null)) {
      SolanaPublicKey wallet = getContactWallet(dcContext, contactId);
      if (wallet != null) {
        names.put(wallet.toBase58(), dcContext.getContact(contactId).getDisplayName());
      }
    }
    return names;
  }

  /**
   * Reads a wallet address as typed in, pasted or scanned; QR codes for payments have the form
   * {@code solana:ADDRESS?amount=...}.
   *
   * @throws IllegalArgumentException if the text is not the address of a wallet
   */
  public static @NonNull SolanaPublicKey parseWalletAddress(@Nullable String text) {
    String address = text == null ? "" : text.trim();
    if (address.regionMatches(true, 0, "solana:", 0, 7)) {
      address = address.substring(7);
    }
    int end = address.indexOf('?');
    if (end >= 0) {
      address = address.substring(0, end);
    }
    SolanaPublicKey key = SolanaPublicKey.fromBase58(address);
    if (!key.isOnCurve()) {
      throw new IllegalArgumentException("not the address of a wallet");
    }
    return key;
  }

  /**
   * A second public node of Mainnet. The node of the Solana Foundation does not answer when asked
   * for the transactions of an address that has none or only a few.
   */
  private static final String MAINNET_HISTORY_RPC_URL = "https://solana-rpc.publicnode.com";

  /**
   * How long the first node gets to answer a question about the history before the next is asked.
   */
  private static final int HISTORY_TIMEOUT_MS = 8_000;

  /**
   * The nodes to ask for the history of a wallet, in this order: the next one is asked if a node
   * does not answer. A custom node is the only one, the user chose whom to tell their address.
   */
  public static @NonNull java.util.List<SolanaRpc> getHistoryRpcs(@NonNull DcContext dcContext) {
    return historyRpcs(getNetwork(dcContext), getCustomRpcUrl(dcContext));
  }

  static @NonNull java.util.List<SolanaRpc> historyRpcs(
      @NonNull Network network, @Nullable String customUrl) {
    java.util.List<SolanaRpc> nodes = new java.util.ArrayList<>();
    if (customUrl != null && !customUrl.isEmpty()) {
      nodes.add(new SolanaRpc(customUrl));
    } else if (network != Network.MAINNET) {
      nodes.add(new SolanaRpc(network.defaultRpcUrl));
    } else {
      nodes.add(new SolanaRpc(Network.MAINNET.defaultRpcUrl, HISTORY_TIMEOUT_MS));
      nodes.add(new SolanaRpc(MAINNET_HISTORY_RPC_URL));
    }
    return nodes;
  }

  /** The file caching the history of the wallet on the network in use. */
  public static @NonNull java.io.File getHistoryCache(
      @NonNull android.content.Context context,
      @NonNull DcContext dcContext,
      @NonNull SolanaPublicKey wallet) {
    return new java.io.File(
        new java.io.File(context.getCacheDir(), "wallet-history"),
        getNetwork(dcContext).id + "-" + wallet.toBase58() + ".json");
  }

  /** Link showing the wallet in a block explorer. */
  public static @NonNull String getExplorerAddressUrl(
      @NonNull DcContext dcContext, @NonNull String address) {
    String url = "https://explorer.solana.com/address/" + address;
    return getNetwork(dcContext) == Network.DEVNET ? url + "?cluster=devnet" : url;
  }

  static void setContactWallet(
      @NonNull DcContext dcContext,
      int contactId,
      @NonNull SolanaPublicKey wallet,
      boolean confirmed) {
    dcContext.setConfig(KEY_CONTACT_WALLET + contactId, wallet.toBase58());
    dcContext.setConfig(
        KEY_CONTACT_WALLET_PROOF + contactId, confirmed ? PROOF_CONFIRMED : PROOF_CLAIMED);
  }

  static void removeContactWallet(@NonNull DcContext dcContext, int contactId) {
    dcContext.setConfig(KEY_CONTACT_WALLET + contactId, null);
    dcContext.setConfig(KEY_CONTACT_WALLET_PROOF + contactId, null);
  }
}
