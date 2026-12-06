# Proof of identity with a Virginia driver's license

Besides the certification of the OpenPGP key by Governikus (German eID),
the name of the holder of a key can be proven with a Virginia driver's license or ID card.
The proof is a zero-knowledge proof (STARK) that is created on the device.

## What is proven

Cards issued by the Virginia DMV since 2023 ("VA version 2") carry a PDF417 barcode on the back.
Its element `ZVA` is an ECDSA P-256 signature of the DMV (DER, Ascii85, padded to 90 characters)
over the SHA-256 digest of the whole barcode with the signature characters replaced by `0`.

The proof states: *"I know a barcode that is signed by the Virginia DMV and contains this family
name, this first given name and this expiration date; I bind it to this OpenPGP fingerprint."*

Public are: issuer (`US-VA`), family name, first given name, expiration date, fingerprint.
Everything else stays secret: address, date of birth, customer number, the remaining fields
and the signature itself. The barcode is neither stored nor sent.

## Limits

- The public key of the DMV is not published by the DMV. It was recovered from the signed sample
  barcodes of the DMV's own calibration sheet and confirmed with a real card
  (`zkid/statement/src/dmv-key.in` in the core). If the DMV changes its key, new cards are not
  accepted until the key is added.
- The barcode is static. The proof shows that its creator had access to the barcode once
  (e.g. a photo of the back of the card), not that they hold the card. It is therefore weaker than
  the certification with an eID and shown as a level of its own (`us-va-license`);
  it does not count as "identified" for payments.
- Only the fixed layout of "VA version 2" (559 bytes) is supported.
- The circuit is hand-written and has not been reviewed independently.

## The proof system

`jni/deltachat-core-rust/zkid/`:

- `statement`: parses and checks the barcode in the clear, defines the fixed layout.
- `stark`: the circuit and prover/verifier, built on Plonky3 (BabyBear field, FRI, Poseidon2,
  zero-knowledge by the hiding PCS). One trace with 2048 rows and about 1900 columns:
  SHA-256 over the 559 bytes with all structural bytes fixed by the preprocessed trace,
  then ECDSA verification with fixed-base tables for `G` and the key of the DMV
  (windows of 2 bits, 4 rows per point addition, 8-bit limbs for the 256-bit arithmetic).
  FRI: blowup 4, 42 queries, 16 bits of proof of work (100 bits of conjectured security).

Measured on a desktop (release build): proof in 0.7 s with 22 threads, 1.7 s with 4 threads,
about 190 MB of memory; proof size 586 KB; verification about 0.1 s.

## Distribution

Core module `src/identity_proof.rs`:

- `create_identity_proof(barcode)` creates the proof for the own key, stores it
  (table `identity_proofs`) and sends it as the attachment `identity-proof.zkid` of a hidden,
  end-to-end encrypted message with the header `Chat-Identity-Proof: 1`
  to the 50 most recently used accepted 1:1 chats.
- All other accepted 1:1 chats get the proof together with the next message sent to them
  (table `identity_proofs_sent`).
- Receivers verify the proof and store it for the fingerprint it is bound to, if that is the key
  of a known contact or the own key (other devices of the user). Proofs are self-authenticating:
  it does not matter who delivers them.
- `get_identity_proof(contact_id)` returns the proven name and the expiration date;
  `Contact::get_key_certifiers()` additionally reports `us-va-license`.
  Proofs of expired cards are ignored.
- Clients that do not know the header show a short text with an attachment.

## App

*Settings → Advanced → Prove Identity with Virginia License* (`LicenseProofActivity`):
scan the barcode, the proof is created and distributed. Contacts with a proof get a badge.
