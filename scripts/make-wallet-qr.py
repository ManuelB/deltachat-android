#!/usr/bin/env python3
"""Create a QR code for importing an existing Solana wallet into Delta Chat.

Scan the QR code at "Settings / Advanced / Payments / Import Existing Wallet /
Scan QR Code". It contains the secret key or the recovery phrase of the wallet.
The format is described in
src/main/java/org/thoughtcrime/securesms/payments/WalletImport.java

WARNING: the QR code contains the secret of the wallet in plain. Everybody who
sees it can spend the money in the wallet. For that reason, the QR code is only
written to a PDF that is protected by a password.

Examples:

    # new PDF, the secret and the new password are asked for in the terminal
    scripts/make-wallet-qr.py --pdf wallet.pdf

    # add the QR code as a further page to an existing password-protected PDF,
    # e.g. one created by make-profile-qr.py; everything asked for in dialogs
    scripts/make-wallet-qr.py --append-to-pdf profile.pdf --ask-with-dialog

The secret is the secret key as wallets export it (Base58), the list of bytes
written by solana-keygen, or a recovery phrase of 12 to 24 words. It is asked
for interactively or read from the file given by --secret-file. There is no
command line option for it on purpose, as command lines end up in the shell
history and are visible to other users.

Requires the Python modules "segno", "pypdf" and "cryptography";
--ask-with-dialog requires "zenity".
"""

import argparse
import getpass
import hashlib
import hmac
import io
import os
import shutil
import subprocess
import sys
import tempfile
import unicodedata
from urllib.parse import quote

# The encryption of a PDF can be attacked offline; do not accept trivial passwords.
MIN_PDF_PASSWORD_LENGTH = 12

BASE58 = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"


def fail(message):
    sys.exit("error: " + message)


def ask_secret(args, prompt):
    """Asks for a secret, in the terminal or in a dialog window."""
    if args.ask_with_dialog:
        if not shutil.which("zenity"):
            fail("zenity not found, needed for --ask-with-dialog")
        result = subprocess.run(
            ["zenity", "--entry", "--hide-text", "--title", "Delta Chat wallet QR code",
             "--width", "500", "--text", prompt],
            capture_output=True, check=False,
        )  # fmt: skip
        if result.returncode != 0:
            fail("cancelled")
        return result.stdout.decode().rstrip("\r\n")
    return getpass.getpass(prompt + ": ")


def base58_encode(data):
    number = int.from_bytes(data, "big")
    text = ""
    while number:
        number, remainder = divmod(number, 58)
        text = BASE58[remainder] + text
    return "1" * (len(data) - len(data.lstrip(b"\0"))) + text


def base58_decode(text):
    number = 0
    for char in text:
        index = BASE58.find(char)
        if index < 0:
            raise ValueError("not Base58")
        number = number * 58 + index
    zeros = len(text) - len(text.lstrip("1"))
    return b"\0" * zeros + number.to_bytes((number.bit_length() + 7) // 8, "big")


def public_key(seed):
    from cryptography.hazmat.primitives import serialization
    from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

    return Ed25519PrivateKey.from_private_bytes(seed).public_key().public_bytes(
        serialization.Encoding.Raw, serialization.PublicFormat.Raw
    )


def address_of_keypair(data):
    """The address of a secret key of 64 bytes: seed followed by the public key."""
    if len(data) != 64:
        fail("a secret key has 64 bytes; did you enter the address of the wallet instead?")
    if public_key(data[:32]) != data[32:]:
        fail("the public key in the secret key does not belong to it")
    return base58_encode(data[32:])


def address_of_phrase(phrase):
    """The address most wallets (e.g. Phantom) derive from a recovery phrase: m/44'/501'/0'/0'."""
    seed = hashlib.pbkdf2_hmac(
        "sha512", unicodedata.normalize("NFKD", phrase).encode(), b"mnemonic", 2048
    )
    state = hmac.new(b"ed25519 seed", seed, hashlib.sha512).digest()
    for level in (44, 501, 0, 0):
        data = b"\0" + state[:32] + (level | 0x80000000).to_bytes(4, "big")
        state = hmac.new(state[32:], data, hashlib.sha512).digest()
    return base58_encode(public_key(state[:32]))


def normalize_secret(secret):
    """Checks the secret and returns it as put into the QR code, and a public description."""
    secret = secret.strip()
    if not secret:
        fail("the secret is empty")
    if secret.startswith("["):
        try:
            data = bytes(int(part) for part in secret.strip("[]").split(","))
        except ValueError:
            fail("this is not a list of bytes")
        return secret.replace(" ", ""), "address " + address_of_keypair(data)
    words = secret.lower().split()
    if len(words) > 1:
        if len(words) not in (12, 15, 18, 21, 24) or not all(word.isalpha() for word in words):
            fail("a recovery phrase has 12, 15, 18, 21 or 24 words")
        phrase = " ".join(words)
        return phrase, (
            f"recovery phrase of {len(words)} words; the address most wallets derive from it"
            f" is {address_of_phrase(phrase)}"
        )
    try:
        data = base58_decode(secret)
    except ValueError:
        fail("this is neither a secret key (Base58) nor a recovery phrase")
    return secret, "address " + address_of_keypair(data)


def load_new_pdf_password(args):
    """The PDF is all that protects the secret in the QR code, so insist on a decent password."""
    password = ask_secret(
        args, f"New password to protect the PDF (at least {MIN_PDF_PASSWORD_LENGTH} characters)"
    )
    if len(password) < MIN_PDF_PASSWORD_LENGTH:
        fail(f"the PDF password must have at least {MIN_PDF_PASSWORD_LENGTH} characters")
    if ask_secret(args, "Repeat the password to protect the PDF") != password:
        fail("the PDF passwords do not match")
    return password


def write_encrypted_pdf(payload, output, existing, pdf_password, title):
    """Writes the QR code to a PDF that can only be opened with the given password.

    If an existing PDF is given, its pages are kept and the QR code is added as the last page.
    The unencrypted PDF only exists in memory. The file is replaced only after the result was
    written and checked, so that a failure does not destroy the existing PDF.
    """
    import segno
    from pypdf import PdfReader, PdfWriter

    writer = PdfWriter()
    pages = 0
    if existing is not None:
        writer.append(existing)
        pages = len(existing.pages)
        if existing.metadata:
            writer.add_metadata({k: str(v) for k, v in existing.metadata.items()})
    else:
        writer.add_metadata({"/Title": title})

    plain = io.BytesIO()
    segno.make(payload.encode(), error="l", micro=False).save(plain, kind="pdf", scale=4)
    plain.seek(0)
    writer.append(PdfReader(plain))
    writer.encrypt(pdf_password, algorithm="AES-256")

    directory = os.path.dirname(os.path.abspath(output))
    # mkstemp creates the file readable by the owner only
    fd, temporary = tempfile.mkstemp(prefix=".wallet-qr-", suffix=".pdf", dir=directory)
    try:
        with os.fdopen(fd, "wb") as f:
            writer.write(f)
        check = PdfReader(temporary)
        if not check.is_encrypted or not check.decrypt(pdf_password):
            fail("the written PDF cannot be opened with the password")
        if len(check.pages) != pages + 1:
            fail("the written PDF does not have the expected number of pages")
        os.chmod(temporary, 0o600)
        os.replace(temporary, output)
    finally:
        if os.path.exists(temporary):
            os.remove(temporary)
    return pages + 1


def main():
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    out = parser.add_mutually_exclusive_group(required=True)
    out.add_argument(
        "--pdf", metavar="FILE.pdf", help="write a new PDF protected by a password asked for"
    )
    out.add_argument(
        "--append-to-pdf",
        metavar="FILE.pdf",
        help="add the QR code as last page to this password-protected PDF",
    )
    parser.add_argument("--secret-file", help="file containing the secret key or recovery phrase")
    parser.add_argument(
        "--ask-with-dialog",
        action="store_true",
        help="ask for secrets in dialog windows instead of in the terminal",
    )
    args = parser.parse_args()

    try:
        import segno  # noqa: F401
        from pypdf import PdfReader
        import cryptography  # noqa: F401
    except ImportError as e:
        fail(f'the Python modules "segno", "pypdf" and "cryptography" are required ({e})')

    existing = None
    if args.append_to_pdf:
        if not os.path.isfile(args.append_to_pdf):
            fail(f"{args.append_to_pdf} does not exist")
        existing = PdfReader(args.append_to_pdf)
        if not existing.is_encrypted:
            fail(f"{args.append_to_pdf} is not protected by a password; use --pdf for a new one")
        pdf_password = ask_secret(args, f"Password of {os.path.basename(args.append_to_pdf)}")
        if not existing.decrypt(pdf_password):
            fail("wrong password for the PDF")
        if len(pdf_password) < MIN_PDF_PASSWORD_LENGTH:
            fail(
                f"the password of the PDF has less than {MIN_PDF_PASSWORD_LENGTH} characters,"
                " which is too weak to protect a wallet"
            )

    if args.secret_file:
        with open(args.secret_file, encoding="utf-8") as f:
            secret = f.read()
    else:
        secret = ask_secret(args, "Secret key or recovery phrase of the Solana wallet")
    secret, description = normalize_secret(secret)
    payload = "dcwallet:1?s=" + quote(secret, safe="")

    if existing is None:
        pdf_password = load_new_pdf_password(args)
    output = args.append_to_pdf or args.pdf
    pages = write_encrypted_pdf(
        payload, output, existing, pdf_password, "Delta Chat wallet QR code"
    )
    print(
        f"Password-protected PDF written to {output}; the wallet QR code is page {pages}.\n"
        f"Wallet: {description}\n"
        "The QR code contains the secret of the wallet in plain:\n"
        "everybody who can open the PDF can spend the money in the wallet.",
        file=sys.stderr,
    )


if __name__ == "__main__":
    main()
