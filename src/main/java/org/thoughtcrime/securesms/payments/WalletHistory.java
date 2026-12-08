package org.thoughtcrime.securesms.payments;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.thoughtcrime.securesms.payments.solana.SolanaPublicKey;
import org.thoughtcrime.securesms.payments.solana.SolanaRpc;

/**
 * The history of a wallet: what was sent to whom and what was received from whom.
 *
 * <p>The history is read from the network, so it also contains payments made with other apps or
 * devices. Transactions are found by the address of the wallet and by the address of its EURC
 * account, as a plain EURC transfer does not mention the wallet of the recipient. What a
 * transaction did is taken from the balances before and after it, which works for every kind of
 * transaction.
 */
public final class WalletHistory {
  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** How many of the latest transactions are shown. */
  public static final int LIMIT = 30;

  private static final int RETRIES = 4;
  private static final long RETRY_DELAY_MS = 2500;
  private static final long REQUEST_DELAY_MS = 120;

  private WalletHistory() {}

  /** What a transaction did to the wallet. */
  public static final class Entry {
    /** The ID of the transaction. */
    public final @NonNull String id;

    /** Seconds since 1970, 0 if unknown. */
    public final long time;

    /** Whether the network rejected the transaction; only the fee was paid then. */
    public final boolean failed;

    /** Change of the EURC of the wallet in units, negative if sent. */
    public final long eurc;

    /** Change of the SOL of the wallet in lamports without the fee, negative if sent. */
    public final long sol;

    /** The fee the wallet paid in lamports, 0 if another wallet paid it. */
    public final long fee;

    /** The wallet the money went to or came from, null if unknown. */
    public final @Nullable String counterparty;

    Entry(
        @NonNull String id,
        long time,
        boolean failed,
        long eurc,
        long sol,
        long fee,
        @Nullable String counterparty) {
      this.id = id;
      this.time = time;
      this.failed = failed;
      this.eurc = eurc;
      this.sol = sol;
      this.fee = fee;
      this.counterparty = counterparty;
    }

    /** Whether money left the wallet, looking at EURC first. */
    public boolean isOutgoing() {
      return eurc != 0 ? eurc < 0 : sol < 0;
    }

    /** Whether the transaction moved money at all, besides the fee. */
    public boolean movedMoney() {
      return eurc != 0 || sol != 0;
    }

    ObjectNode toJson() {
      ObjectNode node = MAPPER.createObjectNode();
      node.put("id", id);
      node.put("time", time);
      node.put("failed", failed);
      node.put("eurc", eurc);
      node.put("sol", sol);
      node.put("fee", fee);
      if (counterparty != null) {
        node.put("counterparty", counterparty);
      }
      return node;
    }

    static @Nullable Entry fromJson(JsonNode node) {
      String id = node.path("id").asText("");
      if (id.isEmpty()) {
        return null;
      }
      JsonNode counterparty = node.path("counterparty");
      return new Entry(
          id,
          node.path("time").asLong(),
          node.path("failed").asBoolean(),
          node.path("eurc").asLong(),
          node.path("sol").asLong(),
          node.path("fee").asLong(),
          counterparty.isTextual() ? counterparty.asText() : null);
    }
  }

  private static String keyOf(JsonNode accountKey) {
    return accountKey.isTextual() ? accountKey.asText() : accountKey.path("pubkey").asText("");
  }

  private static void addTokenBalances(
      Map<String, Long> deltas, JsonNode balances, String mint, int sign) {
    for (JsonNode balance : balances) {
      if (!mint.equals(balance.path("mint").asText())) {
        continue;
      }
      String owner = balance.path("owner").asText("");
      long amount;
      try {
        amount = Long.parseLong(balance.path("uiTokenAmount").path("amount").asText("0"));
      } catch (NumberFormatException e) {
        continue;
      }
      Long before = deltas.get(owner);
      deltas.put(owner, (before == null ? 0 : before) + sign * amount);
    }
  }

  /** The key whose change is the largest one in the opposite direction of {@code own}. */
  private static @Nullable String opposite(Map<String, Long> deltas, String wallet, long own) {
    String best = null;
    long bestAmount = 0;
    for (Map.Entry<String, Long> delta : deltas.entrySet()) {
      long amount = own < 0 ? delta.getValue() : -delta.getValue();
      if (amount > bestAmount && !delta.getKey().equals(wallet) && !delta.getKey().isEmpty()) {
        best = delta.getKey();
        bestAmount = amount;
      }
    }
    return best;
  }

  /**
   * Reads what a transaction did to the wallet.
   *
   * @param transaction the answer of the node to {@code getTransaction}
   * @return null if the node does not know the transaction
   */
  static @Nullable Entry parse(
      @NonNull String id, @NonNull JsonNode transaction, @NonNull SolanaPublicKey wallet) {
    if (transaction.isNull() || transaction.isMissingNode()) {
      return null;
    }
    String own = wallet.toBase58();
    JsonNode meta = transaction.path("meta");
    JsonNode keys = transaction.path("transaction").path("message").path("accountKeys");
    boolean failed = !meta.path("err").isNull() && !meta.path("err").isMissingNode();

    // SOL
    Map<String, Long> solDeltas = new LinkedHashMap<>();
    JsonNode pre = meta.path("preBalances");
    JsonNode post = meta.path("postBalances");
    for (int i = 0; i < keys.size() && i < pre.size() && i < post.size(); i++) {
      solDeltas.put(keyOf(keys.get(i)), post.get(i).asLong() - pre.get(i).asLong());
    }
    boolean paysFee = keys.size() > 0 && own.equals(keyOf(keys.get(0)));
    long fee = paysFee ? meta.path("fee").asLong() : 0;
    Long ownSol = solDeltas.get(own);
    long sol = (ownSol == null ? 0 : ownSol) + fee;

    // EURC
    Map<String, Long> eurcDeltas = new HashMap<>();
    String mint = Eurc.MINT.toBase58();
    addTokenBalances(eurcDeltas, meta.path("preTokenBalances"), mint, -1);
    addTokenBalances(eurcDeltas, meta.path("postTokenBalances"), mint, 1);
    Long ownEurc = eurcDeltas.get(own);
    long eurc = ownEurc == null ? 0 : ownEurc;

    String counterparty = null;
    if (eurc != 0) {
      counterparty = opposite(eurcDeltas, own, eurc);
    } else if (sol != 0) {
      counterparty = opposite(solDeltas, own, sol);
    }
    return new Entry(
        id, transaction.path("blockTime").asLong(), failed, eurc, sol, fee, counterparty);
  }

  /** Something that is told how far loading is. */
  public interface Progress {
    void onProgress(int done, int total);
  }

  private interface Request<T> {
    T run() throws IOException;
  }

  /** Public nodes limit the number of requests: wait and try again if they refuse. */
  private static <T> T patiently(Request<T> request) throws IOException, InterruptedException {
    IOException last = null;
    for (int attempt = 0; attempt < RETRIES; attempt++) {
      try {
        return request.run();
      } catch (IOException e) {
        String message = String.valueOf(e.getMessage());
        if (!message.contains("429") && !message.toLowerCase().contains("too many")) {
          throw e;
        }
        last = e;
        Thread.sleep(RETRY_DELAY_MS * (attempt + 1));
      }
    }
    throw last;
  }

  /**
   * Loads the latest transactions of the wallet, the newest first.
   *
   * @param nodes the nodes to ask: if one does not answer or fails, the next one is asked
   * @param cache where transactions loaded before are kept, they do not change any more; may be
   *     null
   */
  public static @NonNull List<Entry> load(
      @NonNull List<SolanaRpc> nodes,
      @NonNull SolanaPublicKey wallet,
      @Nullable File cache,
      @Nullable Progress progress)
      throws IOException, InterruptedException {
    IOException last = new IOException("no node to ask");
    for (SolanaRpc rpc : nodes) {
      try {
        return load(rpc, wallet, cache, progress);
      } catch (IOException e) {
        last = e;
      }
    }
    throw last;
  }

  /** Loads the latest transactions of the wallet from one node, see the other {@code load()}. */
  static @NonNull List<Entry> load(
      @NonNull SolanaRpc rpc,
      @NonNull SolanaPublicKey wallet,
      @Nullable File cache,
      @Nullable Progress progress)
      throws IOException, InterruptedException {
    Map<String, Entry> known = readCache(cache);

    // newest first, by the place in the chain
    Map<String, Long> slots = new HashMap<>();
    List<SolanaPublicKey> addresses = new ArrayList<>();
    addresses.add(wallet);
    addresses.add(SolanaPublicKey.associatedTokenAddress(wallet, Eurc.MINT));
    for (SolanaPublicKey address : addresses) {
      for (SolanaRpc.SignatureInfo info :
          patiently(() -> rpc.getSignaturesForAddress(address, LIMIT))) {
        slots.put(info.signature, info.slot);
      }
    }
    List<String> ids = new ArrayList<>(slots.keySet());
    Collections.sort(
        ids,
        (a, b) -> {
          int bySlot = Long.compare(slots.get(b), slots.get(a));
          return bySlot != 0 ? bySlot : a.compareTo(b);
        });
    if (ids.size() > LIMIT) {
      ids = ids.subList(0, LIMIT);
    }

    List<Entry> entries = new ArrayList<>();
    boolean cacheChanged = false;
    for (int i = 0; i < ids.size(); i++) {
      String id = ids.get(i);
      Entry entry = known.get(id);
      if (entry == null) {
        Thread.sleep(REQUEST_DELAY_MS);
        entry = parse(id, patiently(() -> rpc.getTransaction(id)), wallet);
        if (entry != null) {
          known.put(id, entry);
          cacheChanged = true;
        }
      }
      if (entry != null) {
        entries.add(entry);
      }
      if (progress != null) {
        progress.onProgress(i + 1, ids.size());
      }
    }
    if (cacheChanged) {
      writeCache(cache, entries);
    }
    return entries;
  }

  /**
   * Returns the transactions loaded before, the newest first, without asking the network. Empty if
   * the history was never loaded.
   */
  public static @NonNull List<Entry> cached(@Nullable File cache) {
    List<Entry> entries = new java.util.ArrayList<>(readCache(cache).values());
    java.util.Collections.sort(entries, (a, b) -> Long.compare(b.time, a.time));
    return entries;
  }

  private static @NonNull Map<String, Entry> readCache(@Nullable File cache) {
    Map<String, Entry> entries = new HashMap<>();
    if (cache != null && cache.isFile()) {
      try {
        for (JsonNode node : MAPPER.readTree(cache)) {
          Entry entry = Entry.fromJson(node);
          if (entry != null) {
            entries.put(entry.id, entry);
          }
        }
      } catch (IOException | RuntimeException e) {
        // a broken cache is loaded again from the network
        entries.clear();
      }
    }
    return entries;
  }

  private static void writeCache(@Nullable File cache, @NonNull List<Entry> entries) {
    if (cache == null) {
      return;
    }
    ArrayNode array = MAPPER.createArrayNode();
    for (Entry entry : entries) {
      array.add(entry.toJson());
    }
    try {
      File dir = cache.getParentFile();
      if (dir != null) {
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
      }
      MAPPER.writeValue(cache, array);
    } catch (IOException e) {
      // the cache only saves requests
    }
  }
}
