# Privacy Policy of eid.chat

Last updated: 9 December 2026

This policy explains which personal data is processed when you use the eid.chat app for Android
("the app"), who processes it and which rights you have.

## 1. Who is responsible

The app is published by

service health erx GmbH\
Achenseeweg 50\
12209 Berlin\
Germany

E-mail: info@service-health.de\
Phone: +49 173 632 2621\
Managing directors: Manuel Blechschmidt, David Matthaei\
Commercial register: Amtsgericht Berlin (Charlottenburg), HRB 214370

("we"). We are the controller in the sense of the General Data Protection Regulation (GDPR) for
the processing described in section 3. Everything else described here happens on your device or
at the third parties named in the section concerned. You reach our data protection officer at the
address above (please add "Datenschutzbeauftragter") or by e-mail with the subject "Datenschutz".

## 2. The short version

- You do not open an account with us. The app has no central server of ours that stores your
  messages, contacts, identity documents, wallet keys or payments.
- Your profile, chats, keys and wallet are stored on your device.
- Messages are end-to-end encrypted and travel over e-mail relays that you choose.
- The app contains no advertising, no trackers and no analytics.
- If you ask a language model in the app, it is Gemini Nano or Gemma 4 running on your device.
  What you write to it stays on the device (section 9).
- The data of an identity document stays on your device. Contacts learn only your name, the kind
  of proof and the few details listed in section 5.
- Payments are made on a public blockchain. What is written there is public and cannot be deleted
  by anyone, including us.
- Some functions use services of third parties (sections 5 to 10). These third parties are
  responsible for what they do with the data they receive.

## 3. Data that we process ourselves

**Contact.** If you write to us by e-mail, phone or over the issue tracker of the project, we
process your message, your contact details and what we answer, in order to handle your request
(Art. 6 (1) (b) and (f) GDPR). We delete the correspondence when it is no longer needed, unless
the law obliges us to keep it longer; business letters must be kept for six years in Germany.

**Use of the app.** When you use the app, we do not receive personal data about you. We do not
receive crash reports, usage statistics, device identifiers or your IP address from the app.

## 4. Data on your device

The app stores the following on your device, in the database of your profile:

- your profile: name, picture, status text and the address on the relay,
- your contacts, chats, messages and attachments,
- your OpenPGP key and the keys and certifications of your contacts,
- your wallet: its secret key, the wallet addresses your contacts told you and the history that
  the app shows,
- the rules you set for your AI agent,
- your conversation with the language model on your device,
- your settings.

You can delete all of it by deleting the profile in the app or by uninstalling the app. A backup
that you create contains the profile including the secret keys. It is encrypted with your
passphrase and saved where you choose; if you choose a cloud drive, its provider stores the file.

## 5. Messages and relays

Messages are sent as e-mails over one or several relays. A relay is an e-mail server. You choose
it when you create the profile and can change it later. The operator of the relay is responsible
for the data on the relay, and its privacy policy applies.

A relay processes what it needs to deliver e-mail: the addresses of sender and recipients, time
and size of the messages, your IP address and the messages themselves until your devices have
fetched them. Messages to contacts with a key are end-to-end encrypted; the relay cannot read
their content, subject or attachments. Messages to contacts without a key are classic e-mail and
are not end-to-end encrypted.

What you send reaches the people you send it to, together with your name, picture, address and
public key. Messages also carry the certification of your key (section 6).

**Calls** are set up between the devices with WebRTC. The other side, and a server of the relay
that forwards the call if a direct connection is not possible, learn your IP address.

**Location** is read only while you share your location in a chat, and is sent to the members of
that chat.

## 6. Proof of identity

A proof of identity binds your name to your OpenPGP key. It is voluntary. We do not receive your
identity document or data from it.

**German ID card (Governikus).** You upload your public key, which contains your name and your
address on the relay, to the service of Governikus GmbH & Co. KG at pgp.governikus.de and
identify yourself there with the online ID function of your ID card, using the AusweisApp.
Governikus compares the name and sends the certified key to your address by e-mail. Governikus is
responsible for this processing; its privacy policy applies. The app recognises the e-mail and
adds the certification to your key.

**Passport.** The app scans the machine-readable zone with the camera and reads the chip with
NFC. From this it creates a proof on your device. The proof contains the type of document, the
issuing state, your name, year and month of expiry and the signature and certificate with which
the state signed the passport. It does not reveal the passport number, date of birth, sex,
nationality or photo. In the build for Google Play, the text of the machine-readable zone is
recognised on the device with Google ML Kit, a component of Google Play services; Google may
collect technical data about the use of this component as described in its terms.

**Driver's license or ID card of Virginia.** The app scans the barcode on the back of the card
with the camera and creates a proof on your device. The proof contains the issuer (Virginia),
your family name, first given name and the date of expiry. The barcode is neither stored nor
sent; address, date of birth and customer number stay secret.

**Who sees the proof.** The certification or proof becomes part of your public key and is sent
with your messages. Your contacts, and anyone who receives your public key, can therefore see
your name, the kind of proof and the details named above.

The legal basis is your consent (Art. 6 (1) (a) GDPR), which you give by starting the proof. A
proof that contacts already received cannot be called back from their devices.

## 7. Wallet and payments

The wallet is non-custodial: its secret key is created or imported on your device and stays
there. We have no access to your wallet, your balance or your payments and cannot restore a lost
key.

**Public blockchain.** Payments are transactions on the Solana blockchain. Sender address,
recipient address, amount, token and time are public, are stored permanently by the computers of
that network all over the world and cannot be changed or deleted. Anyone who knows that an
address belongs to you can see its balance and all its payments.

**Network access.** To show balances and history and to send payments, the app talks to nodes of
the Solana network. By default these are api.mainnet-beta.solana.com (the public node of the
Solana Foundation) and solana-rpc.publicnode.com (PublicNode); you can enter another node in the
settings of the wallet.
The operator of a node receives your IP address, your wallet address and the transactions you
send, and is responsible for this processing. Nodes may be located outside the European Union.

**Exchange with contacts.** Before a payment, the app automatically asks the other side for the
certification of its key and for its wallet address, and answers such requests of your contacts
automatically with yours. A wallet with a key of its own is confirmed by a statement signed with
your OpenPGP key. This exchange happens in end-to-end encrypted messages between you and the
contact.

**Links.** When you open a transaction or an address in a block explorer, the app opens the
website of the explorer in your browser.

## 8. Buying and selling digital assets

Where the app offers to buy digital assets for money or to sell them for money, this service is
not provided by us but by an independent payment or crypto-asset service provider ("exchange
provider"). Which exchange providers are offered can differ by country and can change. Before you
are handed over, the app names the exchange provider and links to its terms and its privacy
policy.

When you choose an exchange provider, the app opens its page and passes on your wallet address and
the asset and amount you selected. Nothing is passed on before you choose. The exchange provider
then also receives the data every website receives, such as your IP address and technical data of
your device. Everything else you enter directly with the exchange provider: contact details,
identity documents for the checks it is obliged to make, and payment details.

The exchange provider is the controller for this processing; its privacy policy applies and your
rights concerning this data are exercised against it. It may be located, or process data, outside
the European Economic Area. We do not receive your identity documents, card or bank details from
the exchange provider.

## 9. Other functions

**AI agent.** The agent is a program that you choose and to which you give access to your
mailbox. It can read what arrives in the chat with yourself. Whoever operates that program is
responsible for what it does with the messages. The app itself sends nothing to an AI service; the
only language models it uses run on your device, see the next paragraph.

**Language model on your device.** If no agent answers a message, the app offers to ask a language
model that runs on your device. What you write to it and what it answers is not sent anywhere; the
conversation is stored in the database of your profile until you delete it. Which model it is
depends on the device: Gemini Nano, which is part of the system of some devices and is run by a
system service of Google on the device (only in the build for Google Play), or otherwise Gemma 4,
which the app runs itself. The app does not contain Gemma 4. If you choose to download it, the app
fetches the file (2.6 GB) with the download service of Android from huggingface.co, operated by
Hugging Face, Inc. in the United States. Hugging Face learns your IP address and the technical
data of the request, as with any download, but nothing about you or your messages.

**Notifications.** In the build for Google Play, the app asks Firebase Cloud Messaging of Google
for a token and gives it to your relay, so that the relay can wake the app when a message
arrives. The wake-up signal contains no content of messages. Google processes the token and
technical data of the device, possibly in the United States; Google is certified under the
EU-U.S. Data Privacy Framework. Builds without Google services do not use this.

**Statistics.** The app inherits from Delta Chat a setting to send anonymous statistics about the
use of the app. It is switched off unless you switch it on. If you do, the statistics go to the
Delta Chat project as described in the app, not to us.

**Apps in chats.** Small apps attached to messages (webxdc) and the programs your agent sends
(OpenUI) run inside the app without access to the internet. A link in such a program opens in your
browser only after you confirmed it.

**Permissions.** The app asks for a permission when a function needs it: camera (QR codes,
identity documents, photos, video calls), microphone (voice messages, calls), NFC (passport),
location (sharing your location), photos and videos (attachments), notifications, and nearby
devices (audio devices in calls). You can refuse or withdraw each of them in the settings of your
device.

## 10. Download

The app and its source code are offered on GitHub. When you visit the project there or download a
build, GitHub, Inc. processes your IP address and technical data of your browser, possibly in the
United States, as described in the privacy statement of GitHub. If you install the app from an
app store, the operator of the store processes the data needed for this.

## 11. Legal bases, recipients and transfers

We process data to provide the app to you under the [terms of service](terms-of-service.md)
(Art. 6 (1) (b) GDPR), with your consent where you start a voluntary function or grant a
permission (Art. 6 (1) (a) GDPR), to answer requests and to protect the app against abuse
(Art. 6 (1) (f) GDPR), and where the law obliges us to (Art. 6 (1) (c) GDPR).

We do not sell personal data and do not pass it on for advertising. Data reaches the third
parties named in sections 5 to 10 only when you use the function concerned. Some of them process
data outside the European Economic Area; a public blockchain is by its nature stored worldwide.

There is no automated decision-making and no profiling by us.

## 12. Your rights

You have the right to access the data we hold about you, to have it corrected or deleted, to have
its processing restricted, to receive it in a portable format and to object to processing that is
based on legitimate interests. A consent can be withdrawn at any time for the future. To exercise
these rights, write to the address in section 1.

Because we do not hold your messages, keys, proofs or wallet, we cannot access, correct or delete
them for you; you do this in the app. Data on a relay, with Governikus, with an exchange provider
or with another third party is handled by that party. Data on the blockchain
cannot be deleted.

You can complain to a data protection authority. The authority responsible for us is the Berliner
Beauftragte für Datenschutz und Informationsfreiheit (www.datenschutz-berlin.de).

## 13. Age

The app is intended for adults. We do not knowingly process data of persons under 18.

## 14. Changes

We update this policy when the app or the law changes. The current version and all earlier
versions are in the
[repository of the project](https://github.com/ManuelB/deltachat-android/commits/main/privacy-policy.md).
The app contains the version that was current when your build was made.
