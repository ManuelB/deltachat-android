# eid.chat

eid.chat is a messenger in which you know who you are talking to: the OpenPGP key of a profile
can be certified with a government-issued identity document, and contacts see that the name was
checked. On top of that it has a wallet for payments between identified contacts and a chat with
your own AI agent that answers with small user interfaces instead of walls of text.

It is a fork of the [Delta Chat Android client](https://github.com/deltachat/deltachat-android)
and stays compatible with it: messages are end-to-end encrypted and travel over ordinary e-mail
relays. The core library lives in [ManuelB/core](https://github.com/ManuelB/core), a fork of the
[Chatmail Core Library](https://github.com/chatmail/core).

> eid.chat is experimental. The builds on the
> [releases page](https://github.com/ManuelB/deltachat-android/releases) are test builds signed
> with a debug key, not official releases.

<img alt="Contacts" src="docs/images/eidchat/contacts.png" width="230" /> <img alt="Payments" src="docs/images/eidchat/payments.png" width="230" /> <img alt="Finance dashboard rendered in the chat with the AI agent" src="docs/images/eidchat/agent-dashboard.png" width="230" />

The screenshots and recordings show a demo profile with made-up data; the app is shown in German.

## Features

### Verified identity

The key of a profile can be certified in three ways. Contacts only learn that the name was
checked and with which kind of proof; the data of the document stays on the device.

| Proof | How it works |
|---|---|
| German ID card | The online ID function of the Personalausweis; the key is certified by Governikus. The confirmation arrives by e-mail and is taken over into the profile automatically. |
| Passport | The chip of an electronic passport (ICAO 9303) is read with NFC. A zero-knowledge proof binds name and issuing country to the key without revealing the rest. See [docs/passport-certification.md](docs/passport-certification.md). |
| Virginia driver's license or ID | A zero-knowledge proof over the signed barcode on the back of the card. See [docs/identity-proof-driving-license.md](docs/identity-proof-driving-license.md). |

Chats show the level of identification of the contact below their name, and the contact list can
be filtered for verified contacts.

<img alt="Verify identity" src="docs/images/eidchat/identity.png" width="230" />

### Payments

- A wallet on Solana for EURC, with SOL for the network fees.
- Send money to a contact, an address or a scanned QR code; receive with a QR code of your address.
- Before a payment the app finds out automatically who the other side is and where the money goes,
  and warns if the contact is not identified.
  See [docs/payment-identity-exchange.md](docs/payment-identity-exchange.md).
- A history tells whom money was sent to and whom it came from.

### AI agent

The tab "AI Agent" opens the chat with yourself. The agent is a program of your choice that has
access to your own mailbox, reads what you write there and answers. The app sends nothing to
an AI service on its own.

If nobody answers a message within half a minute, the chat offers to ask a language model that
runs on the device, and you can go on chatting with it. That conversation is a screen of its own:
it is neither sent nor synced, and the agent does not see it. The model is Gemini Nano on devices
that come with it (build for Google Play, through
[ML Kit](https://developers.google.com/ml-kit/genai/prompt/android)), otherwise
[Gemma 4](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm), run by
[LiteRT-LM](https://developers.google.com/edge/litert-lm/android). Gemma is not part of the app: it is downloaded
once (2.6 GB) when you ask for it, and needs a 64-bit device with 6 GB of memory.

Answers of the agent may be programs in
[OpenUI Lang](https://www.openui.com/docs/openui-lang/specification). The app renders them in the
message, across the width of the screen:

- **Charts**: bars (grouped, stacked, horizontal), lines, areas, pies and donuts. Tapping a bar,
  point or slice names its value.
- **Scientific charts**: scatter plots, histograms, box plots, bars and lines with the standard
  deviation as error bars, and Sankey diagrams. Models are fitted in the app: trend lines (linear,
  polynomial, exponential, logarithmic, power) with their equation and R², and a normal or
  log-normal distribution or a kernel density over a histogram.
- **Tables**: plain tables, tables of records and pivot tables with totals. Cells may hold tags,
  links and buttons; a table wider than the screen scrolls sideways.
- **Layout**: cards, headers, tabs, accordions, lists, key-value rows, tags, callouts, progress bars.
- **Input**: text fields, selections and checkboxes bound to `$variables` of the program.
- **Buttons** answer the agent with a message: the text given with `@ToAssistant("…")`, otherwise
  `<button id> clicked`, where the id is the name of the statement that defines the button.
- **Links**, also inside texts (`https://…` or `[label](https://…)`), open in the browser after a
  confirmation that shows the address.

| Charts react to taps, tabs switch between charts and tables | Buttons answer the agent, links ask before opening |
|---|---|
| <img alt="Recording: tapping bars, switching tabs, scrolling through charts" src="docs/images/eidchat/agent-dashboard.gif" width="300" /> | <img alt="Recording: opening a link and tapping a button" src="docs/images/eidchat/agent-actions.gif" width="300" /> |

<img alt="Line chart, donut chart and horizontal bars" src="docs/images/eidchat/agent-charts.png" width="230" /> <img alt="Pivot table and table of records" src="docs/images/eidchat/agent-pivot.png" width="230" /> <img alt="An invoice with buttons and a link" src="docs/images/eidchat/agent-invoice.png" width="230" />

<img alt="Scatter plot with fitted lines and a line chart with error bars and a trend" src="docs/images/eidchat/agent-science-fit.png" width="230" /> <img alt="Histogram with a fitted normal distribution and a box plot" src="docs/images/eidchat/agent-science-distribution.png" width="230" /> <img alt="Bars with the standard deviation and a Sankey diagram" src="docs/images/eidchat/agent-science-flow.png" width="230" />

A program is rendered when it is the text of a message, a fenced block of code within the text, or
an attached file whose name ends with `.openui`. This is limited to the chat with yourself:
a program sent by someone else could dress up as something it is not. The page that renders a
program is part of the app, cannot load anything from the network and cannot navigate.

The components and their arguments are described in [docs/openui.md](docs/openui.md);
[docs/examples/household.openui](docs/examples/household.openui) is the dashboard of the
screenshots, [docs/examples/measurements.openui](docs/examples/measurements.openui) shows the
scientific charts.

The rules of the agent (what it is for, a limit per payment and per month, whether it has to ask)
are set in the menu of that chat. They are a description for now: the agent cannot pay on its own
yet.

<img alt="Rules of the agent" src="docs/images/eidchat/agent-rules.png" width="230" />

### More

- **eID-only relays**: a relay can be set to accept only messages signed by a key that is certified
  with an eID or a passport; everything else arriving there is dropped.
- **Quiet classic e-mail**: messages that are not end-to-end encrypted do not cause notifications
  unless this is switched on.
- **Cloud backups**: a backup encrypted with a passphrase can be saved with the file dialog of the
  system, for example to a cloud drive.

## Building

See [BUILDING.md](./BUILDING.md). For general contribution hints, see
[CONTRIBUTING.md](./CONTRIBUTING.md).

## Credits

eid.chat is based on [Delta Chat](https://delta.chat/) for Android. Many of the user interface
classes of Delta Chat were based on the Android Signal messenger when it was ported from the
former Telegram-UI base in 2019; development has diverged in many areas since.

## License

Licensed GPLv3+, see the LICENSE file for details.

## Terms and privacy

The [terms of service](terms-of-service.md) and the [privacy policy](privacy-policy.md) apply to
the builds that are distributed as eid.chat. The app shows both under Settings, in the menu of
the help and where a profile is created; the build copies the two files into the app.

Copyright © Delta Chat contributors.
