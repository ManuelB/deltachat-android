# Spezifikation: Identität und Wallet für Zahlungen automatisch austauschen

Stand: 2026-12-05 · Protokollversion 1

Diese Spezifikation beschreibt, wie die App vor einer Zahlung (EURC auf Solana) automatisch
klärt, **wer** das Gegenüber ist und **wohin** das Geld geht:

1. Die Beglaubigung des eigenen OpenPGP-Schlüssels durch Governikus wird automatisch erkannt,
   sobald die E-Mail von Governikus eintrifft, und in den Schlüssel des Profils übernommen.
2. Fehlen beim Drücken von „Geld senden" oder „Geld anfragen" Angaben über das Gegenüber
   (beglaubigter Schlüssel, Wallet), fragt die App sie automatisch an; die Gegenseite antwortet
   automatisch.
3. Fehlt der Gegenseite etwas, bekommt sie im Chat einen Hinweis, über den sie ihren Schlüssel
   beglaubigen bzw. eine Wallet anlegen kann; danach wird die Antwort automatisch nachgeliefert.
4. Eine Wallet mit eigenem Schlüssel (nicht aus dem OpenPGP-Schlüssel abgeleitet) wird durch eine
   mit dem OpenPGP-Schlüssel signierte Nachricht bestätigt.
5. Für jede Kombination der bekannten Angaben gibt es eine definierte Einstufung mit Warnung.

## 1. Begriffe

| Begriff | Bedeutung |
|---|---|
| OpenPGP-Schlüssel (GPG-Schlüssel) | Schlüssel des Profils bzw. des Kontakts. Ein Kontakt „hat einen Schlüssel", wenn er ein Schlüssel-Kontakt ist, d. h. Nachrichten Ende-zu-Ende-verschlüsselt und mit diesem Schlüssel signiert sind. |
| Beglaubigt | Eine User-ID des Schlüssels trägt eine gültige, nicht abgelaufene und nicht widerrufene Beglaubigung von Governikus (Fingerprint `864E8B951ECFC04AF2BB233E5E5CCCB4A4BF43D7`). Der Name wurde also mit dem Personalausweis bestätigt. |
| Wallet | Solana-Adresse (Ed25519-Schlüssel), an die EURC gesendet wird. |
| Schlüssel-Wallet | Die Wallet, deren Schlüssel der Ed25519-Primärschlüssel des OpenPGP-Schlüssels ist. Sie existiert für jeden Ed25519-OpenPGP-Schlüssel, ohne dass der Kontakt etwas tun muss. |
| Eigene Wallet | Wallet mit einem vom OpenPGP-Schlüssel unabhängigen Schlüssel (neu erzeugt oder importiert). |
| Bestätigte Wallet | Eigene Wallet, für die eine gültige Wallet-Erklärung (Abschnitt 4.3) des Kontakts vorliegt. |
| Unbestätigte Wallet | Wallet, die nur genannt wurde, z. B. als Solana-Pay-Link in einer Nachricht, ohne Wallet-Erklärung. |

## 2. Beglaubigung durch Governikus

### 2.1 Schlüssel für die Beglaubigung vorbereiten

Governikus bestätigt, dass eine User-ID zu einer identifizierten Person gehört, und beglaubigt
daher nur User-IDs mit dem Namen der Person. Vom Core erzeugte Schlüssel haben die User-ID
`<Adresse>` und kein Ablaufdatum. Bevor der öffentliche Schlüssel für Governikus exportiert wird,
bereitet der Core ihn deshalb vor (`prepare_self_key_for_certification`):

- Die User-ID lautet `Name <Adresse>` mit dem **Profilnamen** und der **primären Adresse des
  Profils**. Zeichen, die in User-IDs Kommentar und Adresse begrenzen (`<>()`), werden aus dem Namen
  entfernt. Ist kein Profilname gesetzt oder die Adresse ungültig, bricht der Vorgang mit einem
  Hinweis ab.
- Die neue Selbstsignatur der User-ID setzt den Ablauf des Schlüssels auf **5 Jahre** ab der
  Vorbereitung. Der Unterschlüssel für die Verschlüsselung erhält kein Ablaufdatum, und der
  Schlüssel, den Kontakte per Autocrypt erhalten, läuft weiterhin nicht ab: Chats brechen also nicht
  ab, wenn die Beglaubigung nicht erneuert wird.
- User-IDs, die bereits beglaubigt sind, bleiben erhalten; unbeglaubigte andere User-IDs werden
  entfernt, damit der exportierte Schlüssel genau das zeigt, was beglaubigt werden soll.
- Schlüsselmaterial und Fingerprint ändern sich nicht. Ist der Schlüssel bereits vorbereitet und
  noch mindestens ein halbes Jahr gültig, bleibt er unverändert.
- Die App zeigt vor dem Hochladen User-ID und Ablaufdatum zur Kontrolle an.

### 2.2 Automatische Erkennung der Beglaubigung

Governikus sendet den beglaubigten öffentlichen Schlüssel per E-Mail an die Adresse aus der
User-ID. Der Core erkennt ihn beim Empfang, unabhängig von Absender, Betreff und Sprache:

1. Jede eingehende Nachricht wird nach OpenPGP-Schlüsseln durchsucht:
   - Anhänge vom Typ `application/pgp-keys`,
   - andere Anhänge und Textteile bis 512 KiB, die einen öffentlichen Schlüssel enthalten
     (ASCII-armored `-----BEGIN PGP PUBLIC KEY BLOCK-----` oder binär),
   - Anhänge und Textteile, die eine an den eigenen Schlüssel verschlüsselte OpenPGP-Nachricht
     enthalten (`-----BEGIN PGP MESSAGE-----` oder binär): Sie werden mit dem eigenen Schlüssel
     entschlüsselt und der Klartext wird wie oben durchsucht,
   - der Header `Chat-Key-Certification`.
   PGP/MIME-verschlüsselte E-Mails entschlüsselt der Core ohnehin vorher.
2. Für jeden gefundenen Schlüssel werden die Beglaubigungen vertrauenswürdiger Stellen geprüft
   (Signatur über Primärschlüssel und User-ID, neueste zählt, Widerruf und Ablauf beachtet).
   Beglaubigungen sind selbstbeweisend; es ist egal, wer die E-Mail gesendet hat.
3. Hat der Schlüssel den **Fingerprint des eigenen Schlüssels**, werden die gültigen
   Beglaubigungen an die passenden User-IDs des eigenen Schlüssels angefügt und der Schlüssel wird
   im Profil gespeichert (Tabelle `keypairs`). Es werden ausschließlich geprüfte
   Fremdsignaturen vertrauenswürdiger Stellen übernommen; User-IDs, Unterschlüssel und
   Selbstsignaturen bleiben unverändert. Der private Schlüssel wird nicht verändert.
4. Für fremde Schlüssel wird die Beglaubigung wie bisher in `key_certifications` gespeichert.
5. Der Core meldet die Änderung mit `DC_EVENT_CONTACTS_CHANGED`. Die App stellt daraufhin fest,
   dass das Profil neu beglaubigt ist, und
   - zeigt im Gerätechat die Nachricht „Dein Schlüssel wurde von Governikus beglaubigt",
   - sendet die eigenen Zahlungsdaten an alle Kontakte, deren Anfrage noch offen ist
     (Abschnitt 4.5).

Ab dann trägt jede ausgehende Nachricht die Beglaubigung im Header `Chat-Key-Certification`,
sodass Kontakte sie ohne Zutun erfahren.

Nicht erkannt wird die Beglaubigung, wenn die E-Mail an eine Adresse geht, die das Profil nicht
abruft, oder wenn sie an einen anderen als den Schlüssel des Profils verschlüsselt ist. Dann bleibt
der bisherige Weg: den beglaubigten Schlüssel beim Einrichten des Profils importieren.

## 3. Zustandsmodell

Für eine Zahlung an eine Zieladresse `Z` wird das Gegenüber so eingestuft:

**Schlüssel** (`KeyState`)

- `NONE` – kein Schlüssel-Kontakt (unverschlüsselter Chat)
- `PRESENT` – Schlüssel vorhanden, nicht beglaubigt
- `CERTIFIED` – Schlüssel vorhanden und von Governikus beglaubigt

**Wallet** (`WalletState`)

- `NONE` – keine Adresse bekannt
- `OPENPGP_KEY` – `Z` ist die Schlüssel-Wallet des Kontakts (Solana-Schlüssel = GPG-Schlüssel);
  das Eigentum ist kryptografisch sicher, weil es derselbe Schlüssel ist
- `CONFIRMED` – `Z` ist eine eigene Wallet mit gültiger Wallet-Erklärung; Eigentümer sicher
- `UNCONFIRMED` – `Z` ist bekannt, aber ohne Wallet-Erklärung; Eigentümer unsicher

„Eigentümer sicher" heißt: Die Wallet gehört nachweislich zum OpenPGP-Schlüssel. Ob damit auch die
**Person** bekannt ist, entscheidet allein die Beglaubigung des Schlüssels.

Hat der Kontakt keine Wallet mitgeteilt und einen Ed25519-Schlüssel, wird ersatzweise die
Schlüssel-Wallet als Ziel angeboten (`OPENPGP_KEY`, „nicht mitgeteilt"). Das Geld kann der Kontakt
dort mit seinem Schlüssel abholen.

### 3.1 Tabelle aller Kombinationen

Spalten: **K** = GPG-Schlüssel vorhanden · **B** = GPG-Schlüssel von Governikus beglaubigt ·
**W** = Solana-Schlüssel vorhanden · **=** = Solana-Schlüssel = GPG-Schlüssel (Eigentum sicher) ·
**U** = Solana-Schlüssel vorhanden, Eigentümer unsicher · **S** = Solana-Schlüssel vorhanden,
Eigentümer sicher. Es gilt `S = (=) oder bestätigte eigene Wallet` und `U = W und nicht S`.

| Nr. | K | B | W | = | U | S | Einstufung | Meldung an den Nutzer (sinngemäß) | Automatische Aktion |
|---|---|---|---|---|---|---|---|---|---|
| 1 | – | – | – | – | – | – | **Gesperrt** | Kein Schlüssel und keine Wallet: Der Kontakt ist weder identifiziert noch erreichbar für Zahlungen. Erst Ende-zu-Ende-Verschlüsselung herstellen. | keine (ohne Schlüssel ist keine geprüfte Anfrage möglich) |
| 2 | – | – | ✓ | – | ✓ | – | **Gesperrt** | Wallet genannt, aber die Nachricht ist nicht signiert: Jeder könnte sie gefälscht haben. | keine |
| 3 | ✓ | – | – | – | – | – | **Gesperrt**, bei Ed25519-Schlüssel wie Nr. 4 | Schlüssel vorhanden, aber nicht beglaubigt, und keine Wallet bekannt. | Anfrage `request` |
| 4 | ✓ | – | ✓ | ✓ | – | ✓ | **Warnung** | Wallet gehört sicher zum Schlüssel, aber die Person ist nicht identifiziert (Schlüssel nicht beglaubigt). | Anfrage `request` |
| 5 | ✓ | – | ✓ | – | – | ✓ | **Warnung** | Wallet ist vom Schlüssel bestätigt, aber die Person ist nicht identifiziert. | Anfrage `request` |
| 6 | ✓ | – | ✓ | – | ✓ | – | **Warnung (stark)** | Weder ist die Person identifiziert noch ist bestätigt, dass ihr die Wallet gehört. | Anfrage `request` |
| 7 | ✓ | ✓ | – | – | – | – | **Gesperrt**, bei Ed25519-Schlüssel wie Nr. 8 mit Hinweis | Person identifiziert, aber keine Wallet bekannt. | Anfrage `request` |
| 8 | ✓ | ✓ | ✓ | ✓ | – | ✓ | **OK** (Hinweis, falls die Wallet nicht mitgeteilt wurde: Geld muss mit dem Schlüssel abgeholt werden) | Person identifiziert, Wallet gehört sicher zum beglaubigten Schlüssel. | Anfrage nur, falls die Wallet nicht mitgeteilt wurde |
| 9 | ✓ | ✓ | ✓ | – | – | ✓ | **OK** (Optimalfall) | Person identifiziert, eigene Wallet bestätigt. | keine |
| 10 | ✓ | ✓ | ✓ | – | ✓ | – | **Warnung** | Solana-Wallet vorhanden, aber nicht korrekt identifiziert: Die Person ist identifiziert, hat aber nicht bestätigt, dass ihr diese Wallet gehört. | Anfrage `request` |

Alle übrigen der 64 rechnerischen Kombinationen sind unmöglich: `B` setzt `K` voraus; `=`, `U` und
`S` setzen `W` voraus; `=` und `S` setzen `K` voraus; `=` impliziert `S`; `U` und `S` schließen
sich aus und eines von beiden gilt, sobald `W` gilt.

Einstufungen:

- **OK** – Zahlung ohne Warnung.
- **Hinweis** – Zahlung möglich, Information im Bestätigungsdialog.
- **Warnung** – Zahlung möglich; vorher erscheint ein Dialog mit der Warnung, der mit
  „Trotzdem fortfahren" bestätigt werden muss, und die Warnung steht im Bestätigungsdialog.
- **Gesperrt** – keine Zahlung; der Dialog erklärt, was fehlt und was automatisch angefragt wurde.

### 3.2 Eigener Zustand

| Eigener Schlüssel beglaubigt | Eigene Wallet | Geld senden | Geld anfragen |
|---|---|---|---|
| ✓ | ✓ | möglich | möglich |
| – | ✓ | möglich | möglich, mit Warnung: Das Gegenüber sieht dich als „nicht identifiziert"; Angebot, den Schlüssel zu beglaubigen |
| ✓ / – | – | gesperrt: erst Wallet anlegen | gesperrt: erst Wallet anlegen |

Eine Wallet kann auch ohne beglaubigten Schlüssel angelegt werden; die Wallet-Ansicht weist dann
auf die fehlende Beglaubigung hin und bietet sie an. Beim Start der App und bei jeder Änderung wird
der eigene Zustand festgehalten, damit eine neu eintreffende Beglaubigung erkannt wird.

Geld anfragen ist außerdem nur in Ende-zu-Ende-verschlüsselten Chats möglich, weil die Anfrage
sonst nicht prüfbar wäre.

## 4. Protokoll zum Austausch der Zahlungsdaten

### 4.1 Transport

Zahlungsdaten werden als **versteckte Nachrichten** im 1:1-Chat übertragen:

- Die Nachricht trägt den geschützten Header `Chat-Payment-Info: 1` und wird nur
  Ende-zu-Ende-verschlüsselt und signiert gesendet (der Core verweigert das Senden in
  unverschlüsselten Chats).
- Der Empfänger speichert sie versteckt (nicht im Chat sichtbar, keine Benachrichtigung) und meldet
  der App `DC_EVENT_INCOMING_PAYMENT_INFO` (2700) mit Chat-ID und Nachrichten-ID. Trägt die
  Nachricht den Header, ist aber nicht verschlüsselt und signiert, bleibt sie versteckt und wird
  nicht verarbeitet.
- Der Text der Nachricht besteht aus einer Erklärung für Menschen und einer Zeile mit einem
  `dcpay:`-Link. Apps ohne diese Funktion zeigen den Text als gewöhnliche Nachricht an.
- Jede ausgehende Nachricht eines beglaubigten Profils trägt `Chat-Key-Certification`; die
  Beglaubigung reist also mit jeder Protokollnachricht mit.

### 4.2 Nachrichten

```
dcpay:request?v=1&id=<ID>&key=<FPR>&cert=<0|1>[&wallet=<ADRESSE>&sig=<SIGNATUR>]
dcpay:info?v=1[&re=<ID>]&key=<FPR>&cert=<0|1>[&wallet=<ADRESSE>&sig=<SIGNATUR>]
```

| Parameter | Bedeutung |
|---|---|
| `v` | Protokollversion, hier `1`. Unbekannte Versionen werden ignoriert. |
| `id` | Zufällige Kennung der Anfrage (16 Hex-Zeichen). |
| `re` | Kennung der Anfrage, auf die geantwortet wird; fehlt bei unaufgeforderten Mitteilungen. |
| `key` | Fingerprint des OpenPGP-Schlüssels des Absenders (40 Hex-Zeichen, Großbuchstaben). |
| `cert` | `1`, wenn der Absender seinen Schlüssel für beglaubigt hält. Nur informativ: Der Empfänger prüft die Beglaubigung selbst. |
| `wallet` | Wallet-Adresse des Absenders (Base58). Fehlt, wenn er keine hat. |
| `sig` | Signatur des Wallet-Schlüssels über die Wallet-Erklärung (Base58, 64 Bytes). Pflicht, wenn `wallet` angegeben ist. |

- `request` bedeutet: „Das sind meine Daten, bitte sende mir deine." Sie enthält immer auch die
  Daten des Anfragenden, sodass ein Austausch beide Seiten auf Stand bringt.
- `info` teilt die eigenen Daten mit und löst nie eine Antwort aus (keine Schleifen).

### 4.3 Wallet-Erklärung

Die Wallet-Erklärung bindet Wallet und OpenPGP-Schlüssel **in beide Richtungen**:

1. **OpenPGP-Signatur:** Die Protokollnachricht ist mit dem OpenPGP-Schlüssel des Absenders
   signiert (Ende-zu-Ende-verschlüsselte Nachricht eines Schlüssel-Kontakts). Damit erklärt der
   Inhaber des – idealerweise von Governikus beglaubigten – Schlüssels: „Diese Wallet gehört mir."
2. **Wallet-Signatur:** `sig` ist die Ed25519-Signatur des Wallet-Schlüssels über die Bytes

   ```
   0xFF "deltachat-wallet-binding-v1" 0x0A <FPR> 0x0A <ADRESSE>
   ```

   Damit beweist der Absender, dass er den Wallet-Schlüssel besitzt, und kann keine fremde Wallet
   als seine ausgeben. Das führende Byte `0xFF` stellt sicher, dass die signierten Bytes nie eine
   gültige Solana-Transaktion sind.

Ist die Wallet die Schlüssel-Wallet, sind beide Schlüssel identisch; die Erklärung wird trotzdem
gesendet, damit der Empfänger weiß, dass die Wallet benutzt wird (kein Abholen nötig).

### 4.4 Prüfung beim Empfänger

Eine Protokollnachricht wird nur verarbeitet, wenn alle Bedingungen erfüllt sind; sonst wird sie
stillschweigend ignoriert:

1. Sie ist eingehend, versteckt eingetroffen (`DC_EVENT_INCOMING_PAYMENT_INFO`) und vom Core als
   verschlüsselt und signiert markiert.
2. Der Absender ist ein Schlüssel-Kontakt und nicht blockiert.
3. `v=1`, und `key` ist der Fingerprint des Schlüssels des Absenders.
4. Ist `wallet` angegeben: Die Adresse ist ein gültiger Ed25519-Punkt und `sig` ist gültig. Sonst
   wird die gesamte Nachricht verworfen.

Danach:

- `wallet` angegeben → als Wallet des Kontakts speichern mit Nachweis `confirmed`.
- `wallet` fehlt → eine gespeicherte Wallet des Kontakts wird entfernt (er hat keine mehr).
- Ob der Kontakt beglaubigt ist, wird nie aus `cert` gelesen, sondern aus den vom Core geprüften
  Beglaubigungen (`dc_contact_get_key_certifiers`).
- War eine eigene Anfrage offen oder hat sich die Einstufung des Kontakts gegenüber der zuletzt
  gemeldeten geändert (z. B. weil er seinen Schlüssel inzwischen beglaubigen ließ), erscheint im
  Chat ein Hinweis mit dem Ergebnis: „Zahlungsdaten von Anna erhalten." gefolgt von der Meldung
  aus der Tabelle in 3.1. Antippen zeigt den Zahlungsstatus. Daten, die ein Kontakt erstmals von
  sich aus mitteilt, werden ohne Hinweis gespeichert.

### 4.5 Verhalten des Antwortenden

Auf eine gültige `request`:

1. Chats, die noch Kontaktanfragen sind, werden nicht beantwortet (die Wallet-Adresse wird nur
   akzeptierten Kontakten mitgeteilt). Die Anfrage wird vorgemerkt und beantwortet, sobald der
   Nutzer in diesem Chat selbst „Geld senden" oder „Geld anfragen" wählt.
2. Sonst wird sofort `info` mit `re=<ID>` gesendet, höchstens eine Antwort pro Kontakt je
   60 Sekunden.
3. Fehlt dem Antwortenden die Beglaubigung oder die Wallet, dann
   - enthält die Antwort `cert=0` bzw. keine `wallet`,
   - wird die Anfrage vorgemerkt,
   - erscheint im Chat ein antippbarer Hinweis, höchstens einmal pro Tag und Chat:
     „Anna möchte Geld mit dir austauschen. Dein Schlüssel ist noch nicht beglaubigt. Tippe hier,
     um ihn mit dem Personalausweis beglaubigen zu lassen." bzw. „… Du hast noch keine Wallet.
     Tippe hier, um eine anzulegen." Antippen öffnet den Zahlungsstatus mit den Schaltflächen
     „Schlüssel mit Personalausweis beglaubigen" (startet den Ablauf mit pgp.governikus.de) und
     „Wallet öffnen".
4. Ändert sich der eigene Zustand (Beglaubigung erkannt nach Abschnitt 2, Wallet angelegt,
   importiert oder entfernt), wird `info` automatisch an alle Kontakte mit vorgemerkter Anfrage und
   an alle Kontakte gesendet, denen früher andere Daten mitgeteilt wurden. Vormerkungen werden
   gelöscht, sobald Beglaubigung und Wallet vorhanden sind.

### 4.6 Verhalten des Anfragenden

Beim Drücken von „Geld senden" oder „Geld anfragen" in einem verschlüsselten 1:1-Chat:

1. Das Gegenüber wird nach Abschnitt 3 eingestuft.
2. Ist die Einstufung nicht optimal (nicht beglaubigt, keine mitgeteilte Wallet oder Wallet
   unbestätigt), wird automatisch `request` gesendet, höchstens einmal je 10 Minuten pro Kontakt.
3. Ist die Einstufung optimal, kennt das Gegenüber aber die aktuellen eigenen Daten noch nicht,
   wird `info` gesendet. So kann der Empfänger einer Zahlungsanforderung deren Wallet prüfen.
4. Der Nutzer sieht je nach Einstufung den Betragsdialog (OK), eine Warnung mit „Trotzdem
   fortfahren" oder die Erklärung, warum die Zahlung noch nicht möglich ist und dass die Daten
   angefragt wurden. Trifft die Antwort ein, erscheint der Hinweis aus 4.4 im Chat.
5. Die Einstufung darf nicht veralten: Nach einer gerade gesendeten Anfrage wartet die App bis zu
   6 Sekunden auf die Antwort und stuft dann neu ein, damit niemand vor etwas gewarnt wird, das
   das Gegenüber gerade mitteilt. Unmittelbar vor der Bestätigung der Zahlung wird noch einmal neu
   eingestuft; Zieladresse und Warnung entsprechen damit dem aktuellen Stand, auch wenn die Daten
   erst während der Eingabe des Betrags eingetroffen sind.
6. Im Chat steht je Kontakt nur der aktuelle Hinweis „Zahlungsdaten erhalten": Ein neuer Hinweis
   ersetzt den vorherigen. Sonst stünde z. B. „hat noch keine Wallet mitgeteilt" neben „hat
   bestätigt, dass die Wallet ihr gehört", wenn das Gegenüber direkt nach der ersten Antwort eine
   Wallet anlegt.

### 4.7 Zahlungsanforderungen (Solana-Pay-Links)

Zahlungsanforderungen bleiben sichtbare Nachrichten mit einem `solana:`-Link. Beim Antippen wird
die Adresse aus dem Link als Zieladresse `Z` nach Abschnitt 3 eingestuft:

- gleich der bestätigten Wallet des Kontakts → `CONFIRMED`
- gleich seiner Schlüssel-Wallet → `OPENPGP_KEY`
- sonst → `UNCONFIRMED`; die App fragt automatisch die Zahlungsdaten an.

Eine Adresse aus einem Link ersetzt nie eine bestätigte Wallet. Ist für den Kontakt noch keine
Wallet gespeichert und war die Nachricht signiert, wird die Adresse als `claimed` (unbestätigt)
gespeichert. Anforderungen in nicht signierten Nachrichten können nicht bezahlt werden (Nr. 2).

Das Wallet-Symbol in der Kontaktliste erscheint nur für bestätigte Wallets.

### 4.8 Netzwerk und Kosten einer Zahlung

Standard ist **Solana Mainnet** (echtes Geld); Devnet (Spielgeld) gilt nur, wenn es in der Wallet
ausdrücklich gewählt wurde (`ui.solana.network = devnet`).

Eine Wallet, die zum ersten Mal Geld erhält, braucht mehr als die EURC:

- ein EURC-Konto (Token-Konto), für das eine Hinterlegung nötig ist, und
- eigenes SOL: Ohne SOL existiert die Wallet für das Netzwerk nicht und kann keine Gebühr
  bezahlen, um das erhaltene Geld weiterzusenden. Das Netzwerk nimmt SOL für eine neue Wallet nur
  an, wenn es mindestens das Mindestguthaben eines Kontos ist.

Der Sender richtet die Wallet deshalb in derselben Transaktion ein:

| Posten | Wann | Höhe |
|---|---|---|
| Netzwerkgebühr | immer | 5000 Lamports |
| Hinterlegung EURC-Konto | Empfänger hat kein EURC-Konto | Mindestguthaben für 165 Bytes |
| Startguthaben in SOL | Empfänger hat kein EURC-Konto oder kein SOL, und weniger als das Ziel | Auffüllen auf Mindestguthaben einer Wallet + 100 000 Lamports (20 Gebühren) |

Die Mindestguthaben werden beim Netzwerk erfragt (Dezember 2026: 0,00065024 SOL für eine Wallet,
0,00148844 SOL für ein EURC-Konto). Die Kosten stehen im Bestätigungsdialog; reicht das SOL des
Senders nicht für Kosten plus eigenes Mindestguthaben, wird nicht gesendet. Die Nachricht im Chat
nennt das mitgesendete Startguthaben.

## 5. Speicherung

Alle Angaben liegen als `ui.`-Konfigurationswerte in der Datenbank des Profils und sind damit Teil
der Backups.

| Schlüssel | Inhalt |
|---|---|
| `ui.solana.contact_wallet.<Kontakt>` | Wallet-Adresse des Kontakts |
| `ui.solana.contact_wallet_proof.<Kontakt>` | `confirmed` oder `claimed`; fehlt der Wert, gilt `claimed` |
| `ui.payments.requested.<Kontakt>` | Kennung und Zeitpunkt der letzten eigenen Anfrage |
| `ui.payments.pending.<Kontakt>` | Kennung einer vorgemerkten Anfrage des Kontakts |
| `ui.payments.pending_contacts` | Liste der Kontakte mit vorgemerkter Anfrage |
| `ui.payments.informed.<Kontakt>` | Zuletzt mitgeteilte eigene Daten (`cert`/Wallet) |
| `ui.payments.informed_contacts` | Liste der Kontakte, denen eigene Daten mitgeteilt wurden |
| `ui.payments.partner_state.<Kontakt>` | Zuletzt festgestellte Einstufung, um Änderungen zu melden |
| `ui.payments.status_notice.<Kontakt>` | Nachrichten-ID des aktuellen Hinweises „Zahlungsdaten erhalten", der vom nächsten ersetzt wird |
| `ui.payments.notice_time.<Kontakt>` | Zeitpunkt des letzten Hinweises „… fehlt dir" |
| `ui.payments.answered_time.<Kontakt>` | Zeitpunkt der letzten Antwort an den Kontakt |
| `ui.payments.last_info_time.<Kontakt>` | Sendezeitpunkt der zuletzt verarbeiteten Protokollnachricht |
| `ui.payments.self_state` | Zuletzt festgestellter eigener Zustand (`cert`/Wallet) |

## 6. Sicherheit und Datenschutz

- **Fälschung:** Protokollnachrichten zählen nur, wenn der Core sie entschlüsselt und die Signatur
  mit dem Schlüssel des Schlüssel-Kontakts geprüft hat. `key` muss zu diesem Schlüssel passen.
- **Fremde Wallet ausgeben:** verhindert die Wallet-Signatur.
- **Wiedereinspielen:** Eine alte, echte `info` könnte höchstens eine frühere Wallet desselben
  Kontakts wieder eintragen; Geld ginge weiterhin an eine Wallet, deren Schlüssel der Kontakt
  nachweislich besaß. Die Reihenfolge wird über den Sendezeitpunkt der Nachricht gewahrt: Ältere
  Nachrichten als die zuletzt verarbeitete werden ignoriert.
- **Beglaubigung:** wird nie geglaubt, sondern immer lokal gegen den Governikus-Schlüssel geprüft.
- **Datenschutz:** Die Wallet-Adresse macht Kontostand und Zahlungen öffentlich einsehbar. Sie wird
  deshalb nur verschlüsselt und nur an akzeptierte Kontakte gesendet, nie an Kontaktanfragen oder
  blockierte Kontakte.
- **Schleifen und Fluten:** `info` löst nie eine Antwort aus; Antworten und Anfragen sind pro
  Kontakt zeitlich begrenzt.
- **Mehrere Geräte:** Kopien eigener Protokollnachrichten bleiben versteckt und werden nicht
  verarbeitet. Jedes Gerät des Profils beantwortet Anfragen selbst; die Antworten sind
  inhaltsgleich.

## 7. Umsetzung

| Teil | Ort |
|---|---|
| Beglaubigung erkennen und in den eigenen Schlüssel übernehmen | Core: `src/key_certification.rs`, `src/mimeparser.rs` |
| Versteckte Protokollnachrichten, Ereignis, Hinweise im Chat | Core: `src/payment_info.rs`, `src/mimefactory.rs`, `src/receive_imf.rs` |
| Nachrichtenformat und Wallet-Erklärung | App: `payments/PaymentInfoMessage.java`, `payments/WalletBinding.java` |
| Zustandsmodell und Tabelle | App: `payments/PartnerStatus.java` |
| Anfrage/Antwort, Vormerkungen, Erkennung des eigenen Zustands | App: `payments/PaymentIdentityExchange.java` |
| Dialoge und Warnungen | App: `payments/PaymentFlows.java` |
| Tests | Core: `key_certification`, `payment_info`; App: `PaymentsTest`, `PaymentIdentityTest` |
