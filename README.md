<div align="center">

<img src="docs/cover.png" alt="Local AI: a private assistant that runs on your phone, not in the cloud" width="100%">

# Local AI

**A private AI assistant that runs on your Android phone.**<br>
Chat or talk out loud. No account, no subscription, no cloud AI.

**[⬇ Download the APK](https://github.com/marcofb03/local-ai/releases/latest/download/local-ai.apk)** · Android 10 or newer, recent phone

</div>

## What it does

- 💬 **Chat** with an AI model that runs on the phone itself
- 🎙️ **Talk hands-free**, even with the screen locked
- 🧠 **Choose your model:** small and fast, or larger and smarter
- 🌍 **English and Italian**, with 11 voices
- 🌐 **Web search** when you want fresh information (can be turned off)
- 📁 **Notes and files** in one dedicated folder (off by default)
- ✈️ **Works offline** once the models are downloaded

<div align="center">

| 1. Download models | 2. Choose a model | 3. Chat |
|:---:|:---:|:---:|
| <img src="docs/downloads.webp" width="240" alt="Settings with the list of models to download"> | <img src="docs/models.webp" width="240" alt="The menu for switching between models"> | <img src="docs/chat.webp" width="240" alt="A chat answering a cheesecake question in airplane mode"> |

</div>

## Get started

1. **Download** [`local-ai.apk`](https://github.com/marcofb03/local-ai/releases/latest/download/local-ai.apk) on your phone and open it. Android will ask you to allow installs from your browser, because the app is not on the Play Store.
2. **Download a model.** Settings opens the first time you start the app. Under **Brains**, tap **Download**. *LFM3 1.7B* is a good first choice. Use Wi-Fi.
3. **Chat.** Go back and type a message. If you downloaded several models, tap the model name at the top to switch.

**To talk instead of typing,** also download both items under **Listening** and one **Speaking voice** (about 0.7 GB in total), then tap the microphone.

## Models

| Model | Download | Good for |
|---|---|---|
| **LFM3 1.7B** | 1.05 GB | Speed and voice. Start here. |
| **K2 Horizon Lite** | 2.5 GB | Smarter answers with less memory |
| **K2 Horizon 3.7B** | 3.2 GB | The best answers, but slower |
| LFM3 1.7B Uncensored | 1.1 GB | LFM3 modified by the community to refuse less |
| K2 Horizon Uncensored | 2.9 GB | K2 modified by the community to refuse less |

Models come from [Hugging Face](https://huggingface.co) and can be deleted at any time in Settings.

## What you need

- Android 10 or newer on a recent phone. The AI engine is built for newer ARM chips (with `i8mm` support) and will not run on many older ones.
- Free memory (RAM) a little larger than the model: about 2 GB for LFM3, 4 GB for K2 Horizon. The app warns you if it is tight.
- 1 to 4 GB of free storage

Developed and tested on a Pixel 8a. Speed on other phones will vary.

## Privacy

The AI, speech recognition and voices all run on the phone, and conversations are saved only there. The app has no account, ads or analytics.

It goes online for two things:

- **Downloads** of models and voices, from Hugging Face and GitHub.
- **Web search**, which is on by default. When the AI decides to search, the search words go to DuckDuckGo (or to Google, if you add your own key) and it may open the pages it finds. Turn it off under **Settings → Web search**.

Small models make mistakes. Check anything important.

## How it works

```
microphone → Silero VAD → Whisper → language model → Piper or Kokoro → speaker
             (speech?)    (to text)   (llama.cpp)      (to voice)
```

The app is written in Kotlin with Jetpack Compose. It runs [llama.cpp](https://github.com/ggml-org/llama.cpp) as a local server on the phone, and uses [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) for speech.

<details>
<summary><b>Build it yourself</b></summary>

Fork the repository and run the **build-apk** workflow from the Actions tab. The APK appears at the bottom of the finished run. Without your own signing key it uses a temporary debug key, so uninstall the app before installing a build signed differently.

To sign with your own key (alias `ailocale`), add two repository secrets: `KEYSTORE_BASE64` and `KEYSTORE_PASSWORD`.

| File | Purpose |
|---|---|
| `MainActivity.kt` | Screens |
| `ChatViewModel.kt` | Conversation logic |
| `Brain.kt` | Runs the language model |
| `Speech.kt`, `VoiceService.kt` | Listening, speaking, background mode |
| `Models.kt` | Model list and downloads |
| `WebTools.kt`, `FileTools.kt` | Web search and file access |

</details>

## Credits

[llama.cpp](https://github.com/ggml-org/llama.cpp) · [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) · [Whisper](https://github.com/openai/whisper) · [Silero VAD](https://github.com/snakers4/silero-vad) · [Piper](https://github.com/rhasspy/piper) · [Kokoro](https://huggingface.co/hexgrad/Kokoro-82M) · [Liquid AI](https://huggingface.co/LiquidAI) · [IFM](https://huggingface.co/IFM)

## Licence

Local AI is free software under the [GNU GPL v3.0](LICENSE). The components inside the APK are listed in [THIRD_PARTY.md](THIRD_PARTY.md).

Models and voices are not part of this project. The app downloads them from their publishers, and each has its own terms. **Some are for non-commercial use only**; see [THIRD_PARTY.md](THIRD_PARTY.md#models-and-voices).
