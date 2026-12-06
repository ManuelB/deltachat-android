# Beglaubigung des Schlüssels durch einen Reisepass

Der OpenPGP-Schlüssel eines Profils kann durch einen elektronischen Reisepass
(ICAO Doc 9303) beglaubigt werden. Der Chip des Passes wird per NFC gelesen; aus
seinen Daten entsteht ein **Passbeweis**, der Name und Ausstellungsland an den
Schlüssel bindet. Ein Zero-Knowledge-Beweis (STARK) sorgt dafür, dass der
Passbeweis die übrigen Passdaten nicht preisgibt.

Die Beglaubigung steht neben der durch Governikus
(Personalausweis, siehe `KeyCertifyActivity`): Ein Schlüssel gilt als beglaubigt,
wenn mindestens eine der beiden vorliegt.

## Was ein Reisepass enthält

- **Datengruppen**, u. a. DG1 (maschinenlesbare Zone, MRZ) und DG2 (Foto).
- **EF.SOD** (Document Security Object): eine CMS-Signatur über die Liste der
  Hashes aller Datengruppen („LDS Security Object“). Signiert wird nicht die
  Liste selbst, sondern die „signed attributes“, die deren Hash
  (`messageDigest`) enthalten.
- Das Zertifikat des **Document Signers** (DSC), ausgestellt von der
  **Country Signing CA** (CSCA) des Staates.

DG1 eines Reisepasses (Format TD3) ist 93 Bytes lang: 5 Bytes Kopf und zwei
MRZ-Zeilen zu je 44 Zeichen.

```
P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<      Art, Staat, Name
L898902C36UTO7408122F1204159ZE184226B<<<<<10      Nummer, Nationalität, Geburt, Geschlecht, Ablauf, ...
```

## Was der Passbeweis aussagt

> Der Ersteller kennt Chipdaten eines Reisepasses, den der Staat X signiert
> hat, ausgestellt auf den Namen N und gültig bis Monat M – und er bindet
> diese Aussage an den Schlüssel mit Fingerprint F.

| Offengelegt | Verborgen |
|---|---|
| erste MRZ-Zeile: Dokumentart, **Ausstellungsstaat**, **Name** | Passnummer |
| Ablaufdatum, nur Jahr und Monat | Geburtsdatum, Geschlecht, Nationalität |
| Signatur des Passes, signed attributes, Zertifikat des Document Signers | Tag des Ablaufs, optionale Daten, Prüfziffern |
| Hash-Algorithmen, Länge der Hash-Liste, Position des DG1-Hashes | Hashes aller Datengruppen (auch des Fotos), DG1 selbst |

## Aufbau des Beweises

Der Beweis ist zweigeteilt (Entscheidung „Hash-STARK, Signatur offen“):

1. **Klassisch geprüft** wird die Signaturkette:
   Signatur des Document Signers über die signed attributes → Zertifikat des
   Document Signers → vertrauenswürdiges CSCA-Zertifikat desselben Landes.
2. **Im STARK bewiesen** wird die Hash-Kette, ohne die gehashten Daten zu
   zeigen:
   - Es gibt eine Hash-Liste `L` der angegebenen Länge mit
     `H_außen(L) = messageDigest` (aus den signed attributes).
   - An der angegebenen Position enthält `L` den Eintrag für Datengruppe 1
     (`30 xx 02 01 01 04 xx` gefolgt vom Hash).
   - Es gibt ein DG1 mit 93 Bytes, dessen Hash `H_innen(DG1)` genau dieser
     Eintrag ist und das an den offengelegten Positionen die offengelegten
     Bytes enthält: Kopf, erste MRZ-Zeile und `JJMM` des Ablaufdatums.

Der **Ausstellungsstaat ist damit Teil des Zero-Knowledge-Beweises**: Er steht
an den Positionen 2–4 der MRZ und gehört zu den im STARK gebundenen Bytes.
Zusätzlich muss er zum Land des Document Signers und der CSCA passen
(`D` → `DE`, sonst ISO 3166-1 Alpha-3 → Alpha-2, dazu die ICAO-Sondercodes
`GBD`/`GBN`/`GBO`/`GBP`/`GBS` → `GB`, `RKS` → `KS`, `EUE` → `EU`,
`UNO`/`UNA` → `UN`). Unbekannte Codes werden abgelehnt.

Die **Bindung an den Schlüssel** geschieht über den Fiat-Shamir-Transcript:
Der Hash über alle Felder des Passbeweises außer dem Beweis selbst
(Fingerprint, Zeitpunkt, Zertifikat, Signatur, offengelegte Zeichen …) geht als
Kontext in den Startzustand des Challengers ein. Ein Beweis lässt sich daher
weder auf einen anderen Schlüssel noch auf andere Angaben übertragen.

### Beweissystem

| | |
|---|---|
| Bibliothek | Plonky3 0.8 (`p3-uni-stark`), eigenes AIR in `passport-stark` |
| Körper | KoalaBear, Erweiterung vom Grad 4 |
| Commitment | FRI mit verdeckenden Merkle-Bäumen (Keccak), Zero-Knowledge (`HidingFriPcs`) |
| AIR | zwei SHA-2-Maschinen nebeneinander (außen: Hash-Liste, innen: DG1), eine Runde je Zeile; SHA-224/256/384/512 in beliebiger Kombination |
| Parameter | Blowup 8, 60 Abfragen, 16 Bit Proof of Work |
| Sicherheit | 88–90 Bit bewiesen, 98–100 Bit unter der üblichen Vermutung |
| Größe | 0,4–0,7 MB |
| Dauer (PC) | Erzeugen 0,2–0,5 s, Prüfen ca. 10–25 ms |

Pässe, die SHA-1 verwenden, werden nicht unterstützt.

### Vertrauensanker

Vertraut wird den CSCA-Zertifikaten der **deutschen Masterliste des BSI**
(Stand 1. Oktober 2026, 609 Zertifikate aus 117 Staaten), eingebettet in den
Core unter `assets/csca/`. Die Signaturen werden mit eigener, generischer
Arithmetik geprüft, weil Pässe Kurven und Kodierungen verwenden, die gängige
Bibliotheken nicht abdecken (Brainpool bis 512 Bit, explizite
Kurvenparameter, RSA-PSS). Akzeptiert werden nur Kurven aus einer festen
Tabelle.

Die Masterliste wird unverändert verwendet. Die Nutzung bedeutet keine
Zusammenarbeit mit dem BSI und darf nicht so dargestellt werden. Die Liste
muss mit App-Updates aktualisiert werden, damit Pässe neuer CSCA-Schlüssel
akzeptiert werden.

## Ablauf in der App

1. **Einstellungen → Erweitert → „Schlüssel mit Reisepass beglaubigen“**
   (`PassportCertifyActivity`), auch aus der Wallet-Ansicht erreichbar.
2. **Datenseite scannen:** Die App zeigt das Kamerabild und sucht darin die
   maschinenlesbare Zone. Sobald Passnummer, Geburtsdatum und Ablaufdatum
   mit stimmigen Prüfziffern erkannt sind (`PassportMrz`), stoppt die Kamera,
   das Gerät vibriert kurz und die App fordert auf, den Pass anzuhalten.
   Aus den drei Angaben leitet der Chip den Zugriffsschlüssel ab (PACE,
   ersatzweise BAC); ohne sie gibt er nichts heraus. Sie werden nur zum
   Lesen verwendet und nicht gespeichert.
   - Die Texterkennung (`PassportMrzScanner`, ML Kit) läuft auf dem Gerät;
     Bilder werden weder gespeichert noch versendet. Das Modell stellen die
     Google-Play-Dienste bereit, daher gibt es den Scan nur in der
     Play-Variante der App.
   - Alternativ lassen sich die Angaben von Hand eingeben: in der
     FOSS-Variante immer, sonst über „Daten von Hand eingeben“, ohne
     Kameraberechtigung oder wenn die Erkennung nicht verfügbar ist.
3. Pass an das Gerät halten. Gelesen werden nur EF.DG1 und EF.SOD
   (`PassportReader`, Bibliothek JMRTD) – nicht das Foto.
4. Der Core prüft die Daten, erzeugt den Beweis und speichert den Passbeweis
   (`certify_key_by_passport`). DG1 und EF.SOD werden danach verworfen.
5. Die App zeigt Name, Ausstellungsland und Gültigkeit.

Der Bildschirm ist gegen Screenshots geschützt (`FLAG_SECURE`).

## Weitergabe an Kontakte

Der Passbeweis wird zusammen mit den Zahlungsdaten ausgetauscht
(siehe [payment-identity-exchange.md](payment-identity-exchange.md)):
Bevor die App einem Kontakt die eigenen Daten sendet, schickt sie ihm den
Passbeweis, sofern er den aktuellen noch nicht hat
(`ui.payments.passport_sent.<Kontakt>`).

- Gesendet wird eine versteckte Nachricht im 1:1-Chat mit dem Anhang
  `passport-attestation.dcpassport`, nur Ende-zu-Ende-verschlüsselt und
  signiert. Sie wird nicht in Vor- und Hauptnachricht aufgeteilt.
- Der Core des Empfängers prüft jeden Anhang, der mit `DCPASSPORT\x01`
  beginnt, und speichert ihn in der Tabelle `passport_attestations` –
  **nur wenn der Fingerprint im Passbeweis der Schlüssel ist, mit dem die
  Nachricht signiert wurde**. Niemand kann so seinen Pass an einen fremden
  Schlüssel hängen.
- Danach meldet `get_key_certifiers` für den Kontakt zusätzlich `passport`.
  Die App zeigt das Pass-Symbol neben dem Namen und im Zahlungsstatus
  „Reisepass: NAME, Land“.

Der Name stammt aus der MRZ: Großbuchstaben, transliteriert (`MUELLER`),
lange Namen sind gekürzt. Er wird angezeigt, nicht mit dem Profilnamen
verglichen.

## Format

`DCPASSPORT\x01` gefolgt von einer postcard-kodierten Struktur:

| Feld | Inhalt |
|---|---|
| `fingerprint` | Fingerprint des beglaubigten Schlüssels |
| `created` | Zeitpunkt der Erstellung |
| `document_signer` | Zertifikat des Document Signers (DER) |
| `signed_attrs` | signed attributes als DER-`SET` |
| `digest_algorithm`, `signature_algorithm`, `signature` | Signatur des Passes |
| `lds_len`, `lds_hash_algorithm`, `dg1_hash_offset` | Lage des DG1-Hashes in der verborgenen Hash-Liste |
| `disclosed` | 48 Zeichen: erste MRZ-Zeile und `JJMM` des Ablaufs |
| `proof` | STARK-Beweis |

Der Passbeweis läuft am Ende des Ablaufmonats des Passes ab, spätestens mit
dem Zertifikat des Document Signers.

## Schnittstellen des Core

| JSON-RPC | Zweck |
|---|---|
| `certify_key_by_passport(dg1, sod)` | Passbeweis für den eigenen Schlüssel erzeugen (Base64-Eingaben) |
| `get_passport_attestation(contact_id)` | Angaben aus dem Pass eines Kontakts oder des eigenen |
| `send_passport_attestation(chat_id)` | eigenen Passbeweis versteckt senden |
| `remove_passport_attestation()` | eigenen Passbeweis entfernen |

Code: `src/passport.rs` und `src/passport/` (ASN.1, X.509, ECDSA, SOD, MRZ,
Masterliste), Crate `passport-stark` (AIR und Beweis).

## Grenzen

- **Besitz der Chipdaten, nicht des Passes.** Deutsche Reisepässe bieten keine
  „Active Authentication“. Wer die Chipdaten eines Passes einmal ausgelesen
  hat (dazu braucht es Passnummer, Geburts- und Ablaufdatum), kann damit
  Passbeweise für eigene Schlüssel erzeugen. Der Beweis zeigt also nicht, dass
  der Pass bei der Erstellung vorlag oder dem Ersteller gehört. Die
  Beglaubigung durch Governikus ist hier stärker (PIN des Ausweises).
- **Wiedererkennbarkeit.** Die Signatur des Passes ist offen und für jeden Pass
  eindeutig. Zwei Passbeweise desselben Passes lassen sich einander zuordnen,
  und wer die Chipdaten eines Passes kennt (z. B. eine Grenzbehörde), erkennt
  ihn wieder.
- **Zertifikat des Document Signers.** Es verrät grob, wann und von welcher
  Stelle der Pass ausgestellt wurde.
- **Keine Sperrprüfung.** Sperrlisten der Staaten (CRL) werden nicht
  abgefragt; verlorene oder gestohlene Pässe werden nicht erkannt.
- **Name ohne Abgleich.** Der Name aus dem Pass wird angezeigt, aber nicht mit
  dem Namen im Schlüssel oder Profil verglichen.
- **Nur Reisepässe** (Dokumentart `P`, Format TD3), keine Personalausweise.

## Stand der Tests

- Core: STARK (gültige und falsche Aussagen, beschädigte Beweise,
  Sicherheitsniveau), ECDSA/RSA gegen die 609 Zertifikate der Masterliste
  (597 lassen sich mit der eigenen Arithmetik prüfen, bei 12 fehlt das
  Vorgängerzertifikat in der Liste oder es liegt eine nicht unterstützte
  Besonderheit vor), synthetische Pässe des Fantasiestaats „Utopia“
  (ECDSA/Brainpool mit expliziten Parametern, RSA-PSS), Ende-zu-Ende-Test
  zwischen zwei Profilen, Abwehr eines Passbeweises für einen fremden
  Schlüssel.
- App: Eingabeprüfung und Erkennung der MRZ aus Text samt typischer Lesefehler
  (Unit-Tests). **Der Kamera-Scan, das Lesen per NFC und die Dauer der Beweiserzeugung
  auf einem Telefon wurden noch nicht mit einem echten Pass erprobt.**

Die Testpässe entstehen mit `scripts/gen-passport-test-data.py`, die Tabellen
der Kurven und Ländercodes mit `scripts/gen-passport-tables.py` (beide im
Core).
