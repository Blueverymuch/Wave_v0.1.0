# wave

A **Kotlin + Jetpack Compose** Android audio analysis app that captures real-time ambient sound, computes 1-minute rolling statistics, tracks cumulative sound types, and visualizes multi-layer waveform bands on a continuous time stream.

---

## Key Features

- **Real-Time Audio Capture & FFT Analysis (`WaveAudioAnalyzer`)**
    - Captures microphone input via `AudioRecord` (`ENCODING_PCM_FLOAT`, `48,000 Hz` mono) inside a `Dispatchers.Default` background coroutine to prevent UI thread blocking (ANR).
    - Processes a `4096`-sample Hann-windowed FFT (`hopSize = 4096`) to extract RMS `dBFS` levels, dominant frequency (`dominantHz`), and band energy ratios.
- **Sound Type Classification & Cumulative Tracking**
    - Computes per-frame scores across `Hum / 60Hz`, `Tonal / Voice`, `Impact / Transient`, and `Ambient`, along with a primary classification (`primaryType`) and contextual notes (`wittyNote`).
    - Applies consecutive-frame confirmation (`streakCount`) to filter out brief flicker and holds **LAST TYPE** on screen until a new sound type is confirmed.
- **1-Minute Rolling Statistics (`LEVEL` / `DOMINANT`)**
    - Calculates **min / max / avg** values over a rolling 60-second (`60,000 ms`) window for both input level (`dBFS`) and dominant frequency (`Hz`).
- **Multi-Layer Time Stream Graph (`WaveStreamCanvas`)**
    - Renders continuous `Canvas` waveform bands driven by each sound type's score and signal level gain, scrolling toward the live edge (`→ NOW`).
- **Startup Microphone Permission Flow**
    - Declares `RECORD_AUDIO` in `AndroidManifest.xml` and triggers the runtime permission prompt on launch via `LaunchedEffect(Unit)` and `rememberLauncherForActivityResult`.

---

## Project Structure

```text
app/src/main/
├── AndroidManifest.xml                  # Declares RECORD_AUDIO permission and MainActivity
└── java/com/example/wave/
    ├── MainActivity.kt                  # Compose UI, permission launcher, 1m stats, cumulative counts, Canvas stream
    └── WaveAudioAnalyzer.kt             # AudioRecord capture, Hann window + FFT, sound type scoring