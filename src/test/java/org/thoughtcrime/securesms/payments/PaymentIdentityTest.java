package org.thoughtcrime.securesms.payments;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;
import org.thoughtcrime.securesms.payments.PartnerStatus.KeyState;
import org.thoughtcrime.securesms.payments.PartnerStatus.Level;
import org.thoughtcrime.securesms.payments.PartnerStatus.WalletState;
import org.thoughtcrime.securesms.payments.solana.Base58;
import org.thoughtcrime.securesms.payments.solana.SolanaKeypair;
import org.thoughtcrime.securesms.payments.solana.SolanaPublicKey;

/** Tests the exchange of payment data specified in docs/payment-identity-exchange.md. */
public class PaymentIdentityTest {
  private static final String FINGERPRINT = "237F5A1AA1B543547C8934A03CDE45A1E0BE87FE";
  private static final String OTHER_FINGERPRINT = "864E8B951ECFC04AF2BB233E5E5CCCB4A4BF43D7";

  private static SolanaKeypair keypair(int seedByte) {
    byte[] seed = new byte[SolanaKeypair.SEED_LENGTH];
    java.util.Arrays.fill(seed, (byte) seedByte);
    return SolanaKeypair.fromSeed(seed);
  }

  // Wallet statement

  @Test
  public void signatureVerification() {
    SolanaKeypair wallet = keypair(1);
    byte[] message = {1, 2, 3};
    byte[] signature = wallet.sign(message);
    assertTrue(wallet.getPublicKey().verify(message, signature));
    assertFalse(wallet.getPublicKey().verify(new byte[] {1, 2, 4}, signature));
    assertFalse(keypair(2).getPublicKey().verify(message, signature));
    assertFalse(wallet.getPublicKey().verify(message, new byte[63]));
    assertFalse(wallet.getPublicKey().verify(message, null));
  }

  @Test
  public void walletBindingBindsWalletAndKey() {
    SolanaKeypair wallet = keypair(1);
    String signature = WalletBinding.sign(wallet, FINGERPRINT);
    assertTrue(WalletBinding.verify(FINGERPRINT, wallet.getPublicKey(), signature));
    // the fingerprint is not case-sensitive
    assertTrue(WalletBinding.verify(FINGERPRINT.toLowerCase(), wallet.getPublicKey(), signature));

    // not for another key, not for another wallet
    assertFalse(WalletBinding.verify(OTHER_FINGERPRINT, wallet.getPublicKey(), signature));
    assertFalse(WalletBinding.verify(FINGERPRINT, keypair(2).getPublicKey(), signature));
    // a foreign wallet cannot be claimed without its key
    assertFalse(
        WalletBinding.verify(
            FINGERPRINT, wallet.getPublicKey(), WalletBinding.sign(keypair(2), FINGERPRINT)));
    assertFalse(WalletBinding.verify(FINGERPRINT, wallet.getPublicKey(), null));
    assertFalse(WalletBinding.verify(FINGERPRINT, wallet.getPublicKey(), "0OIl"));
    assertFalse(WalletBinding.verify("not a fingerprint", wallet.getPublicKey(), signature));
  }

  @Test
  public void walletBindingIsNeverATransaction() {
    byte[] statement = WalletBinding.statement(FINGERPRINT, keypair(1).getPublicKey());
    // transactions start with the number of signatures or, for versioned ones, with 0x80
    assertEquals((byte) 0xFF, statement[0]);
    String text = new String(statement, 1, statement.length - 1);
    assertEquals(
        "deltachat-wallet-binding-v1\n" + FINGERPRINT + "\n" + keypair(1).getPublicKey().toBase58(),
        text);
  }

  // Messages

  @Test
  public void requestRoundTrip() {
    SolanaKeypair wallet = keypair(3);
    String id = PaymentInfoMessage.newId();
    assertEquals(16, id.length());
    assertNotEquals(id, PaymentInfoMessage.newId());

    PaymentInfoMessage request =
        PaymentInfoMessage.create(PaymentInfoMessage.Type.REQUEST, id, FINGERPRINT, true, wallet);
    String url = request.toUrl();
    assertTrue(url.startsWith("dcpay:request?v=1&id=" + id + "&key=" + FINGERPRINT + "&cert=1"));

    PaymentInfoMessage parsed =
        PaymentInfoMessage.findIn("🔐 Automatic message.\n" + url + "\n\n-- \nSent with my app");
    assertNotNull(parsed);
    assertEquals(PaymentInfoMessage.Type.REQUEST, parsed.type);
    assertEquals(id, parsed.id);
    assertEquals(FINGERPRINT, parsed.fingerprint);
    assertTrue(parsed.certified);
    assertEquals(wallet.getPublicKey(), parsed.wallet);
    assertEquals(url, parsed.toUrl());
  }

  @Test
  public void infoWithoutWallet() {
    PaymentInfoMessage info =
        PaymentInfoMessage.create(PaymentInfoMessage.Type.INFO, "", FINGERPRINT, false, null);
    assertEquals("dcpay:info?v=1&key=" + FINGERPRINT + "&cert=0", info.toUrl());
    PaymentInfoMessage parsed = PaymentInfoMessage.parse(info.toUrl());
    assertEquals(PaymentInfoMessage.Type.INFO, parsed.type);
    assertEquals("", parsed.id);
    assertFalse(parsed.certified);
    assertNull(parsed.wallet);
    assertNull(parsed.signature);

    PaymentInfoMessage answer =
        PaymentInfoMessage.create(
            PaymentInfoMessage.Type.INFO, "0123456789abcdef", FINGERPRINT, true, keypair(4));
    assertTrue(answer.toUrl().startsWith("dcpay:info?v=1&re=0123456789abcdef&key="));
    assertEquals("0123456789abcdef", PaymentInfoMessage.parse(answer.toUrl()).id);
  }

  private static void assertInvalid(String url) {
    try {
      PaymentInfoMessage.parse(url);
      fail("accepted " + url);
    } catch (IllegalArgumentException e) {
      // expected
    }
    assertNull(PaymentInfoMessage.findIn(url));
  }

  @Test
  public void invalidMessagesAreRejected() {
    SolanaKeypair wallet = keypair(5);
    String address = wallet.getPublicKey().toBase58();
    String signature = WalletBinding.sign(wallet, FINGERPRINT);
    String valid =
        "dcpay:info?v=1&key=" + FINGERPRINT + "&cert=1&wallet=" + address + "&sig=" + signature;
    assertNotNull(PaymentInfoMessage.parse(valid));

    assertInvalid(valid.replace("v=1", "v=2"));
    assertInvalid(valid.replace("dcpay:info", "dcpay:other"));
    assertInvalid("dcpay:request?v=1&key=" + FINGERPRINT + "&cert=1"); // no ID
    assertInvalid("dcpay:request?v=1&id=x&key=" + FINGERPRINT + "&cert=1");
    assertInvalid("dcpay:info?v=1&cert=1"); // no key
    assertInvalid("dcpay:info?v=1&key=ABCDEF&cert=1");

    // a wallet needs the proof that it belongs to the key
    assertInvalid("dcpay:info?v=1&key=" + FINGERPRINT + "&cert=1&wallet=" + address);
    assertInvalid(valid.replace(FINGERPRINT, OTHER_FINGERPRINT));
    assertInvalid(valid.replace(address, keypair(6).getPublicKey().toBase58()));
    assertInvalid(
        "dcpay:info?v=1&key="
            + FINGERPRINT
            + "&wallet="
            + address
            + "&sig="
            + WalletBinding.sign(keypair(6), FINGERPRINT));
    // an address that is not a key, e.g. of a token account, cannot be a wallet
    SolanaPublicKey tokenAccount =
        SolanaPublicKey.associatedTokenAddress(wallet.getPublicKey(), Eurc.MINT);
    assertFalse(tokenAccount.isOnCurve());
    assertInvalid(valid.replace(address, tokenAccount.toBase58()));
    assertInvalid(valid.replace(signature, Base58.encode(new byte[64])));

    // the claim to be certified is carried, but never decides anything
    assertFalse(PaymentInfoMessage.parse(valid.replace("cert=1", "cert=0")).certified);
    // unknown parameters of later versions are ignored
    assertNotNull(PaymentInfoMessage.parse(valid + "&future=1"));
  }

  @Test
  public void messagesAreNotMistakenForPaymentRequests() {
    PaymentInfoMessage info =
        PaymentInfoMessage.create(PaymentInfoMessage.Type.INFO, "", FINGERPRINT, true, keypair(7));
    assertNull(PaymentRequestLink.findIn(info.toUrl()));
    PaymentRequestLink link = new PaymentRequestLink(keypair(7).getPublicKey(), 100, "x");
    assertNull(PaymentInfoMessage.findIn(link.toUrl()));
  }

  // Table of all combinations, section 3.1 of the specification

  private static final SolanaPublicKey KEY_WALLET = keypair(10).getPublicKey();
  private static final SolanaPublicKey OWN_WALLET = keypair(11).getPublicKey();
  private static final SolanaPublicKey OTHER_WALLET = keypair(12).getPublicKey();

  private static void assertRow(
      PartnerStatus status,
      int row,
      KeyState keyState,
      WalletState walletState,
      Level level,
      boolean ownerSure,
      boolean needsExchange) {
    assertEquals("row", row, status.row());
    assertEquals(keyState, status.keyState);
    assertEquals(walletState, status.walletState);
    assertEquals(level, status.level());
    assertEquals("owner sure", ownerSure, status.isOwnerSure());
    assertEquals("needs exchange", needsExchange, status.needsExchange());
  }

  @Test
  public void row1NoKeyNoWallet() {
    PartnerStatus status = PartnerStatus.evaluate(false, false, null, null, false, null);
    assertRow(status, 1, KeyState.NONE, WalletState.NONE, Level.BLOCKED, false, false);
    assertNull(status.target);
    // a certified key for the address of an address-contact does not identify the sender,
    // and nothing can be proven without a key
    status = PartnerStatus.evaluate(false, true, KEY_WALLET, null, true, null);
    assertRow(status, 1, KeyState.NONE, WalletState.NONE, Level.BLOCKED, false, false);
  }

  @Test
  public void row2NoKeyUnconfirmedWallet() {
    PartnerStatus status = PartnerStatus.evaluate(false, false, null, null, false, OTHER_WALLET);
    assertRow(status, 2, KeyState.NONE, WalletState.UNCONFIRMED, Level.BLOCKED, false, false);
    status = PartnerStatus.evaluate(false, false, KEY_WALLET, OWN_WALLET, true, OWN_WALLET);
    assertRow(status, 2, KeyState.NONE, WalletState.UNCONFIRMED, Level.BLOCKED, false, false);
  }

  @Test
  public void row3KeyNoWallet() {
    // e.g. an RSA key: there is no wallet belonging to the key
    PartnerStatus status = PartnerStatus.evaluate(true, false, null, null, false, null);
    assertRow(status, 3, KeyState.PRESENT, WalletState.NONE, Level.BLOCKED, false, true);
  }

  @Test
  public void row4KeyWalletOfKey() {
    // fallback: no wallet told, the one of the Ed25519 key is used
    PartnerStatus status = PartnerStatus.evaluate(true, false, KEY_WALLET, null, false, null);
    assertRow(status, 4, KeyState.PRESENT, WalletState.OPENPGP_KEY, Level.WARNING, true, true);
    assertEquals(KEY_WALLET, status.target);
    assertFalse(status.announced);
    // the contact uses the wallet of the key
    status = PartnerStatus.evaluate(true, false, KEY_WALLET, KEY_WALLET, true, null);
    assertRow(status, 4, KeyState.PRESENT, WalletState.OPENPGP_KEY, Level.WARNING, true, true);
    assertTrue(status.announced);
  }

  @Test
  public void row5KeyConfirmedWallet() {
    PartnerStatus status = PartnerStatus.evaluate(true, false, KEY_WALLET, OWN_WALLET, true, null);
    assertRow(status, 5, KeyState.PRESENT, WalletState.CONFIRMED, Level.WARNING, true, true);
    assertEquals(OWN_WALLET, status.target);
  }

  @Test
  public void row6KeyUnconfirmedWallet() {
    PartnerStatus status = PartnerStatus.evaluate(true, false, KEY_WALLET, OWN_WALLET, false, null);
    assertRow(status, 6, KeyState.PRESENT, WalletState.UNCONFIRMED, Level.WARNING, false, true);
  }

  @Test
  public void row7CertifiedNoWallet() {
    PartnerStatus status = PartnerStatus.evaluate(true, true, null, null, false, null);
    assertRow(status, 7, KeyState.CERTIFIED, WalletState.NONE, Level.BLOCKED, false, true);
  }

  @Test
  public void row8CertifiedWalletOfKey() {
    // fallback: the money has to be claimed with the key, the contact is asked for a wallet
    PartnerStatus status = PartnerStatus.evaluate(true, true, KEY_WALLET, null, false, null);
    assertRow(status, 8, KeyState.CERTIFIED, WalletState.OPENPGP_KEY, Level.HINT, true, true);
    assertFalse(status.isOptimal());
    // the contact told to use the wallet of the key
    status = PartnerStatus.evaluate(true, true, KEY_WALLET, KEY_WALLET, true, null);
    assertRow(status, 8, KeyState.CERTIFIED, WalletState.OPENPGP_KEY, Level.OK, true, false);
    assertTrue(status.isOptimal());
    // a payment request to the wallet of the key
    status = PartnerStatus.evaluate(true, true, KEY_WALLET, OWN_WALLET, true, KEY_WALLET);
    assertRow(status, 8, KeyState.CERTIFIED, WalletState.OPENPGP_KEY, Level.OK, true, false);
  }

  @Test
  public void row9CertifiedConfirmedWallet() {
    PartnerStatus status = PartnerStatus.evaluate(true, true, KEY_WALLET, OWN_WALLET, true, null);
    assertRow(status, 9, KeyState.CERTIFIED, WalletState.CONFIRMED, Level.OK, true, false);
    assertTrue(status.isOptimal());
    assertEquals(OWN_WALLET, status.target);
    // a payment request to the confirmed wallet
    status = PartnerStatus.evaluate(true, true, KEY_WALLET, OWN_WALLET, true, OWN_WALLET);
    assertRow(status, 9, KeyState.CERTIFIED, WalletState.CONFIRMED, Level.OK, true, false);
  }

  @Test
  public void row10CertifiedUnconfirmedWallet() {
    // a wallet that was only mentioned in a payment link
    PartnerStatus status = PartnerStatus.evaluate(true, true, null, OWN_WALLET, false, null);
    assertRow(status, 10, KeyState.CERTIFIED, WalletState.UNCONFIRMED, Level.WARNING, false, true);
    // a payment request to another wallet than the confirmed one
    status = PartnerStatus.evaluate(true, true, KEY_WALLET, OWN_WALLET, true, OTHER_WALLET);
    assertRow(status, 10, KeyState.CERTIFIED, WalletState.UNCONFIRMED, Level.WARNING, false, true);
    assertEquals(OTHER_WALLET, status.target);
  }

  /** Every input leads to one of the ten rows, and the derived columns are consistent. */
  @Test
  public void allCombinationsAreCovered() {
    SolanaPublicKey[] wallets = {null, KEY_WALLET, OWN_WALLET, OTHER_WALLET};
    boolean[] rows = new boolean[11];
    for (int bits = 0; bits < 8; bits++) {
      boolean keyContact = (bits & 1) != 0;
      boolean certified = (bits & 2) != 0;
      boolean confirmed = (bits & 4) != 0;
      for (SolanaPublicKey keyWallet : new SolanaPublicKey[] {null, KEY_WALLET}) {
        for (SolanaPublicKey stored : wallets) {
          for (SolanaPublicKey target : wallets) {
            PartnerStatus status =
                PartnerStatus.evaluate(keyContact, certified, keyWallet, stored, confirmed, target);
            int row = status.row();
            assertTrue(row >= 1 && row <= 10);
            rows[row] = true;

            boolean hasWallet = status.walletState != WalletState.NONE;
            assertEquals(hasWallet, status.target != null);
            // certified implies a key; a sure owner implies a key and a wallet
            assertEquals(keyContact && certified, status.keyState == KeyState.CERTIFIED);
            if (status.isOwnerSure()) {
              assertTrue(keyContact && hasWallet);
            }
            // owner unsure and owner sure exclude each other, one holds if there is a wallet
            assertEquals(
                hasWallet && !status.isOwnerSure(), status.walletState == WalletState.UNCONFIRMED);
            // money never moves without a wallet or to an unsigned sender
            if (!hasWallet || !keyContact) {
              assertEquals(Level.BLOCKED, status.level());
            }
            // no warning is skipped for a contact that is not identified
            if (status.level() == Level.OK || status.level() == Level.HINT) {
              assertEquals(KeyState.CERTIFIED, status.keyState);
              assertTrue(status.isOwnerSure());
            }
            if (status.isOptimal()) {
              assertEquals(Level.OK, status.level());
            }
          }
        }
      }
    }
    for (int row = 1; row <= 10; row++) {
      assertTrue("row " + row + " is reachable", rows[row]);
    }
  }
}
