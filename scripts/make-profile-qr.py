#!/usr/bin/env python3
"""Create a QR code that sets up a complete Delta Chat profile in one step.

Scan the QR code at "Create New Profile / Scan Invitation Code". It contains
the name, the e-mail address, the password, the IMAP and SMTP server and the
private OpenPGP key (which includes the public key) of the profile.
The format is described in src/main/java/org/thoughtcrime/securesms/qr/ProfileSetupQr.java

WARNING: the QR code contains the password and the private key in plain.
Everybody who sees it can take over the mailbox and the key. Show it only as
long as needed and do not store or send it anywhere.

Examples:

    scripts/make-profile-qr.py --first-name Erika --last-name Mustermann \\
        --email erika@example.org --imap imap.example.org --smtp smtp.example.org \\
        --gpg-key erika@example.org

    # read the key from a file and write the QR code to an image
    scripts/make-profile-qr.py ... --key-file private-key.asc --output profile.png

    # key protected by a passphrase, QR code in a password-protected PDF,
    # all secrets asked for in dialog windows
    scripts/make-profile-qr.py ... --gpg-key KEYID --remove-passphrase \
        --pdf profile.pdf --ask-with-dialog

The password of the mailbox is asked for interactively; alternatively, it is
read from the file given by --password-file or from the environment variable
DC_PROFILE_PASSWORD. There is no command line option for passwords on purpose,
as command lines end up in the shell history and are visible to other users.

The key in the QR code must not be protected by a passphrase, as Delta Chat
cannot ask for one. With --remove-passphrase, the passphrase is removed from a
temporary copy of the key; the key in your keyring is not touched.

The key is exported with all certifications by others (e.g. by Governikus).
Use --minimal-key to strip them if the data do not fit into a QR code.

With --wallet, the QR code also contains the secret key or recovery phrase of
a Solana wallet (asked for like the passwords, or read from the file given by
--wallet-secret-file), which becomes the wallet of the profile. The wallet is
used on Solana Mainnet (real money); give --wallet-network devnet for play money.

With --append-to-pdf, the QR code is added as last page to an existing
password-protected PDF instead of writing a new one.

Requires gpg and, for creating the QR code, either the "qrencode" tool
(Debian/Ubuntu: apt install qrencode) or the Python module "segno".
--pdf requires the Python modules "segno", "pypdf" and "cryptography".
--ask-with-dialog requires "zenity".
"""

import argparse
import base64
import getpass
import os
import shutil
import subprocess
import sys
import tempfile
from urllib.parse import quote

# Capacity of the largest QR code (version 40) with the lowest error correction, in bytes.
MAX_QR_BYTES = 2953

# The encryption of a PDF can be attacked offline; do not accept trivial passwords.
MIN_PDF_PASSWORD_LENGTH = 12


def fail(message):
    sys.exit("error: " + message)


def run_gpg(args, data=None, check=True):
    if not shutil.which("gpg"):
        fail("gpg not found")
    result = subprocess.run(
        ["gpg", "--batch", "--no-tty"] + args, input=data, capture_output=True, check=False
    )
    if check and result.returncode != 0:
        fail("gpg failed: " + result.stderr.decode(errors="replace").strip())
    return result.stdout


def ask_secret(args, prompt):
    """Asks for a secret, in the terminal or in a dialog window."""
    if args.ask_with_dialog:
        if not shutil.which("zenity"):
            fail("zenity not found, needed for --ask-with-dialog")
        result = subprocess.run(
            ["zenity", "--entry", "--hide-text", "--title", "Delta Chat profile QR code",
             "--width", "500", "--text", prompt],
            capture_output=True, check=False,
        )  # fmt: skip
        if result.returncode != 0:
            fail("cancelled")
        return result.stdout.decode().rstrip("\r\n")
    return getpass.getpass(prompt + ": ")


def is_protected(key):
    packets = run_gpg(["--list-packets"], key).decode(errors="replace")
    return "protected" in packets or "S2K" in packets


def packet_types(key):
    """The sequence of packets of a key, e.g. secret key, user ID, signature, secret sub key."""
    packets = run_gpg(["--list-packets"], key).decode(errors="replace")
    return [line.split(":")[1] for line in packets.splitlines() if line.startswith(":")]


def remove_passphrase(key, passphrase):
    """Removes the passphrase from the given binary private key.

    Works on a copy in a temporary GnuPG home directory in memory,
    the keyring of the user is not touched.
    """
    memory = "/dev/shm" if os.path.isdir("/dev/shm") else None
    home = tempfile.mkdtemp(prefix="dc-profile-qr-", dir=memory)
    try:
        os.chmod(home, 0o700)
        run_gpg(["--homedir", home, "--import"], key)
        listing = run_gpg(["--homedir", home, "--list-keys", "--with-colons"]).decode()
        fingerprint = next(
            line.split(":")[9] for line in listing.splitlines() if line.startswith("fpr:")
        )
        # In loopback mode, the passphrases are asked for on the command fd: first the current
        # one, then the new one for the primary key and for each subkey, which is left empty.
        subprocess.run(
            ["gpg", "--homedir", home, "--no-tty", "--pinentry-mode", "loopback",
             "--command-fd", "0", "--status-fd", "1", "--edit-key", fingerprint, "passwd", "save"],
            input=(passphrase + "\n" + "\n" * 32).encode(), capture_output=True, check=False,
        )  # fmt: skip
        unprotected = run_gpg(["--homedir", home, "--export-secret-keys", fingerprint], check=False)
        # gpg silently skips subkeys it cannot export, so compare the structure with the original
        if (
            not unprotected
            or is_protected(unprotected)
            or packet_types(unprotected) != packet_types(key)
        ):
            fail("cannot remove the passphrase from the key; is the passphrase correct?")
        return unprotected
    finally:
        subprocess.run(
            ["gpgconf", "--homedir", home, "--kill", "gpg-agent"], capture_output=True, check=False
        )
        shutil.rmtree(home, ignore_errors=True)


def load_key(args):
    """Returns the private key as binary "transferable secret key"."""
    passphrase = None
    if args.gpg_key:
        secret = run_gpg(["--list-secret-keys", "--with-colons", args.gpg_key], check=False)
        count = sum(1 for line in secret.decode().splitlines() if line.startswith("sec:"))
        if count == 0:
            fail(f"no private key found for {args.gpg_key!r}")
        if count > 1:
            fail(f"{args.gpg_key!r} matches {count} private keys, please give the key ID")

        export = ["--export-secret-keys"]
        if args.minimal_key:
            export += ["--export-options", "export-minimal"]
        if args.remove_passphrase:
            # gpg needs the passphrase to export the key; ask for it here
            # instead of by gpg's own dialog as it is needed again below
            passphrase = ask_secret(args, f"Passphrase of the OpenPGP key {args.gpg_key}")
            result = subprocess.run(
                ["gpg", "--batch", "--no-tty", "--pinentry-mode", "loopback", "--passphrase-fd", "0"]
                + export + [args.gpg_key],
                input=(passphrase + "\n").encode(), capture_output=True, check=False,
            )  # fmt: skip
            key = result.stdout
            if result.returncode != 0 or not key:
                fail("cannot export the key; is the passphrase correct?")
        else:
            key = run_gpg(export + [args.gpg_key])
    else:
        with open(args.key_file, "rb") as f:
            key = f.read()
        if key.lstrip().startswith(b"-----BEGIN PGP"):
            key = run_gpg(["--dearmor"], key)

    packets = run_gpg(["--list-packets"], key).decode(errors="replace")
    if ":secret key packet:" not in packets:
        fail("this is not a private key")
    if packets.count(":secret key packet:") > 1:
        fail("more than one private key found, please select a single key")
    if is_protected(key):
        if not args.remove_passphrase:
            fail(
                "the private key is protected by a passphrase (or parts of it are missing);\n"
                "use --remove-passphrase to remove it from the copy in the QR code"
            )
        if passphrase is None:
            passphrase = ask_secret(args, "Passphrase of the OpenPGP key")
        key = remove_passphrase(key, passphrase)
    return key


def load_password(args):
    if args.password_file:
        with open(args.password_file, encoding="utf-8") as f:
            password = f.read().rstrip("\r\n")
    elif os.environ.get("DC_PROFILE_PASSWORD"):
        password = os.environ["DC_PROFILE_PASSWORD"]
    else:
        password = ask_secret(args, f"Password of the mailbox {args.email}")
    if not password:
        fail("the password is empty")
    return password


def load_pdf_password(args):
    """The PDF is all that protects the secrets in the QR code, so insist on a decent password."""
    password = ask_secret(
        args, f"New password to protect the PDF (at least {MIN_PDF_PASSWORD_LENGTH} characters)"
    )
    if len(password) < MIN_PDF_PASSWORD_LENGTH:
        fail(f"the PDF password must have at least {MIN_PDF_PASSWORD_LENGTH} characters")
    if ask_secret(args, "Repeat the password to protect the PDF") != password:
        fail("the PDF passwords do not match")
    return password


def split_server(value, option):
    """Splits "host" or "host:port"."""
    if value is None:
        return None, None
    host, sep, port = value.rpartition(":")
    if not sep:
        return value, None
    if not host or not port.isdigit() or not 1 <= int(port) <= 65535:
        fail(f"{option}: expected HOST or HOST:PORT, got {value!r}")
    return host, port


def wallet_tools():
    """The functions shared with make-wallet-qr.py, which cannot be imported by its name."""
    import importlib.util

    path = os.path.join(os.path.dirname(os.path.abspath(__file__)), "make-wallet-qr.py")
    spec = importlib.util.spec_from_file_location("make_wallet_qr", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def load_wallet(args):
    """Returns the secret of the wallet for the QR code and a public description of it."""
    if args.wallet_secret_file:
        with open(args.wallet_secret_file, encoding="utf-8") as f:
            secret = f.read()
    else:
        secret = ask_secret(args, "Secret key or recovery phrase of the Solana wallet")
    return wallet_tools().normalize_secret(secret)


def build_payload(args, password, key, wallet=None):
    imap_host, imap_port = split_server(args.imap, "--imap")
    smtp_host, smtp_port = split_server(args.smtp, "--smtp")
    params = [
        ("a", args.email),
        ("p", password),
        ("fn", args.first_name),
        ("ln", args.last_name),
        ("ih", imap_host),
        ("ip", imap_port),
        ("is", args.imap_security),
        ("sh", smtp_host),
        ("sp", smtp_port),
        ("ss", args.smtp_security),
    ]
    if key:
        params.append(("k", base64.urlsafe_b64encode(key).decode().rstrip("=")))
    if wallet:
        params.append(("w", wallet))
        params.append(("wn", args.wallet_network))
    query = "&".join(f"{name}={quote(value, safe='')}" for name, value in params if value)
    return "dcprofile:1?" + query


def write_qr(payload, output):
    if shutil.which("qrencode"):
        if output:
            command = ["qrencode", "-l", "L", "-8", "-s", "6", "-o", output]
        else:
            command = ["qrencode", "-l", "L", "-8", "-t", "ANSIUTF8"]
        result = subprocess.run(command, input=payload.encode(), check=False)
        if result.returncode != 0:
            fail("qrencode failed")
        return

    try:
        import segno
    except ImportError:
        fail(
            'neither the "qrencode" tool nor the Python module "segno" is installed\n'
            "(Debian/Ubuntu: apt install qrencode)"
        )
    qr = segno.make(payload.encode(), error="l", micro=False)
    if output:
        qr.save(output, scale=6)
    else:
        qr.terminal(compact=True)


def write_encrypted_pdf(payload, output, pdf_password, title):
    """Writes the QR code to a PDF that can only be opened with the given password.

    The unencrypted PDF only exists in memory.
    """
    import io

    try:
        import segno
        from pypdf import PdfReader, PdfWriter
    except ImportError as e:
        fail(f'--pdf requires the Python modules "segno", "pypdf" and "cryptography" ({e})')

    plain = io.BytesIO()
    segno.make(payload.encode(), error="l", micro=False).save(plain, kind="pdf", scale=4)
    plain.seek(0)

    writer = PdfWriter()
    writer.append(PdfReader(plain))
    writer.add_metadata({"/Title": title})
    writer.encrypt(pdf_password, algorithm="AES-256")

    # create the file readable by the owner only
    fd = os.open(output, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "wb") as f:
        writer.write(f)
    os.chmod(output, 0o600)


def main():
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    parser.add_argument("--first-name", required=True)
    parser.add_argument("--last-name", required=True)
    parser.add_argument("--email", required=True, help="e-mail address of the profile")
    parser.add_argument("--imap", metavar="HOST[:PORT]", help="IMAP server (default: detect)")
    parser.add_argument("--smtp", metavar="HOST[:PORT]", help="SMTP server (default: detect)")
    security = ["ssl", "starttls", "plain"]
    parser.add_argument("--imap-security", choices=security, help="default: derived from port")
    parser.add_argument("--smtp-security", choices=security, help="default: derived from port")
    parser.add_argument("--password-file", help="file containing the password")
    key = parser.add_mutually_exclusive_group()
    key.add_argument("--gpg-key", metavar="KEYID", help="private key to export from GnuPG")
    key.add_argument("--key-file", help="file containing the private key (armored or binary)")
    parser.add_argument(
        "--remove-passphrase",
        action="store_true",
        help="remove the passphrase from the copy of the key in the QR code",
    )
    parser.add_argument(
        "--minimal-key",
        action="store_true",
        help="strip certifications by others from the key to make it smaller (--gpg-key only)",
    )
    out = parser.add_mutually_exclusive_group()
    out.add_argument(
        "--output", "-o", metavar="FILE.png", help="write an image instead of printing the QR code"
    )
    out.add_argument(
        "--pdf", metavar="FILE.pdf", help="write a PDF protected by a password that is asked for"
    )
    out.add_argument(
        "--append-to-pdf",
        metavar="FILE.pdf",
        help="add the QR code as last page to this password-protected PDF",
    )
    parser.add_argument(
        "--wallet", action="store_true", help="include a Solana wallet, its secret is asked for"
    )
    parser.add_argument(
        "--wallet-secret-file", help="file with the secret key or recovery phrase of the wallet"
    )
    parser.add_argument(
        "--wallet-network",
        choices=["devnet", "mainnet"],
        default="mainnet",
        help="network of the wallet (default: mainnet, real money; devnet is play money)",
    )
    parser.add_argument(
        "--ask-with-dialog",
        action="store_true",
        help="ask for passwords in dialog windows instead of in the terminal",
    )
    args = parser.parse_args()

    if "@" not in args.email.strip("@"):
        fail(f"invalid e-mail address {args.email!r}")

    existing = None
    if args.append_to_pdf:
        # ask for the password of the PDF first: without it, all other questions are in vain
        from pypdf import PdfReader

        if not os.path.isfile(args.append_to_pdf):
            fail(f"{args.append_to_pdf} does not exist")
        existing = PdfReader(args.append_to_pdf)
        if not existing.is_encrypted:
            fail(f"{args.append_to_pdf} is not protected by a password; use --pdf for a new one")
        pdf_password = ask_secret(args, f"Password of {os.path.basename(args.append_to_pdf)}")
        if not existing.decrypt(pdf_password):
            fail("wrong password for the PDF")
        if len(pdf_password) < MIN_PDF_PASSWORD_LENGTH:
            fail(f"the password of the PDF has less than {MIN_PDF_PASSWORD_LENGTH} characters")

    key = load_key(args) if args.gpg_key or args.key_file else None
    if key is None:
        print("note: no key given, Delta Chat will generate a new one", file=sys.stderr)
    password = load_password(args)
    wallet, wallet_description = (None, None)
    if args.wallet or args.wallet_secret_file:
        wallet, wallet_description = load_wallet(args)
    payload = build_payload(args, password, key, wallet)

    if len(payload) > MAX_QR_BYTES:
        fail(
            f"the data ({len(payload)} bytes) do not fit into a QR code ({MAX_QR_BYTES} bytes);\n"
            "use a smaller key (e.g. Ed25519/Curve25519 instead of RSA)"
        )

    if wallet_description:
        print(f"Wallet ({args.wallet_network}): {wallet_description}", file=sys.stderr)

    if args.append_to_pdf:
        pages = wallet_tools().write_encrypted_pdf(
            payload, args.append_to_pdf, existing, pdf_password, ""
        )
        print(
            f"QR code added as page {pages} to {args.append_to_pdf}"
            f" ({len(payload)} bytes in the QR code).\n"
            "The QR code contains all secrets of the profile in plain:\n"
            "everybody who can open the PDF can take over the mailbox, the key and the wallet.",
            file=sys.stderr,
        )
        return

    if args.pdf:
        pdf_password = load_pdf_password(args)
        write_encrypted_pdf(
            payload, args.pdf, pdf_password, f"Delta Chat profile QR code for {args.email}"
        )
        print(
            f"Password-protected PDF written to {args.pdf} ({len(payload)} bytes in the QR code).\n"
            "The QR code contains the password of the mailbox and the private key in plain:\n"
            "everybody who can open the PDF can take over both.",
            file=sys.stderr,
        )
        return

    write_qr(payload, args.output)
    print(
        "\nWARNING: this QR code contains the password and the private key in plain.\n"
        f"         ({len(payload)} bytes) Do not store or share it.",
        file=sys.stderr,
    )


if __name__ == "__main__":
    main()
