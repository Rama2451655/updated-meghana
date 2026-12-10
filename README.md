# Nexa – Complete Android AI Voice Assistant

## Included Features
1. **Wake Word & Silent Auto-Listen (Zero Beep):** Responds to `Nexa`, `Hey Nexa`, and `Ok Nexa` with *"Hmm, vintunna cheppu rama"* and reopens the microphone silently after replies.
2. **Instagram-Style 5-Tab Bar + Raised Center Orb:** `Home`, `Actions`, raised glowing `Voice` orb, `Notes`, and `Guide` (`How to Use Nexa`), plus reliable Back/Home navigation.
3. **Google-Style Floating Pop-Up Dock (`NexaOverlayService`):** Floats over any screen with dual fluid wave animation and quick action chips.
4. **Universal App Launcher:** Scans all installed apps dynamically via `PackageManager` (`open <any app name>`).
5. **Media, YouTube & Reels/Shorts Control:** Skips songs/videos via `MediaSessionManager` / `AudioManager` and swipes Reels/Shorts via `AccessibilityService` (`next`, `previous`).
6. **Continuous Voice Typing & Hands-Free Send:** Say `start typing` (or `type <sentence>`), speak naturally, and say `send` or `stop typing`.
7. **Smart Calling, Similar Contact Disambiguation & Incoming Call Announcer:** Reads matching contacts aloud when multiple names match, places direct calls (`ACTION_CALL`), announces incoming callers by name or digits, and handles `answer call` / `reject call`.
8. **Screen Lock & Keystore Vault Passphrase:** Locks screen on `lock` / `lock them` and verifies your encrypted passphrase on `open lock`.
9. **WhatsApp & Safe UPI Payments:** Confirmation-guarded handoff to WhatsApp, PhonePe, Google Pay, Paytm, and BHIM (manual UPI PIN only).
10. **Gemini Cloud / Live Search + Qwen Offline Fallback:** Google Search grounding for current queries and local offline fallback.

## Build & Setup in Android Studio
1. Open this folder in **Android Studio** and let Gradle sync.
2. Note: Add `kapt` or `ksp` for `androidx.room:room-compiler` if regenerating Room stubs, or run on device/emulator.
3. On your Android device, enable:
   - **Microphone, Contacts, Phone, Call Log** runtime permissions
   - **Display over other apps** (for the floating Pop-Up Dock)
   - **Accessibility -> Nexa Reels, Typing & Lock Assistant** (for Reels swipe, continuous typing, Send button click, and screen lock)
   - **Notification Access -> Nexa Media Controller** (for active media session skip/pause)

## v8.11.1 fixes
- Escaped inner quotes in ~27 Kotlin string literals (compile errors).
- Added KSP + room-compiler so Room generates its implementation.
- Added gradle-wrapper.properties (Gradle 8.9). If `gradlew` is missing, run `gradle wrapper` once or let Android Studio sync.
- Voice foreground service now requires RECORD_AUDIO before starting.
- Overlay service no longer declared as a microphone foreground service.
- Incoming-call TTS is shut down after speaking; `open lock` no longer matches words like "open lockscreen".

## v8.11.2 – Voice unlock with phone PIN (experimental)
- Privacy & Security now has a "Phone PIN" field (numeric, Keystore-encrypted).
- "Nexa, open lock <passphrase>" verifies the passphrase, wakes the screen, swipes up and taps the PIN via the Accessibility service.
- An unlock passphrase is now mandatory. Works only on phones that expose the lock screen to accessibility services.

## v8.11.3
- "Nexa, unlock phone" now unlocks directly; no spoken passphrase needed (saved phone PIN is used).

## v8.16.1 crash-hardening review
- Added missing `dp` import in NexaParrotFormationSplash (compile error).
- Keystore: encrypt/decrypt never throw; key is recreated if unusable.
- All ViewModel coroutines use a CoroutineExceptionHandler (no crash on background errors).
- Gemini Live: waits for `setupComplete` before streaming mic, handles binary frames, enables transcripts, cancels its scope on release, thread-safe stop.
- Overlay service: guarded startService/startActivity calls.
- Room: fallbackToDestructiveMigration; offline fallback no longer triggers on words containing "hi".

## v8.16.2 - mic only when called by name
- Mic is OFF by default. Turn on "Wake word" in Settings to enable name listening.
- With wake on, a foreground service listens only for "Nexa / Hey Nexa / Ok Nexa" (on-device recognition preferred, nothing recorded or sent). The mic is released the moment the name is heard.
- Hearing the name lights up the Nexa tile (pop-up), the app runs the command, and the tile hides when idle; then the service goes back to waiting for the name.
- "Auto-listen after replies" now defaults to OFF, so the mic closes after each answer.
- Manifest: added RecognitionService/TTS package-visibility queries (needed on Android 11+ for speech to work at all).

## v8.16.3 - continued conversation
- After "Nexa" (or a mic tap) Nexa keeps listening for follow-ups without the name, like Google. It ends after ~4 seconds of silence or when you say "thanks", "bye", "that's all", "no thanks".
- Actions that leave the app (call, open app, navigation) still close the mic.


## v8.39 – Offline wake-word engine replacement
- Replaced the background Android `SpeechRecognizer` wake-word restart loop with Sherpa-ONNX local keyword spotting using `AudioRecord`.
- Wake phrases configured: `Nexa`, `Hey Nexa`, and `Ok Nexa`.
- The first run downloads the English wake-word model once (the archive expands to about 38 MB; only the required model files are kept in app-private storage). Wake-word detection then runs offline.
- The wake-word engine releases the microphone when a phrase is detected or the main assistant takes over. Gemini and the existing command/response pipeline remain in place.
- The model is English wake-phrase focused; it does not change the language or model used for Telugu conversations.
- The first-run model download requires internet. This source patch has not been compiled or device-tested in this environment; build and verify on a real Android phone before replacing the existing installation.

## v11.4 – accessibility crash fix + 3D UI
- Fixed the crash when enabling Accessibility: the manifest declared `Meghna*` service/receiver classes, but the real classes are `Nexa*`, so Android could not instantiate them and the app crash-looped on launch.
- New 3D look: tilt-parallax perspective-floor backdrop, glass-slab cards with thickness/sheen/under-glow, floating 3D dock, hero orb with floor shadow on Home and Voice screens.
- Fuzzy wake name matching (magna / megna / maghna / "meg na" ...) and instant mic open after the wake word.
