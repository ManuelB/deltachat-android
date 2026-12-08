package org.thoughtcrime.securesms.payments.solana;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Minimal client for the JSON-RPC API of Solana nodes, see https://solana.com/docs/rpc. */
public class SolanaRpc {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final int TIMEOUT_MS = 20_000;
  private static final String COMMITMENT = "confirmed";

  /** Error reported by the node, e.g. a rejected transaction. */
  public static class RpcError extends IOException {
    public RpcError(String message) {
      super(message);
    }
  }

  private final String url;
  private final int timeoutMs;

  public SolanaRpc(String url) {
    this(url, TIMEOUT_MS);
  }

  /**
   * @param timeoutMs how long to wait for connecting and for an answer of the node
   */
  public SolanaRpc(String url, int timeoutMs) {
    this.url = url;
    this.timeoutMs = timeoutMs;
  }

  protected JsonNode call(String method, ArrayNode params) throws IOException {
    ObjectNode request = MAPPER.createObjectNode();
    request.put("jsonrpc", "2.0");
    request.put("id", 1);
    request.put("method", method);
    request.set("params", params);
    byte[] body = MAPPER.writeValueAsBytes(request);

    HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
    try {
      connection.setConnectTimeout(timeoutMs);
      connection.setReadTimeout(timeoutMs);
      connection.setRequestMethod("POST");
      connection.setRequestProperty("Content-Type", "application/json");
      connection.setDoOutput(true);
      try (OutputStream out = connection.getOutputStream()) {
        out.write(body);
      }
      int status = connection.getResponseCode();
      if (status == 429) {
        throw new IOException("HTTP 429: too many requests to the Solana node");
      }
      InputStream stream =
          status >= 400 ? connection.getErrorStream() : connection.getInputStream();
      if (stream == null) {
        throw new IOException("HTTP " + status);
      }
      ByteArrayOutputStream response = new ByteArrayOutputStream();
      try (InputStream in = stream) {
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) {
          response.write(buffer, 0, read);
        }
      }
      JsonNode json;
      try {
        json = MAPPER.readTree(response.toByteArray());
      } catch (IOException e) {
        throw new IOException("HTTP " + status + ": unexpected answer of the Solana node");
      }
      if (json == null) {
        throw new IOException("HTTP " + status + ": empty answer of the Solana node");
      }
      JsonNode error = json.get("error");
      if (error != null && !error.isNull()) {
        String message = error.path("message").asText(error.toString());
        JsonNode logs = error.path("data").path("logs");
        if (logs.isArray() && logs.size() > 0) {
          message += " (" + logs.get(logs.size() - 1).asText() + ")";
        }
        throw new RpcError(message);
      }
      return json.path("result");
    } finally {
      connection.disconnect();
    }
  }

  private static ObjectNode commitment() {
    return MAPPER.createObjectNode().put("commitment", COMMITMENT);
  }

  /** Balance of the account in lamports (1 SOL = 1,000,000,000 lamports). */
  public long getBalance(SolanaPublicKey account) throws IOException {
    ArrayNode params = MAPPER.createArrayNode().add(account.toBase58());
    params.add(commitment());
    return call("getBalance", params).path("value").asLong();
  }

  /**
   * Balance of the token account of the owner for the mint in the smallest unit of the token; 0 if
   * the owner does not have a token account for the mint yet.
   */
  public long getTokenBalance(SolanaPublicKey owner, SolanaPublicKey mint) throws IOException {
    ArrayNode params =
        MAPPER
            .createArrayNode()
            .add(SolanaPublicKey.associatedTokenAddress(owner, mint).toBase58());
    params.add(commitment());
    try {
      JsonNode amount = call("getTokenAccountBalance", params).path("value").path("amount");
      return Long.parseLong(amount.asText("0"));
    } catch (RpcError e) {
      // "Invalid param: could not find account": there is no token account yet
      if (accountExists(SolanaPublicKey.associatedTokenAddress(owner, mint))) {
        throw e;
      }
      return 0;
    }
  }

  public boolean accountExists(SolanaPublicKey account) throws IOException {
    ArrayNode params = MAPPER.createArrayNode().add(account.toBase58());
    params.add(commitment().put("encoding", "base64"));
    JsonNode value = call("getAccountInfo", params).path("value");
    return !value.isNull() && !value.isMissingNode();
  }

  public byte[] getLatestBlockhash() throws IOException {
    ArrayNode params = MAPPER.createArrayNode().add(commitment());
    String blockhash = call("getLatestBlockhash", params).path("value").path("blockhash").asText();
    return Base58.decode(blockhash);
  }

  /** Lamports an account of the given size must hold to exist permanently. */
  public long getMinimumBalanceForRentExemption(int size) throws IOException {
    return call("getMinimumBalanceForRentExemption", MAPPER.createArrayNode().add(size)).asLong();
  }

  /**
   * Sends the signed transaction. The node simulates it first and rejects it with an {@link
   * RpcError} if it would fail.
   *
   * @return the ID of the transaction
   */
  public String sendTransaction(SolanaTransaction transaction) throws IOException {
    ArrayNode params = MAPPER.createArrayNode().add(Base64.encode(transaction.serialize(false)));
    params.add(
        MAPPER.createObjectNode().put("encoding", "base64").put("preflightCommitment", COMMITMENT));
    return call("sendTransaction", params).asText();
  }

  /**
   * Runs the transaction without sending it, with the current blockhash and without checking
   * signatures.
   *
   * @return null if the transaction would succeed, otherwise the reason why it would fail
   */
  public String simulateTransaction(SolanaTransaction transaction) throws IOException {
    ArrayNode params = MAPPER.createArrayNode().add(Base64.encode(transaction.serialize(true)));
    params.add(
        commitment()
            .put("encoding", "base64")
            .put("sigVerify", false)
            .put("replaceRecentBlockhash", true));
    JsonNode value = call("simulateTransaction", params).path("value");
    JsonNode err = value.path("err");
    if (err.isNull() || err.isMissingNode()) {
      return null;
    }
    StringBuilder reason = new StringBuilder(err.toString());
    JsonNode logs = value.path("logs");
    if (logs.isArray()) {
      for (JsonNode log : logs) {
        reason.append('\n').append(log.asText());
      }
    }
    return reason.toString();
  }

  /** A transaction mentioning an address. */
  public static final class SignatureInfo {
    /** The ID of the transaction. */
    public final String signature;

    /** The place of the transaction in the chain; later transactions have higher slots. */
    public final long slot;

    SignatureInfo(String signature, long slot) {
      this.signature = signature;
      this.slot = slot;
    }
  }

  /** The latest transactions that mention the address, the newest first. */
  public java.util.List<SignatureInfo> getSignaturesForAddress(SolanaPublicKey address, int limit)
      throws IOException {
    ArrayNode params = MAPPER.createArrayNode().add(address.toBase58());
    params.add(commitment().put("limit", limit));
    java.util.List<SignatureInfo> result = new java.util.ArrayList<>();
    for (JsonNode item : call("getSignaturesForAddress", params)) {
      String signature = item.path("signature").asText("");
      if (!signature.isEmpty()) {
        result.add(new SignatureInfo(signature, item.path("slot").asLong()));
      }
    }
    return result;
  }

  /**
   * The transaction with its effects on balances; a null node if the node does not know the
   * transaction.
   */
  public JsonNode getTransaction(String id) throws IOException {
    ArrayNode params = MAPPER.createArrayNode().add(id);
    params.add(commitment().put("encoding", "jsonParsed").put("maxSupportedTransactionVersion", 0));
    return call("getTransaction", params);
  }

  /** Status of a sent transaction. */
  public enum Status {
    /** Not known (yet); a transaction that stays unknown for more than ~2 minutes is lost. */
    UNKNOWN,
    CONFIRMED,
    FAILED
  }

  public Status getTransactionStatus(String id) throws IOException {
    ArrayNode params = MAPPER.createArrayNode();
    params.add(MAPPER.createArrayNode().add(id));
    params.add(MAPPER.createObjectNode().put("searchTransactionHistory", true));
    JsonNode status = call("getSignatureStatuses", params).path("value").path(0);
    if (status.isNull() || status.isMissingNode()) {
      return Status.UNKNOWN;
    }
    if (!status.path("err").isNull() && !status.path("err").isMissingNode()) {
      return Status.FAILED;
    }
    String level = status.path("confirmationStatus").asText("");
    return "confirmed".equals(level) || "finalized".equals(level)
        ? Status.CONFIRMED
        : Status.UNKNOWN;
  }

  static String utf8(byte[] bytes) {
    return new String(bytes, StandardCharsets.UTF_8);
  }
}
