package org.thoughtcrime.securesms.payments;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.Locale;
import org.junit.Test;
import org.thoughtcrime.securesms.payments.solana.Base58;
import org.thoughtcrime.securesms.payments.solana.Base64;
import org.thoughtcrime.securesms.payments.solana.SolanaKeypair;
import org.thoughtcrime.securesms.payments.solana.SolanaPublicKey;
import org.thoughtcrime.securesms.payments.solana.SolanaTransaction;

public class PaymentsTest {
  private static byte[] hex(String hex) {
    byte[] bytes = new byte[hex.length() / 2];
    for (int i = 0; i < bytes.length; i++) {
      bytes[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
    }
    return bytes;
  }

  @Test
  public void base58() {
    assertArrayEquals(new byte[32], SolanaPublicKey.SYSTEM_PROGRAM.toBytes());
    assertEquals("11111111111111111111111111111111", Base58.encode(new byte[32]));
    assertEquals("StV1DL6CwTryKyV", Base58.encode("hello world".getBytes(StandardCharsets.UTF_8)));
    assertArrayEquals(
        "hello world".getBytes(StandardCharsets.UTF_8), Base58.decode("StV1DL6CwTryKyV"));
    assertArrayEquals(new byte[] {0, 0, 1}, Base58.decode("112"));
    String mint = "HzwqbKZw8HxMN6bF2yFZNrht3c2iXXzpKcFu7uBEDKtr";
    assertEquals(mint, SolanaPublicKey.fromBase58(mint).toBase58());
    try {
      Base58.decode("0OIl");
      fail();
    } catch (IllegalArgumentException expected) {
      // ok
    }
  }

  @Test
  public void base64() {
    byte[] data = {0, 1, 2, (byte) 0xfb, (byte) 0xff};
    assertEquals("AAEC+/8=", Base64.encode(data));
    assertArrayEquals(data, Base64.decode("AAEC+/8="));
    assertArrayEquals(data, Base64.decode("AAEC-_8"));
    assertArrayEquals(data, Base64.decode("AAEC\n+/8=\n"));
  }

  /** Test vector 1 of RFC 8032, section 7.1. */
  @Test
  public void ed25519() {
    SolanaKeypair keypair =
        SolanaKeypair.fromSeed(
            hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"));
    assertArrayEquals(
        hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"),
        keypair.getPublicKey().toBytes());
    assertArrayEquals(
        hex(
            "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155"
                + "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b"),
        keypair.sign(new byte[0]));

    SolanaKeypair copy = SolanaKeypair.fromSecretKeyBase58(keypair.toSecretKeyBase58());
    assertEquals(keypair.getPublicKey(), copy.getPublicKey());
    assertEquals(64, Base58.decode(keypair.toSecretKeyBase58()).length);
    assertEquals(
        keypair.getPublicKey(),
        SolanaKeypair.fromSecretKeyBase58(Base58.encode(keypair.getSeed())).getPublicKey());
    assertTrue(keypair.getPublicKey().isOnCurve());
  }

  /**
   * Token accounts as they exist on the network for the owners (checked with getAccountInfo on
   * Devnet), see also {@link SolanaNetworkTest}.
   */
  @Test
  public void associatedTokenAddress() {
    for (String[] vector : SolanaNetworkTest.KNOWN_TOKEN_ACCOUNTS) {
      SolanaPublicKey address =
          SolanaPublicKey.associatedTokenAddress(SolanaPublicKey.fromBase58(vector[0]), Eurc.MINT);
      assertEquals(vector[1], address.toBase58());
      assertFalse(address.isOnCurve());
    }
  }

  @Test
  public void compactLengthAndTransactionLayout() {
    SolanaKeypair payer = SolanaKeypair.fromSeed(new byte[32]);
    SolanaKeypair sender = SolanaKeypair.fromSeed(hex(repeat("01", 32)));
    SolanaPublicKey recipient = SolanaKeypair.fromSeed(hex(repeat("02", 32))).getPublicKey();
    byte[] blockhash = hex(repeat("ab", 32));

    SolanaTransaction tx =
        EurcTransfer.build(
            payer.getPublicKey(), sender.getPublicKey(), recipient, 1_500_000, blockhash);
    // fee payer first, then the owner of the tokens
    assertEquals(2, tx.getSigners().size());
    assertEquals(payer.getPublicKey(), tx.getSigners().get(0));
    assertEquals(sender.getPublicKey(), tx.getSigners().get(1));

    byte[] message = tx.getMessage();
    // header: 2 signers, 1 of them readonly (the sender), 5 readonly non-signers
    // (recipient, mint, system program, token program, associated token program)
    assertEquals(2, message[0]);
    assertEquals(1, message[1]);
    assertEquals(5, message[2]);
    // 9 accounts: payer, sender, 2 token accounts, and the 5 readonly ones
    assertEquals(9, message[3]);
    assertArrayEquals(payer.getPublicKey().toBytes(), java.util.Arrays.copyOfRange(message, 4, 36));
    assertArrayEquals(blockhash, java.util.Arrays.copyOfRange(message, 4 + 9 * 32, 4 + 10 * 32));
    assertEquals(2, message[4 + 10 * 32]); // instructions
    // the transfer instruction ends the message: 10 bytes of data
    byte[] data = java.util.Arrays.copyOfRange(message, message.length - 10, message.length);
    assertArrayEquals(hex("0c60e316000000000006"), data);

    assertFalse(tx.isFullySigned());
    tx.sign(payer);
    tx.sign(sender);
    assertTrue(tx.isFullySigned());
    byte[] raw = tx.serialize(false);
    assertEquals(1 + 2 * 64 + message.length, raw.length);
    assertEquals(2, raw[0]);
    assertEquals(Base58.encode(java.util.Arrays.copyOfRange(raw, 1, 65)), tx.getId());

    // sender pays the fee: one signature
    SolanaTransaction own =
        EurcTransfer.build(sender.getPublicKey(), sender.getPublicKey(), recipient, 1, blockhash);
    assertEquals(Collections.singletonList(sender.getPublicKey()), own.getSigners());
    assertEquals(1, own.getMessage()[0]);
    assertEquals(0, own.getMessage()[1]);
    try {
      own.sign(payer);
      fail();
    } catch (IllegalArgumentException expected) {
      // ok
    }

    try {
      EurcTransfer.build(
          sender.getPublicKey(), sender.getPublicKey(), sender.getPublicKey(), 1, blockhash);
      fail();
    } catch (IllegalArgumentException expected) {
      // ok
    }
    try {
      // token accounts and programs are not wallets
      EurcTransfer.build(
          sender.getPublicKey(),
          sender.getPublicKey(),
          SolanaPublicKey.associatedTokenAddress(recipient, Eurc.MINT),
          1,
          blockhash);
      fail();
    } catch (IllegalArgumentException expected) {
      // ok
    }
  }

  private static String repeat(String s, int times) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < times; i++) {
      sb.append(s);
    }
    return sb.toString();
  }

  @Test
  public void eurcAmounts() {
    assertEquals(12_500_000, Eurc.parse("12,50"));
    assertEquals(12_500_000, Eurc.parse(" 12.5 "));
    assertEquals(1, Eurc.parse("0.000001"));
    assertEquals(500_000, Eurc.parse(".5"));
    assertEquals(3_000_000, Eurc.parse("3"));
    assertEquals(3_000_000, Eurc.parse("3."));
    for (String bad :
        new String[] {
          "", "0", "0,00", "-1", "1e3", "1.0000001", "1,000.50", "abc", "1 2", null, "9999999999999"
        }) {
      try {
        Eurc.parse(bad);
        fail(String.valueOf(bad));
      } catch (IllegalArgumentException expected) {
        // ok
      }
    }
    assertEquals("12.5", Eurc.toPlainString(12_500_000));
    assertEquals("100", Eurc.toPlainString(100_000_000));
    assertEquals("0.000001", Eurc.toPlainString(1));
    assertEquals("12,50 EURC", Eurc.format(12_500_000, Locale.GERMANY));
    assertEquals("1,234.567891 EURC", Eurc.format(1_234_567_891L, Locale.US));
  }

  @Test
  public void paymentRequestLink() {
    SolanaPublicKey wallet = SolanaKeypair.fromSeed(new byte[32]).getPublicKey();
    PaymentRequestLink link = new PaymentRequestLink(wallet, 12_500_000, "Pizza & Getränke");
    String url = link.toUrl();
    assertEquals(
        "solana:"
            + wallet.toBase58()
            + "?spl-token=HzwqbKZw8HxMN6bF2yFZNrht3c2iXXzpKcFu7uBEDKtr&amount=12.5"
            + "&message=Pizza%20%26%20Getr%C3%A4nke",
        url);

    PaymentRequestLink parsed = PaymentRequestLink.findIn("Bitte zahle:\n" + url + "\nDanke!");
    assertNotNull(parsed);
    assertEquals(wallet, parsed.recipient);
    assertEquals(12_500_000, parsed.amount);
    assertEquals("Pizza & Getränke", parsed.message);

    PaymentRequestLink addressOnly =
        PaymentRequestLink.parse(new PaymentRequestLink(wallet, 0, null).toUrl());
    assertEquals(0, addressOnly.amount);
    assertEquals("", addressOnly.message);

    // SOL or other tokens must not be mistaken for EURC
    assertNull(PaymentRequestLink.findIn("solana:" + wallet.toBase58() + "?amount=5"));
    assertNull(
        PaymentRequestLink.findIn(
            "solana:"
                + wallet.toBase58()
                + "?amount=5&spl-token=EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v"));
    // not a wallet
    assertNull(
        PaymentRequestLink.findIn(
            "solana:"
                + SolanaPublicKey.associatedTokenAddress(wallet, Eurc.MINT).toBase58()
                + "?amount=5&spl-token=HzwqbKZw8HxMN6bF2yFZNrht3c2iXXzpKcFu7uBEDKtr"));
    assertNull(PaymentRequestLink.findIn("no link, see https://example.org/solana:abc"));
    assertNull(PaymentRequestLink.findIn(null));
  }

  /** The Ed25519 primary key of an OpenPGP key is the key pair of a Solana wallet. */
  @Test
  public void walletFromOpenPgpKey() throws Exception {
    File dir = new File("jni/deltachat-core-rust/test-data/key");
    for (String name : new String[] {"carol-certified", "alice"}) {
      File secretFile = new File(dir, name + "-secret.asc");
      assertTrue(secretFile.getAbsolutePath(), secretFile.exists());
      String armored = new String(Files.readAllBytes(secretFile.toPath()), StandardCharsets.UTF_8);
      byte[] secretKey = OpenPgpEd25519.dearmor(armored);
      byte[] seed = OpenPgpEd25519.secretSeed(secretKey);
      byte[] publicKey = OpenPgpEd25519.publicKey(secretKey);
      assertEquals(32, publicKey.length);
      assertArrayEquals(publicKey, SolanaKeypair.fromSeed(seed).getPublicKey().toBytes());

      File publicFile = new File(dir, name + "-public.asc");
      if (publicFile.exists()) {
        String armoredPublic =
            new String(Files.readAllBytes(publicFile.toPath()), StandardCharsets.UTF_8);
        byte[] binaryPublic = OpenPgpEd25519.dearmor(armoredPublic);
        assertArrayEquals(publicKey, OpenPgpEd25519.publicKey(binaryPublic));
        try {
          OpenPgpEd25519.secretSeed(binaryPublic);
          fail();
        } catch (OpenPgpEd25519.UnsupportedKeyException expected) {
          // ok
        }
      }
    }

    // RSA keys cannot be wallets
    String rsa =
        new String(
            Files.readAllBytes(
                new File("jni/deltachat-core-rust/assets/trusted-certifiers/governikus.asc")
                    .toPath()),
            StandardCharsets.UTF_8);
    try {
      OpenPgpEd25519.publicKey(OpenPgpEd25519.dearmor(rsa));
      fail();
    } catch (OpenPgpEd25519.UnsupportedKeyException expected) {
      // ok
    }
    try {
      OpenPgpEd25519.publicKey(new byte[] {(byte) 0xc6, 40, 4, 0});
      fail();
    } catch (OpenPgpEd25519.UnsupportedKeyException expected) {
      // ok
    }
  }

  @Test
  public void solAmountsUseTheLocale() {
    assertEquals("4,999230525 SOL", PaymentFlows.formatSol(4999230525L, java.util.Locale.GERMANY));
    assertEquals("4.999230525 SOL", PaymentFlows.formatSol(4999230525L, java.util.Locale.US));
    assertEquals("0 SOL", PaymentFlows.formatSol(0, java.util.Locale.GERMANY));
    assertEquals("1.234,5 SOL", PaymentFlows.formatSol(1234500000000L, java.util.Locale.GERMANY));
    assertEquals("0,00001 SOL", PaymentFlows.formatSol(10000, java.util.Locale.GERMANY));
  }

  /** Test vectors of BIP39 and SLIP-0010, and the formats other wallets export. */
  @Test
  public void importsExistingWallets() {
    String phrase =
        "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon"
            + " about";
    assertArrayEquals(
        hex(
            "c55257c360c07c72029aebc1b53c05ed0362ada38ead3e3e9efa3708e53495531f09a6987599d18264c1e1"
                + "c92f2cf141630c7a3c4ab7c81b2f001698e7463b04"),
        WalletImport.bip39Seed(phrase, "TREZOR"));

    byte[] seed = hex("000102030405060708090a0b0c0d0e0f");
    assertArrayEquals(
        hex("2b4be7f19ee27bbf30c667b642d5f4aa69fd169872f8fc3059c08ebae2eb19e7"),
        WalletImport.derive(seed, new int[] {}).getSeed());
    assertArrayEquals(
        hex("68e0fe46dfb67e368c75379acec591dad19df3cde26e63b93a8e704f1dade7a3"),
        WalletImport.derive(seed, new int[] {0}).getSeed());
    assertArrayEquals(
        hex("8c8a13df77a28f3445213a0f432fde644acaa215fc72dcdf300d5efaa85d350c"),
        WalletImport.derive(seed, new int[] {0}).getPublicKey().toBytes());

    java.util.List<WalletImport.Candidate> fromPhrase = WalletImport.parse("  " + phrase + "\n");
    assertEquals(6, fromPhrase.size());
    assertEquals("m/44'/501'/0'/0'", fromPhrase.get(0).derivation);
    assertEquals(
        "HAgk14JpMQLgt6rVgv7cBQFJWFto5Dqxi472uT3DKpqk",
        fromPhrase.get(0).keypair.getPublicKey().toBase58());

    SolanaKeypair keypair = SolanaKeypair.generate();
    String address = keypair.getPublicKey().toBase58();
    assertEquals(
        address,
        WalletImport.parse(keypair.toSecretKeyBase58()).get(0).keypair.getPublicKey().toBase58());
    StringBuilder json = new StringBuilder("[");
    for (byte b : Base58.decode(keypair.toSecretKeyBase58())) {
      json.append(json.length() > 1 ? ", " : "").append(b & 0xff);
    }
    json.append("]");
    assertEquals(
        address, WalletImport.parse(json.toString()).get(0).keypair.getPublicKey().toBase58());

    for (String invalid : new String[] {"", "abc", "[1,2,3]", "one two three", address}) {
      try {
        WalletImport.parse(invalid);
        fail("accepted: " + invalid);
      } catch (IllegalArgumentException expected) {
        // fine
      }
    }
  }

  @Test
  public void importsWalletsFromQrCodes() {
    assertEquals("abc def", WalletImport.textOfQr("dcwallet:1?s=abc%20def"));
    assertEquals("abc def", WalletImport.textOfQr(" DCWALLET:1?s=abc%20def&x=1\n"));
    assertEquals("a+b", WalletImport.textOfQr("dcwallet:1?s=a+b"));
    assertEquals("plain text", WalletImport.textOfQr(" plain text "));
    SolanaKeypair keypair = SolanaKeypair.generate();
    assertEquals(
        keypair.getPublicKey().toBase58(),
        WalletImport.parse(WalletImport.textOfQr("dcwallet:1?s=" + keypair.toSecretKeyBase58()))
            .get(0)
            .keypair
            .getPublicKey()
            .toBase58());
    for (String invalid : new String[] {"dcwallet:2?s=abc", "dcwallet:1?s=%zz", "dcwallet:"}) {
      try {
        WalletImport.textOfQr(invalid);
        fail("accepted: " + invalid);
      } catch (IllegalArgumentException expected) {
        // fine
      }
    }
  }

  /** The first payment to a wallet sets it up: token account and SOL to exist and pay fees. */
  @Test
  public void costsOfTransfers() {
    long walletRent = 650_240;
    long tokenRent = 1_488_440;
    long starter = walletRent + EurcTransfer.STARTER_FEES;

    // a new wallet: token account and starting balance
    EurcTransfer.Costs first = EurcTransfer.costs(walletRent, tokenRent, false, 0, 10_000_000);
    assertEquals(tokenRent, first.tokenAccountRent);
    assertEquals(starter, first.starterSol);
    assertTrue(first.starterSol >= walletRent);
    assertEquals(EurcTransfer.FEE_PER_SIGNATURE + tokenRent + starter, first.total());
    assertEquals(first.total() + walletRent, first.required());
    assertTrue(first.isSetup());
    assertTrue(first.isAffordable());

    // the wallet got EURC from someone not sending SOL along: it cannot pay fees
    EurcTransfer.Costs stuck = EurcTransfer.costs(walletRent, tokenRent, true, 0, 10_000_000);
    assertEquals(0, stuck.tokenAccountRent);
    assertEquals(starter, stuck.starterSol);

    // a wallet with some SOL getting its first EURC is topped up
    EurcTransfer.Costs topUp =
        EurcTransfer.costs(walletRent, tokenRent, false, walletRent, 10_000_000);
    assertEquals(EurcTransfer.STARTER_FEES, topUp.starterSol);
    assertEquals(0, EurcTransfer.costs(walletRent, tokenRent, false, starter, 1).starterSol);

    // a wallet in use only costs the fee, also if it spent its SOL down to a rest
    EurcTransfer.Costs later = EurcTransfer.costs(walletRent, tokenRent, true, walletRent, 700_000);
    assertEquals(0, later.starterSol);
    assertEquals(EurcTransfer.FEE_PER_SIGNATURE, later.total());
    assertFalse(later.isSetup());
    assertTrue(later.isAffordable());

    // the sender has to keep the minimum balance
    assertFalse(
        EurcTransfer.costs(walletRent, tokenRent, true, walletRent, 650_000).isAffordable());
    assertFalse(
        first.total() > 2_300_000
            && EurcTransfer.costs(walletRent, tokenRent, false, 0, 2_300_000).isAffordable());
  }

  @Test
  public void transferWithStarterSol() {
    SolanaKeypair sender = SolanaKeypair.fromSeed(hex(repeat("01", 32)));
    SolanaPublicKey recipient = SolanaKeypair.fromSeed(hex(repeat("02", 32))).getPublicKey();
    byte[] blockhash = hex(repeat("ab", 32));

    try {
      SolanaTransaction.transferLamports(sender.getPublicKey(), recipient, 0);
      fail();
    } catch (IllegalArgumentException expected) {
      // ok
    }

    SolanaTransaction tx =
        EurcTransfer.build(
            sender.getPublicKey(), sender.getPublicKey(), recipient, 5_000_000, 750_240, blockhash);
    byte[] message = tx.getMessage();
    // 1 signer; the recipient gets SOL and is writable now: 4 readonly accounts
    // (mint, system program, token program, associated token program)
    assertEquals(1, message[0]);
    assertEquals(0, message[1]);
    assertEquals(4, message[2]);
    assertEquals(8, message[3]);
    assertEquals(3, message[4 + 9 * 32]); // instructions
    // the data of the transfer of SOL: instruction 2, then the amount
    StringBuilder messageHex = new StringBuilder();
    for (byte b : message) {
      messageHex.append(String.format("%02x", b));
    }
    assertTrue(messageHex.toString().contains("0c02000000a0720b0000000000"));
    // without SOL, the transaction is the same as before
    assertArrayEquals(
        EurcTransfer.build(sender.getPublicKey(), sender.getPublicKey(), recipient, 1, blockhash)
            .getMessage(),
        EurcTransfer.build(sender.getPublicKey(), sender.getPublicKey(), recipient, 1, 0, blockhash)
            .getMessage());
  }

  @Test
  public void mainnetIsTheDefaultNetwork() {
    assertEquals(WalletStore.Network.MAINNET, WalletStore.networkOf(null));
    assertEquals(WalletStore.Network.MAINNET, WalletStore.networkOf(""));
    assertEquals(WalletStore.Network.MAINNET, WalletStore.networkOf("mainnet"));
    assertEquals(WalletStore.Network.DEVNET, WalletStore.networkOf("devnet"));
  }
}
