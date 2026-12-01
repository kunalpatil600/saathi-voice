# Saathi · साथी

**Control your whole phone with your voice.** Saathi is an Android app for people in India who find smartphones hard. Its voice agent, **Maya**, listens in the user's own language (Hindi, Hinglish, Marathi, Tamil and more) and operates the phone for them: opening apps, calling, sending WhatsApp messages, playing YouTube, navigating, changing settings and reading websites aloud.

> Built for **India Runs on Voice** (Scaler × Wispr) · #BuildForBharat · Theme: Everyday access

<p>
  <a href="https://youtu.be/oVIq9MlzmaQ"><img src="https://img.shields.io/badge/Watch-Demo%20video-FF0000?style=for-the-badge&logo=youtube&logoColor=white" alt="Watch the demo video on YouTube"></a>
  <a href="docs/Saathi-Pitch-Deck.pdf"><img src="https://img.shields.io/badge/Read-Pitch%20deck%20(PDF)-F2731D?style=for-the-badge&logo=adobeacrobatreader&logoColor=white" alt="Read the pitch deck (PDF)"></a>
</p>

[![Saathi demo video](https://img.youtube.com/vi/oVIq9MlzmaQ/hqdefault.jpg)](https://youtu.be/oVIq9MlzmaQ)

- **Demo video:** https://youtu.be/oVIq9MlzmaQ
- **Pitch deck:** [docs/Saathi-Pitch-Deck.pdf](docs/Saathi-Pitch-Deck.pdf)

---

## Quick start (for judges)

Requirements: Docker with Docker Compose. **No keys and no `.env` file are needed.**

```bash
git clone https://github.com/kunalpatil600/saathi-voice-.git
cd saathi-voice-
docker compose up --build
```

Then open **http://localhost:8080**.

The first build downloads Gradle and the dependencies, so it takes a few minutes. The server is ready when the log shows `Responding at http://0.0.0.0:8080`.

### What you will see

- **Status chips** show which parts are ready: server, listening (speech-to-text), Maya's voice and the AI agent.
- **A warning box** appears when an API key is missing. It names the key, says which feature is off, and gives the steps to turn it on. The server log prints the same warning at startup.
- **Try Maya** box: type what a user would say (or click an example) and see Maya's answer and the exact action the phone would perform. It runs on Maya's free layers (instant commands and rules), so it **works without any keys**.

Examples to try: `YouTube pe Hanuman Chalisa chalao` · `WhatsApp kholo` · `Mummy ko phone lagao` · `awaaz badhao` · `neeche scroll karo`

### Turning on voice and the AI agent (optional)

| Key | Turns on | Get it from |
|---|---|---|
| `SARVAM_API_KEY` | Speech-to-text (listening), Maya's voice, translation | dashboard.sarvam.ai |
| `ANTHROPIC_API_KEY` | Maya's AI agent (new tasks on the phone) | console.anthropic.com |

```bash
cp .env.example .env      # then put the keys in .env
docker compose up --build # restart; the warning box disappears and the chips turn green
```

Without these keys the server still starts and the page still works; the affected features say "key not set".

---

## Test it on an Android phone

The web page shows Maya's thinking; the real product is the Android app. To try the full voice experience you need the two API keys above.

### What you need

- An Android phone with **Android 11 or newer**, and a USB cable
- A computer with **JDK 17+**, the **Android SDK** (Android Studio installs it) and `adb`
- The backend running (`docker compose up --build`) with `SARVAM_API_KEY` and `ANTHROPIC_API_KEY` in `.env`

### Steps

1. **Turn on USB debugging on the phone:** Settings → About phone → tap "Build number" 7 times → back to Settings → Developer options → turn on "USB debugging". Connect the phone by USB and allow the prompt on the phone.
2. **Check that the computer sees the phone:**
   ```bash
   adb devices        # your phone should be listed as "device"
   ```
3. **Point the app at your server.** Create `local.properties` in the repository root:
   ```properties
   sdk.dir=/path/to/Android/sdk
   saathi.apiBaseUrl=http://127.0.0.1:8080
   ```
4. **Download the "Hey Maya" wake-word files** (once; they are not kept in git):
   ```bash
   tools/fetch-wake-word.sh
   ```
5. **Build and install the app:**
   ```bash
   ./gradlew :android:installDebug
   ```
6. **Let the phone reach the server over USB:**
   ```bash
   adb reverse tcp:8080 tcp:8080
   ```
   Run this again every time you reconnect the phone.
7. **Create a login** (the password, at least 8 characters, is asked twice):
   ```bash
   docker compose exec backend bin/backend create-user --email you@example.com --name "Your Name"
   ```
8. **Open Saathi on the phone** and log in with that email and password. Allow the microphone, contacts and notification permissions.
9. **Turn on screen access:** Settings → Accessibility → Saathi → On. On Android 13+, if the switch is greyed out, first open App info → Saathi → ⋮ (top right) → "Allow restricted settings", then try again.
10. **Talk to Maya:** say **"Hey Maya"** (or tap the talk button or the floating Maya button), then speak.

### Things to try

| Say | What happens |
|---|---|
| "Open WhatsApp" / "WhatsApp kholo" | Opens WhatsApp |
| "Play Hanuman Chalisa on YouTube" | Searches YouTube and plays the first real video |
| "Make it full screen" / "isko full screen karo" | Acts on the video that is already open |
| "Send Rahul a WhatsApp message that I'm on my way" | Types the message and asks "yes / no" before sending |
| "Awaaz badhao" · "Neeche scroll karo" · "Ruko" | Instant commands: volume, scroll, stop |
| "Open spacex.com careers and read me the first internship" | Opens the site, finds the page and reads it aloud in short |

Maya answers in the language you speak: Hindi, English, Marathi and more.

### If something does not work

- **App says it cannot reach the server:** run `adb reverse tcp:8080 tcp:8080` again and check that http://localhost:8080 opens on the computer.
- **No voice or "key not set":** add the keys to `.env` and restart `docker compose up --build`.
- **Maya does not tap anything:** screen access is off; repeat step 9.
- **Phone and computer on the same Wi-Fi instead of USB:** use `saathi.apiBaseUrl=http://<computer-LAN-IP>:8080` in step 3 and skip step 6.

## What Maya does

- **Wake word "Hey Maya"** on the phone (from any app), a talk button, or a floating Maya button.
- **Speaks the user's language:** she replies in the language the user spoke, in voice and on screen.
- **Any app, any website:** she reads the live screen at every step, so a redesigned app does not break her.
- **Remembers the conversation:** "isko full screen karo", "usko call karo" and "wahi gaana phir lagao" act on what is already open.
- **Shows every step:** a glow around the screen, a fingertip where she taps, and a short spoken line per step.

## How it works

1. **Listen:** the wake word runs on the phone; no audio leaves it until the user speaks to Maya.
2. **Understand:** Sarvam speech-to-text detects the language and transcribes it.
3. **Decide, cheapest path first:**
   - **Instant commands** (scroll, pause, volume, back, stop, yes/no): word lists, no AI, no cost.
   - **Recipes** (send a WhatsApp message, play a YouTube video, call a contact): fixed, tested steps.
   - **Maya's AI agent** for everything else: our agent loop gives the model the screen as compact numbered text and 17 tools (tap, type, scroll, open_app, open_url, read_page, ask_user, …), one action at a time. The model sits behind one interface; the prototype uses Claude Haiku 5.5 (`AGENT_MODEL` to change it).
4. **Act:** the Android accessibility service taps, types and scrolls.
5. **Speak:** Sarvam Bulbul voice, in the user's language.

## Safety and privacy

Enforced **on the phone**, whatever the server asks:

- Money apps (bank, UPI, wallet, trading) are only opened; their screens are never sent to the AI.
- Password, PIN, OTP and card fields are never typed into; Maya points with an arrow and the user types.
- Send, call, delete and pay wait for the user's "haan" on a confirm card. Stop is always on screen.
- Text on screens and web pages is treated as information, never as instructions to Maya.

On the server: no recordings or chat history are stored (the database holds only login accounts; recent context lives in memory for minutes). Provider keys stay on the server and never go into the app or git.

## Repository layout

| Path | What it is |
|---|---|
| `protocol/` | Shared Kotlin wire protocol between app and backend (WebSocket messages, audio frames, safety rules) |
| `backend/` | Kotlin + Ktor server: login, voice sessions, Sarvam speech, quick commands, recipes, Maya's AI agent, the web page |
| `android/` | Saathi Android app (Kotlin + Jetpack Compose): wake word, talk button, screen access, overlay, confirm card |
| `content/apps/` | Short notes about common apps (WhatsApp, YouTube, Chrome…) that Maya's AI agent reads |
| `docker-compose.yml`, `backend/Dockerfile` | One-command start: PostgreSQL + backend on port 8080 |
| `.env.example` | All settings with placeholder values (copy to `.env`) |
| `tools/` | Scripts (`fetch-wake-word.sh`) |
| `docs/` | Pitch deck (`Saathi-Pitch-Deck.pdf`) |

## Troubleshooting

- **Port 8080 already in use:** stop the other program, or change the left side of `ports: - "8080:8080"` in `docker-compose.yml` (for example `"9090:8080"`) and open that port.
- **Warning box "API keys not set":** expected without keys. Add them to `.env` as above, then run `docker compose up --build` again.
- **Start over with a clean database:** `docker compose down -v`.

---

## For developers

### Build and test

Requires JDK 17+ and, for the app, the Android SDK (`local.properties` with `sdk.dir=...`).

```bash
tools/fetch-wake-word.sh   # once: downloads the on-device "Hey Maya" engine and model (not kept in git)
./gradlew :protocol:test :backend:test :android:testDebugUnitTest
./gradlew :android:assembleDebug   # APK: android/build/outputs/apk/debug/android-debug.apk
```

### Run the backend without Docker

1. Start PostgreSQL 13+ and create a database `saathi` (`createdb saathi`). Tables are created automatically (Flyway) on start.
2. Copy `.env.example` to `.env` and fill it in. `./gradlew :backend:run` reads it on every run.
3. Create a login (there is no sign-up page; the password is read from stdin and stored as an Argon2id hash):
   ```bash
   ./gradlew :backend:run --args="create-user --email kamla@example.com --name Kamla"
   ```
4. Start it: `./gradlew :backend:run`, then open http://localhost:8080.

### App backend address

Set `saathi.apiBaseUrl` in `local.properties`: an emulator uses the default `http://10.0.2.2:8080`; a phone on USB uses `http://127.0.0.1:8080` with `adb reverse tcp:8080 tcp:8080`; a phone on the same Wi-Fi uses `http://<computer-LAN-IP>:8080`. Full steps: [Test it on an Android phone](#test-it-on-an-android-phone).

Debug builds allow `http://`; release builds are HTTPS-only.
