package org.thoughtcrime.securesms.payments;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.thoughtcrime.securesms.payments.solana.SolanaKeypair;
import org.thoughtcrime.securesms.payments.solana.SolanaPublicKey;
import org.thoughtcrime.securesms.payments.solana.SolanaRpc;
import org.thoughtcrime.securesms.payments.solana.SolanaTransaction;

/** Tests sending SOL and the history of the wallet. */
public class WalletTest {
  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** A transfer of 85.04 EURC on Mainnet; a third wallet paid the fee. */
  private static final String TRANSFER_ID =
      "55h4pagiW5g5xc1nXgkV5VHEKF1kuYmhm1j9f6uaFgUnVmMLLnE4kQ7R5Bz6YbXYQPaNhkYMkrgavLj4CEB3g7TT";

  private static final String SENDER = "Hmc2dLxZZ4xfHqn2wFCTBu11oCpYiuwsj23JBjJmD4ni";
  private static final String RECIPIENT = "7mXWpVBaxC5xLAZ6Uzic2KTPeAM1KpiwdUkxdimHtJU2";
  private static final String FEE_PAYER = "AQ4ToCUUohHDg5Y2vnDgQDHeF2r4Wm7rZuKWDxEwMQBo";
  private static final long RENT = 890_880;

  @Rule public TemporaryFolder folder = new TemporaryFolder();

  private static JsonNode transfer() throws IOException {
    try (InputStream in = WalletTest.class.getResourceAsStream("/payments/eurc-transfer.json")) {
      return MAPPER.readTree(in);
    }
  }

  @Test
  public void parseSol() {
    assertEquals(1_000_000_000L, SolTransfer.parse("1"));
    assertEquals(50_000_000L, SolTransfer.parse("0,05"));
    assertEquals(50_000_000L, SolTransfer.parse(" .05 "));
    assertEquals(1L, SolTransfer.parse("0.000000001"));
    for (String invalid : new String[] {"", "0", "0.0000000001", "-1", "1e3", "1.2.3", "abc"}) {
      try {
        SolTransfer.parse(invalid);
        fail(invalid + " must not be accepted");
      } catch (IllegalArgumentException | ArithmeticException expected) {
        // fine
      }
    }
  }

  @Test
  public void checkSolTransfer() {
    SolanaPublicKey sender = SolanaKeypair.generate().getPublicKey();
    SolanaPublicKey recipient = SolanaKeypair.generate().getPublicKey();
    long fee = EurcTransfer.FEE_PER_SIGNATURE;
    long balance = 10_000_000;

    assertNull(SolTransfer.check(sender, recipient, 1_000_000, RENT, balance, 5).problem);
    assertEquals(
        SolTransfer.Problem.SAME_WALLET,
        SolTransfer.check(sender, sender, 1_000_000, RENT, balance, balance).problem);
    assertEquals(
        SolTransfer.Problem.NOT_A_WALLET,
        SolTransfer.check(
                sender,
                SolanaPublicKey.associatedTokenAddress(recipient, Eurc.MINT),
                1_000_000,
                RENT,
                balance,
                0)
            .problem);
    assertEquals(
        SolTransfer.Problem.INSUFFICIENT,
        SolTransfer.check(sender, recipient, balance, RENT, balance, 0).problem);

    // the wallet of the sender has to continue to exist
    SolTransfer.Check check =
        SolTransfer.check(sender, recipient, balance - fee - RENT + 1, RENT, balance, 0);
    assertEquals(SolTransfer.Problem.BELOW_RESERVE, check.problem);
    assertEquals(balance - fee - RENT, check.maxAmount());
    assertNull(SolTransfer.check(sender, recipient, check.maxAmount(), RENT, balance, 0).problem);

    // a new wallet needs the minimum balance, an existing one takes any amount
    assertEquals(
        SolTransfer.Problem.BELOW_MINIMUM,
        SolTransfer.check(sender, recipient, RENT - 1, RENT, balance, 0).problem);
    assertNull(SolTransfer.check(sender, recipient, RENT, RENT, balance, 0).problem);
    assertNull(SolTransfer.check(sender, recipient, 1, RENT, balance, RENT).problem);
  }

  @Test
  public void buildSolTransfer() {
    SolanaKeypair sender = SolanaKeypair.generate();
    SolanaPublicKey recipient = SolanaKeypair.generate().getPublicKey();
    SolanaTransaction transaction =
        SolTransfer.build(sender.getPublicKey(), recipient, 0x0102030405L, new byte[32]);
    assertEquals(1, transaction.getSigners().size());
    assertEquals(sender.getPublicKey(), transaction.getSigners().get(0));
    assertFalse(transaction.isFullySigned());
    transaction.sign(sender);
    assertTrue(transaction.isFullySigned());

    // header, 3 accounts (sender, recipient, system program), blockhash, 1 instruction
    byte[] message = transaction.getMessage();
    assertEquals(3 + 1 + 3 * 32 + 32 + 1 + 1 + 1 + 2 + 1 + 12, message.length);
    assertEquals(1, message[0]); // signatures
    assertEquals(0, message[1]); // readonly signers
    assertEquals(1, message[2]); // readonly non-signers: the system program
    int data = message.length - 12;
    assertEquals(2, message[data]); // SystemInstruction::Transfer
    assertEquals(0x05, message[data + 4]); // the amount, little-endian
    assertEquals(0x01, message[data + 8]);

    try {
      SolTransfer.build(sender.getPublicKey(), sender.getPublicKey(), 1, new byte[32]);
      fail("sending to oneself must not be possible");
    } catch (IllegalArgumentException expected) {
      // fine
    }
  }

  @Test
  public void parseWalletAddress() {
    assertEquals(SENDER, WalletStore.parseWalletAddress(" " + SENDER + "\n").toBase58());
    assertEquals(
        SENDER, WalletStore.parseWalletAddress("solana:" + SENDER + "?amount=1").toBase58());
    String tokenAccount =
        SolanaPublicKey.associatedTokenAddress(SolanaPublicKey.fromBase58(SENDER), Eurc.MINT)
            .toBase58();
    for (String invalid : new String[] {"", "hello", SENDER.substring(10), tokenAccount}) {
      try {
        WalletStore.parseWalletAddress(invalid);
        fail(invalid + " must not be accepted");
      } catch (IllegalArgumentException expected) {
        // fine
      }
    }
  }

  @Test
  public void historyOfSender() throws IOException {
    WalletHistory.Entry entry =
        WalletHistory.parse(TRANSFER_ID, transfer(), SolanaPublicKey.fromBase58(SENDER));
    assertEquals(TRANSFER_ID, entry.id);
    assertEquals(1796760191L, entry.time);
    assertFalse(entry.failed);
    assertEquals(-85_040_000L, entry.eurc);
    assertEquals(0, entry.sol);
    assertEquals(0, entry.fee);
    assertEquals(RECIPIENT, entry.counterparty);
    assertTrue(entry.isOutgoing());
    assertTrue(entry.movedMoney());
  }

  @Test
  public void historyOfRecipient() throws IOException {
    WalletHistory.Entry entry =
        WalletHistory.parse(TRANSFER_ID, transfer(), SolanaPublicKey.fromBase58(RECIPIENT));
    assertEquals(85_040_000L, entry.eurc);
    assertEquals(0, entry.sol);
    assertEquals(0, entry.fee);
    assertEquals(SENDER, entry.counterparty);
    assertFalse(entry.isOutgoing());
  }

  @Test
  public void historyOfFeePayer() throws IOException {
    WalletHistory.Entry entry =
        WalletHistory.parse(TRANSFER_ID, transfer(), SolanaPublicKey.fromBase58(FEE_PAYER));
    assertEquals(0, entry.eurc);
    assertEquals(0, entry.sol);
    assertEquals(10_425, entry.fee);
    assertNull(entry.counterparty);
    assertFalse(entry.movedMoney());
  }

  /** A transfer of SOL as nodes describe it. */
  private static ObjectNode solTransfer(String from, String to, long lamports, boolean failed) {
    ObjectNode transaction = MAPPER.createObjectNode();
    transaction.put("blockTime", 1_700_000_000L);
    ObjectNode meta = transaction.putObject("meta");
    meta.put("fee", 5000);
    if (failed) {
      meta.putObject("err").put("InstructionError", "custom");
    } else {
      meta.putNull("err");
    }
    long moved = failed ? 0 : lamports;
    meta.putArray("preBalances").add(10_000_000L).add(2_000_000L).add(1L);
    meta.putArray("postBalances").add(10_000_000L - moved - 5000).add(2_000_000L + moved).add(1L);
    meta.putArray("preTokenBalances");
    meta.putArray("postTokenBalances");
    ArrayNode keys =
        transaction.putObject("transaction").putObject("message").putArray("accountKeys");
    // nodes answer with objects or with plain strings, depending on the encoding
    keys.addObject().put("pubkey", from);
    keys.add(to);
    keys.add(SolanaPublicKey.SYSTEM_PROGRAM.toBase58());
    return transaction;
  }

  @Test
  public void historyOfSolTransfers() {
    SolanaPublicKey sender = SolanaPublicKey.fromBase58(SENDER);
    SolanaPublicKey recipient = SolanaPublicKey.fromBase58(RECIPIENT);
    JsonNode transaction = solTransfer(SENDER, RECIPIENT, 3_000_000, false);

    WalletHistory.Entry sent = WalletHistory.parse("id", transaction, sender);
    assertEquals(-3_000_000, sent.sol);
    assertEquals(5000, sent.fee);
    assertEquals(0, sent.eurc);
    assertEquals(RECIPIENT, sent.counterparty);
    assertTrue(sent.isOutgoing());

    WalletHistory.Entry received = WalletHistory.parse("id", transaction, recipient);
    assertEquals(3_000_000, received.sol);
    assertEquals(0, received.fee);
    assertEquals(SENDER, received.counterparty);
    assertFalse(received.isOutgoing());

    // a failed transaction costs the fee only
    WalletHistory.Entry failed =
        WalletHistory.parse("id", solTransfer(SENDER, RECIPIENT, 3_000_000, true), sender);
    assertTrue(failed.failed);
    assertEquals(0, failed.sol);
    assertEquals(5000, failed.fee);
    assertFalse(failed.movedMoney());

    assertNull(WalletHistory.parse("id", MAPPER.nullNode(), sender));
  }

  /** A node knowing two transactions of the wallet and one of its EURC account. */
  private static class FakeRpc extends SolanaRpc {
    final List<String> calls = new ArrayList<>();
    int refusals;

    FakeRpc() {
      super("https://example.invalid");
    }

    @Override
    protected JsonNode call(String method, ArrayNode params) throws IOException {
      calls.add(method);
      String first = params.get(0).asText();
      if (method.equals("getSignaturesForAddress")) {
        ArrayNode result = MAPPER.createArrayNode();
        if (first.equals(SENDER)) {
          result.addObject().put("signature", "sol-new").put("slot", 30);
          result.addObject().put("signature", "sol-old").put("slot", 10);
        } else {
          result.addObject().put("signature", TRANSFER_ID).put("slot", 20);
          // a transaction mentioning both addresses is listed once
          result.addObject().put("signature", "sol-old").put("slot", 10);
        }
        return result;
      }
      if (refusals > 0) {
        refusals--;
        throw new IOException("HTTP 429: too many requests to the Solana node");
      }
      if (first.equals(TRANSFER_ID)) {
        return transfer();
      }
      return solTransfer(SENDER, RECIPIENT, first.equals("sol-new") ? 2_000_000 : 1_000_000, false);
    }

    int count(String method) {
      int count = 0;
      for (String call : calls) {
        if (call.equals(method)) {
          count++;
        }
      }
      return count;
    }
  }

  @Test
  public void loadHistory() throws Exception {
    SolanaPublicKey wallet = SolanaPublicKey.fromBase58(SENDER);
    File cache = new File(folder.getRoot(), "history/cache.json");
    FakeRpc rpc = new FakeRpc();
    int[] progress = {0, 0};
    List<WalletHistory.Entry> entries =
        WalletHistory.load(
            rpc,
            wallet,
            cache,
            (done, total) -> {
              progress[0] = done;
              progress[1] = total;
            });

    // the newest first, from the wallet and from its EURC account
    assertEquals(3, entries.size());
    assertEquals("sol-new", entries.get(0).id);
    assertEquals(-2_000_000, entries.get(0).sol);
    assertEquals(TRANSFER_ID, entries.get(1).id);
    assertEquals(-85_040_000L, entries.get(1).eurc);
    assertEquals("sol-old", entries.get(2).id);
    assertEquals(3, progress[0]);
    assertEquals(3, progress[1]);
    assertEquals(2, rpc.count("getSignaturesForAddress"));
    assertEquals(3, rpc.count("getTransaction"));

    // known transactions are not loaded again
    assertTrue(cache.isFile());
    FakeRpc second = new FakeRpc();
    List<WalletHistory.Entry> again = WalletHistory.load(second, wallet, cache, null);
    assertEquals(3, again.size());
    assertEquals(TRANSFER_ID, again.get(1).id);
    assertEquals(RECIPIENT, again.get(1).counterparty);
    assertEquals(-85_040_000L, again.get(1).eurc);
    assertEquals(0, second.count("getTransaction"));

    // a broken cache is ignored
    java.nio.file.Files.write(cache.toPath(), new byte[] {'{', '['});
    FakeRpc third = new FakeRpc();
    assertEquals(3, WalletHistory.load(third, wallet, cache, null).size());
    assertEquals(3, third.count("getTransaction"));
  }

  /** A node that does not answer, as the public node of Mainnet for addresses without history. */
  private static class SilentRpc extends FakeRpc {
    @Override
    protected JsonNode call(String method, ArrayNode params) throws IOException {
      calls.add(method);
      throw new java.net.SocketTimeoutException("timeout");
    }
  }

  @Test
  public void loadHistoryAsksNextNode() throws Exception {
    SolanaPublicKey wallet = SolanaPublicKey.fromBase58(SENDER);
    SilentRpc silent = new SilentRpc();
    FakeRpc answering = new FakeRpc();
    List<WalletHistory.Entry> entries =
        WalletHistory.load(java.util.Arrays.asList(silent, answering), wallet, null, null);
    assertEquals(3, entries.size());
    assertEquals(1, silent.calls.size());
    assertEquals(3, answering.count("getTransaction"));

    try {
      WalletHistory.load(
          java.util.Arrays.<SolanaRpc>asList(silent, new SilentRpc()), wallet, null, null);
      fail("without an answering node there is no history");
    } catch (java.net.SocketTimeoutException expected) {
      // fine
    }
  }

  /**
   * Loads the history of a wallet without transactions from the public nodes of Mainnet, which the
   * first node does not answer. Only runs if the environment variable {@code SOLANA_MAINNET_TEST}
   * is set to 1 as it needs the network.
   */
  @Test
  public void loadHistoryOfUnusedWalletFromMainnet() throws Exception {
    org.junit.Assume.assumeTrue("1".equals(System.getenv("SOLANA_MAINNET_TEST")));
    assertEquals(1, WalletStore.historyRpcs(WalletStore.Network.DEVNET, "").size());
    assertEquals(
        1, WalletStore.historyRpcs(WalletStore.Network.MAINNET, "https://x.invalid").size());
    List<SolanaRpc> nodes = WalletStore.historyRpcs(WalletStore.Network.MAINNET, null);
    assertEquals(2, nodes.size());

    long start = System.currentTimeMillis();
    List<WalletHistory.Entry> unused =
        WalletHistory.load(nodes, SolanaKeypair.generate().getPublicKey(), null, null);
    assertTrue(unused.isEmpty());
    assertTrue(System.currentTimeMillis() - start < 20_000);

    // a wallet with transactions
    List<WalletHistory.Entry> used =
        WalletHistory.load(nodes, SolanaPublicKey.fromBase58(RECIPIENT), null, null);
    assertFalse(used.isEmpty());
    assertTrue(used.get(0).time > 0);
  }

  @Test
  public void loadHistoryWaitsForBusyNode() throws Exception {
    FakeRpc rpc = new FakeRpc();
    rpc.refusals = 1;
    List<WalletHistory.Entry> entries =
        WalletHistory.load(rpc, SolanaPublicKey.fromBase58(SENDER), null, null);
    assertEquals(3, entries.size());
    assertEquals(4, rpc.count("getTransaction"));
  }
}
