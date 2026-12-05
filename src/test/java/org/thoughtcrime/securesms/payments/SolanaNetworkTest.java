package org.thoughtcrime.securesms.payments;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Assume;
import org.junit.Test;
import org.thoughtcrime.securesms.payments.solana.SolanaKeypair;
import org.thoughtcrime.securesms.payments.solana.SolanaPublicKey;
import org.thoughtcrime.securesms.payments.solana.SolanaRpc;
import org.thoughtcrime.securesms.payments.solana.SolanaTransaction;

/**
 * Checks the payment code against Solana Devnet without spending anything: transactions are only
 * simulated by the node, which does not need signatures. Runs only if the environment variable
 * {@code SOLANA_DEVNET_TEST} is set to 1 as it needs the network.
 */
public class SolanaNetworkTest {
  /** Owners that hold EURC on Devnet with their token accounts; {owner, token account}. */
  static final String[][] KNOWN_TOKEN_ACCOUNTS = {
    {
      "H3sjyipQtXAJkvWNkXhDgped7k323kAba8QMwCLcV79w", "92N8pJdw1ZZUjo3FALH6QcnUB421DdF5urnL6idAgwFA"
    },
    {
      "H4ZxTWkjjgCvuJEcAEv48wJipsE62GJ4WwTBsxiXDj9o", "6Cz2HjmKDzonJhZVdkskS22pwNk6FHEbvMNk3mERbe8U"
    },
    {
      "HnPeX7jjDpue52TYrgeMDd3zmFSctUvnnVwRivMkonHi", "CMesmfroot9qd1AHJ6sghEt1kJ24Mri38ofFNxcxy3xn"
    },
  };

  private static SolanaRpc rpc() {
    Assume.assumeTrue("1".equals(System.getenv("SOLANA_DEVNET_TEST")));
    return new SolanaRpc("https://api.devnet.solana.com");
  }

  @Test
  public void balancesAndSimulatedTransfer() throws Exception {
    SolanaRpc rpc = rpc();
    assertTrue(KNOWN_TOKEN_ACCOUNTS.length > 0);

    SolanaPublicKey holder = null;
    long balance = 0;
    for (String[] vector : KNOWN_TOKEN_ACCOUNTS) {
      SolanaPublicKey owner = SolanaPublicKey.fromBase58(vector[0]);
      assertTrue(rpc.accountExists(SolanaPublicKey.fromBase58(vector[1])));
      long eurc = rpc.getTokenBalance(owner, Eurc.MINT);
      long lamports = rpc.getBalance(owner);
      System.out.println(owner + ": " + eurc + " units EURC, " + lamports + " lamports");
      if (holder == null && eurc > 1 && lamports > 10_000_000) {
        holder = owner;
        balance = eurc;
      }
    }
    assertNotNull("no known holder has EURC and SOL any longer", holder);

    // a new wallet has nothing and no token account
    SolanaPublicKey nobody = SolanaKeypair.generate().getPublicKey();
    assertEquals(0, rpc.getBalance(nobody));
    assertEquals(0, rpc.getTokenBalance(nobody, Eurc.MINT));
    assertFalse(rpc.accountExists(SolanaPublicKey.associatedTokenAddress(nobody, Eurc.MINT)));
    assertTrue(rpc.getMinimumBalanceForRentExemption(EurcTransfer.TOKEN_ACCOUNT_SIZE) > 0);

    byte[] blockhash = rpc.getLatestBlockhash();
    assertEquals(32, blockhash.length);

    // transfer to a wallet without token account: the account is created
    SolanaTransaction tx = EurcTransfer.build(holder, holder, nobody, 1, blockhash);
    assertNull(rpc.simulateTransaction(tx));

    // transfer between existing token accounts
    if (KNOWN_TOKEN_ACCOUNTS.length > 1) {
      SolanaPublicKey other = SolanaPublicKey.fromBase58(KNOWN_TOKEN_ACCOUNTS[1][0]);
      if (other.equals(holder)) {
        other = SolanaPublicKey.fromBase58(KNOWN_TOKEN_ACCOUNTS[0][0]);
      }
      assertNull(rpc.simulateTransaction(EurcTransfer.build(holder, holder, other, 1, blockhash)));
    }

    // the first payment sends SOL along so that the wallet exists and can pay fees
    EurcTransfer.Costs costs = EurcTransfer.getCosts(rpc, holder, nobody);
    assertTrue(costs.tokenAccountRent > 0);
    assertTrue(costs.starterSol >= rpc.getMinimumBalanceForRentExemption(0));
    assertTrue(costs.isAffordable());
    assertNull(
        rpc.simulateTransaction(
            EurcTransfer.build(holder, holder, nobody, 1, costs.starterSol, blockhash)));
    // less than the minimum balance of a wallet is rejected by the network
    assertNotNull(
        rpc.simulateTransaction(EurcTransfer.build(holder, holder, nobody, 1, 1000, blockhash)));

    // more than the balance: rejected by the token program
    String error =
        rpc.simulateTransaction(EurcTransfer.build(holder, holder, nobody, balance + 1, blockhash));
    assertNotNull(error);
    assertTrue(error, error.contains("insufficient funds"));

    // a fee payer without SOL cannot pay
    assertNotNull(
        rpc.simulateTransaction(EurcTransfer.build(nobody, holder, nobody, 1, blockhash)));

    assertEquals(
        SolanaRpc.Status.UNKNOWN,
        rpc.getTransactionStatus(
            "5VERv8NMvzbJMEkV8xnrLkEaWRtSz9CosKDYjCJjBRnbJLgp8uirBgmQpjKhoR4tjF3ZpRzrFmBV6UjKdiSZkQUW"));
  }
}
