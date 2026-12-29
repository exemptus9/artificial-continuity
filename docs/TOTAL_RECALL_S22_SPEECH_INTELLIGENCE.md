# Total Recall S22+ speech intelligence upgrade

Target device: Samsung Galaxy S22+ (SM-S906U1), Android 16. This is the primary capture and live-recognition target. Desktop processing is a secondary archive/refinement path, not a prerequisite for useful phone capture.

## Product requirements

1. Preserve the existing original-audio capture path. Recognition may lag or fail without dropping audio.
2. Keep a usable offline recognizer available at all times.
3. Add optional cloud transcription, default ON, with a prominent, persistent ON/OFF control and clear per-request disclosure. OFF means no audio leaves the device for transcription. Do not upload an archive in bulk.
4. Keep provider credentials exclusively on the server. Never embed an OpenAI API key in the APK.
5. Preserve raw engine output, cloud output, final accepted text, timestamps, engine/model/version, processing status, and user edits as separate provenance-bearing records.
6. Surface small, optional correction cards with a matched audio excerpt, replay, candidate choices, edit/other, confirm, and dismiss. Throttle prompts; never interrupt active capture or require a review session.
7. Corrections update the personal vocabulary/context and a curated training corpus. They do not directly mutate model weights or rewrite old transcripts.
8. Add a visible progress view: corrections accepted, recurring confusions, vocabulary learned, and measured error trend.

## Phone recognition strategy

Do not assume desktop leaderboard rankings transfer to the phone. Evaluate on the actual S22+ with sustained thermal and battery tests.

Candidate engines:
- Current Vosk baseline, retained as a rollback/fallback.
- Whisper.cpp with quantized Whisper small/medium variants where memory and latency permit.
- Sherpa-ONNX streaming models as a low-latency alternative.
- Compact Qwen3-ASR configurations only if a supported Android runtime and acceptable on-device resource profile are demonstrated.

Use a model adapter interface so engines can be added or replaced without rewriting capture, journal, archive, or review logic. Select the best model using the evaluation protocol below, not model size alone.

## Evaluation protocol

Create a consented, locally held S22+ test set with representative speech:
- quiet close-mic speech, ordinary conversation, fast speech, quiet speech;
- background television/music and competing speakers;
- proper nouns, project names, coined words, numerals, negation, and punctuation;
- long continuous sessions and short spontaneous utterances.

For every candidate, record WER and CER, named-entity accuracy, number/negation preservation, omission/hallucination rate, first-token latency, real-time factor, peak RAM, battery drain per hour, device temperature, and thermal throttling. Report results by acoustic condition. Keep a fixed holdout set so corrections do not contaminate evaluation.

## Cloud transcription architecture

- Android sends only a selected, bounded audio segment to the authenticated Total Recall server.
- Server calls the current OpenAI transcription API using a server-side secret.
- Use contextual vocabulary hints from the owner's approved personal lexicon; avoid sending unrelated archive content.
- Return transcript, timestamps where supported, model identifier, and request ID.
- Apply request size/time limits, authentication, rate limits, and explicit failure states. No silent retries that upload again without clear policy.
- Provide a per-session cloud status and a global kill switch. Respect OFF immediately.
- Do not log audio, transcript bodies, credentials, or personal vocabulary in server logs.
- Never treat cloud output as ground truth; compare it with local recognition and present disagreements for review.

## Micro-correction workflow

Queue candidates based on useful uncertainty signals: engine disagreement, low-confidence words, likely proper nouns, possible missing speech, and speaker ambiguity. Rank by expected information gain and consequence, not just raw confidence.

Each card contains:
- a short, precisely bounded excerpt with a little pre/post context;
- tap-to-play audio;
- original recognition and alternative recognition, visibly labeled by engine;
- choose, edit, neither, or dismiss actions;
- a clear indication of whether the correction will be saved to personal vocabulary/training examples.

Limit prompts per day/session and allow snooze/disable. Never ask about the same resolved confusion repeatedly. Maintain an append-only correction history and source-audio reference.

## Delivery sequence

1. **Foundation and measurement:** establish branch-specific build/test baseline, device test harness, model adapter contract, and fixed benchmark corpus.
2. **Phone model trials:** package one candidate at a time behind a setting; benchmark on the S22+; retain Vosk rollback.
3. **Cloud path:** authenticated server-side transcription proxy, default-on but visible toggle, explicit per-segment transfer, quotas and failure handling.
4. **Micro-review:** durable correction queue, excerpt playback, choices, and audit history.
5. **Personal adaptation:** vocabulary hints, recurring-confusion memory, and curated examples; evaluate improvement on holdout data.
6. **Release hardening:** battery/thermal soak, airplane-mode behavior, permission lifecycle, network interruption, privacy review, APK signing, and install/upgrade tests.

## Acceptance gates

- With cloud OFF and no network, capture and local transcription continue.
- No API secret is present in APK, source-controlled config, or client logs.
- Every cloud request is traceable to an explicit setting and selected audio segment.
- A correction never destroys original audio or prior transcript versions.
- The app never prompts during active speech/capture in a disruptive way.
- The new engine must beat the Vosk baseline on the fixed S22+ corpus without unacceptable battery, heat, latency, or crash regressions.
- APK is built, signature-verified, and installed/tested on the target S22+ before calling the feature released.

## Implementation progress (2026-12-28)

- Added `CorrectionMemory.java`: append-only, explicit-confirmation records with source IDs, timestamps, bounded capacity, validation, and duplicate-confirmation idempotency.
- Integrated confirmed correction pairs into `SpeechContext` as personal spelling rules. They are applied only when the current speaker is identified as `Me`; other speakers do not inherit the owner's corrections.
- The original transcript/audio remain separate; this mechanism does not claim to train acoustic model weights.
- Still missing: a user-facing micro-correction card that calls the confirmation API, review/export/forget controls for this new history, Android compile/test, cloud endpoint, and on-device engine trials. Do not call this feature released until those gates pass.

## Current known baseline

The Android source currently initializes Vosk model `vosk-model-small-en-us-0.15` in `OfflineSpeech.java`. It already has speech-context spelling rules, word-level confidence, retry comparisons, and some review hints. The existing archive/capture path should be extended, not replaced. The current Android build script packages Vosk/JNA and TensorFlow Lite assets and signs the APK using an externally supplied keystore; signing secrets must remain outside GitHub.
