# Technology Decisions

## TD-002 — Offline-first is a binding constraint (owner's rule, 2026-11-25)

The owner's standing rule for all his projects: they must suit the
poor — meaning **no feature may require an internet connection at use
time**, in any milestone. Concretely for this app:

- The manifest declares **no INTERNET permission**; the app cannot
  connect even accidentally. No analytics, no ads, no cloud SDKs.
- Media engine, audio enhancement (DSP), subtitles and video
  enhancement are all local libraries/filters — offline by design.
- ASR (Milestone 4) uses on-device Whisper via sherpa-onnx, the same
  approach the owner already field-proved in his voice translator.
- Translation (Milestone 5) must use bundled offline models
  (OPUS-MT / NLLB class, ONNX) — cloud translation APIs are forbidden
  by this rule. Because speech/translation models are large, they may
  ship as one-time downloadable model packs: downloaded once, then
  offline forever. Offline translation quality is below cloud quality;
  that trade-off is accepted and must be disclosed in the UI.
- Development (GitHub CI) uses the internet on the builder's side
  only; the shipped app never does.

Any future proposal that needs a connection at use time is rejected
by this decision unless the owner himself amends it.

## TD-003 — Noise removal & audio enhancement engine (2026-11-25)

**Verified present in the shipped engine binary** (strings of the
FFmpegKit 6.0-2 arm64 `libavfilter.so`, checked 2026-11-25):
`afftdn`, `anlmdn`, `arnndn`, `highpass`, `loudnorm`, `equalizer`,
`acompressor` — all available offline, no new dependency.

**Decision:** noise removal is built on FFmpeg's **afftdn** (adaptive
FFT spectral denoiser with noise-floor tracking), preceded by a
70 Hz high-pass. Three user modes vary reduction strength and floor:
Light (nr=8, nf=−30), Balanced (nr=14, nf=−24, tracking on),
Strong (nr=24, nf=−21, tracking on). (First field build used nf=−14
for Strong; FFmpeg 6.0's afftdn accepts nf only in [−80, −20], the
filter refused it on the owner's device, and the values were
corrected the same day — the log he sent is the evidence.) Audio enhancement is a separate
chain: high-pass 60 Hz + presence equalizer (+3 dB @ 3 kHz) +
loudnorm to −16 LUFS. The video stream is copied untouched; only the
audio is processed. The UI labels this honestly as spectral DSP
noise reduction — not a neural network.

**Objective host-side measurement** (VM FFmpeg, identical chains,
pink noise at −20.3 dB mean): Light −4.6 dB, Balanced −5.0 dB,
Strong −5.2 dB broadband reduction; a 196 Hz tone mixed in noise
survived processing (mix level fell ≈3 dB, i.e. mostly the noise
component). Genuine but moderate — exactly what spectral DSP
delivers on steady noise; speech-gap behaviour is the device field
test's to judge.

**Neural path (arnndn + RNNoise):** the filter is present in the
binary, but it needs an external `.rnnn` model file, and no model
with clean, verifiable provenance/licensing for redistribution was
secured at decision time. Per Command 3's own fallback clause, the
genuine DSP solution ships now and the neural upgrade stays an open,
documented path — it must not be faked or bundled from a murky
source.

**Amendment (same day) — provenance secured, neural mode shipped:**
the original Xiph RNNoise v0.1 model, serialized for arnndn as
`std.rnnn`, was obtained from richardpl/arnndn-models at pinned
commit `0fda24c46d78f0207d820bb970fbe85c1971b39c` and verified
locally before bundling: size 302,903 bytes, SHA-256
`6b8943dc4a9b6b24425873992a44f29c0577503276456af46a8854774faeb294`
(matching the published provenance record), license = Xiph's BSD
3-clause COPYING (SHA-256 `e2f59ff4…`, bundled alongside the model
in assets). Independent projects have verified the serialized
arrays equal Xiph's `rnn_data.c` exactly. Host measurement (same
pink-noise testbed): neural suppression reached **−22.6 dB** of
noise reduction versus the spectral Balanced mode's −5.0 dB;
speech preservation is by design (the network is speech-trained)
and is judged by the owner's ear in the field test. The neural mode
ships as the fourth noise-removal mode in 0.3.3; the spectral modes
remain for comparison and fallback.

## TD-001 — Media engine for Milestone 2 (2026-11-25)

**Decision:** FFmpegKit `com.arthenica:ffmpeg-kit-full-gpl:6.0-2`
from Maven Central, restricted to `arm64-v8a` + `armeabi-v7a` ABIs.
Verified published 2026-11-25 via the Maven Central search index
(.aar/.pom/.module all listed) and Google's mirror of Central
(POM served, HTTP 200; the 59.6 MB AAR itself downloaded intact).
**Correction (same day, proven by the CI log):** the live Central
CDN (repo.maven.apache.org) answers 404 for this artifact even from
GitHub's own runners — the first Milestone 2 CI build failed at
dependency resolution for exactly this reason. It is not a sandbox
proxy quirk. The fix is in `settings.gradle.kts`: Google's official
GCS mirror of Maven Central is declared as an additional repository,
and resolution succeeds through it.

**Why an FFmpeg engine is required at all:** Milestone 2 must export
real MP3 files. Android's platform codecs (MediaCodec) include no MP3
encoder, and Media3 Transformer — the maintained Google editor
library — therefore cannot export MP3 either. WAV export, trimming and
H.264 compression could be done with platform APIs, but splitting the
engine per feature would double the failure surface; one proven
engine (FFmpeg 6.0 with libmp3lame and libx264) covers all four M2
features with exact, testable command lines.

**Disclosed limitation:** FFmpegKit was retired upstream in 2025. The
6.0.LTS binaries remain published on Maven Central and are a complete,
real FFmpeg — this is a maintenance freeze, not a capability gap. If a
future milestone hits a requirement the frozen engine cannot meet,
the migration path is Media3 Transformer for video operations plus a
separately maintained LAME build for MP3, and this file must be
updated before that work starts.

**Licensing:** the full-gpl package is GPL (libx264). The app is
open source (public repository), which keeps this lawful; the README
carries the attribution.

**Alternatives rejected:** FFmpegKit `min-gpl` (uncertain external-lib
coverage for lame/x264 across ABIs), bundling a raw ffmpeg binary
(process/ABI management burden, no maintained source), pure-Java MP3
encoders (unproven quality/performance for feature-length audio).

---

## TD-004 — Neural denoise engine: RNNoise (2017) replaced by GTCRN (2024) via ONNX Runtime

**Context.** The M3 neural mode shipped RNNoise v0.1 through FFmpeg's
`arnndn` (TD-003). The owner's field verdicts were consistent: noise
suppression itself was "excellent", but speech articulation came out
smeared ("مخارج الكلام مشوشة") across whole utterances. A dry/wet
clarity blend built to compensate was field-rejected (0.3.14): by
construction it re-admits the original noise through the dry path.
The defect is the 2017 model's ceiling, not tuning. Per the owner's
standing rule (2026-11-25), the replacement had to be measured to
proven success on the build host before delivery.

**Measurement (build host, before any integration).** Real speech
(Piper TTS, consonant-rich sentences) mixed with shaped noise at
8 dB SNR; log-spectral distance (LSD) to the clean reference over
speech-active frames (lower = closer to clean speech), plus the
noise-only tail level after processing:

| Engine | LSD to clean | Noise tail |
|---|---|---|
| Noisy input | 20.30 dB | -23.7 dB |
| RNNoise v0.1 (incumbent) | 13.11 dB | -28.2 dB |
| GTCRN (reference runtime) | 11.50 dB | -61.0 dB |
| GTCRN (this app's own STFT port) | 11.46 dB | -55.5 dB |

An earlier sine-tone articulation proxy was discarded as invalid
for learned models (a lone 2.7 kHz sine is not speech to them);
the real-speech test above is the governing evidence.

**Decision.** The neural denoise mode runs **GTCRN**
(`gtcrn_simple.onnx`, 535,638 bytes, SHA-256
e77603ac0c23dac3227dd2d7135b3a585cbee2679048aecfa886657d3ae1b534,
from the sherpa-onnx project's official model release) through
**ONNX Runtime Android 1.24.3** (`com.microsoft.onnxruntime:
onnxruntime-android`, resolved via the GCS mirror like everything
else). The reference runtime (sherpa-onnx) is **not** published on
Maven Central (verified 404 on both Central hosts), so it serves
as the verification oracle only; the app integrates the model
directly: `media/GtcrnEngine.kt` (streaming per-frame inference
with the model's three cache tensors; 30 s cores with 1 s context)
+ `media/Dsp.kt` (STFT/iSTFT) + `media/WaveIo.kt` (PCM16 WAV I/O).
Pipeline: FFmpeg extracts 16 kHz mono WAV → GTCRN → FFmpeg remuxes
the enhanced audio with the untouched video stream.

**STFT convention** (matched numerically against the reference
before porting): 512-point periodic Hann, hop 256, zero center-pad
256 both sides, overlap-add with window-square normalization. The
Kotlin port reproduces the golden STFT frame to 1.0e-5 max abs
difference and reconstructs identity to 3.4e-6 (JVM harness);
CI additionally runs an STFT/iSTFT identity unit test.

**Asset channel.** The .onnx is binary and this project's source
channel carries text only, so the model ships as
`assets/gtcrn.onnx.b64` and is decoded once into internal storage
with an exact-size check (the same pattern class as std.rnnn's
materialization). The base64 round-trip was hash-verified.

**Disclosed limitations.**
- The neural path is 16 kHz mono: content above 8 kHz is not
  preserved in neural mode. That is the speech band; the spectral
  modes remain full-band for music/general audio.
- This port's noise tail measured -55.5 dB vs the reference
  runtime's -61.0 dB on the artificial test (low-band residue);
  speech quality (LSD) is at parity. The remux chain's 70 Hz
  high-pass covers part of that band in practice.
- The APK grows by ONNX Runtime's native libraries (~tens of MB
  across the two shipped ABIs); `libc++_shared.so` collisions with
  FFmpegKit are resolved by packaging pickFirsts.
- Final device verdict (owner's ear, owner's material) remains the
  last gate, as with every milestone — no emulator exists here.

**RNNoise's remaining role.** `arnndn` still powers the Enhance
screen's pre-clean (measured -85.2 dB gap noise there; not the
articulation-critical path). The `denoiseNeural` command builder
is retained but no longer referenced by the UI; its removal is
deferred to the final audit (Command 7) to keep this change
minimal and reviewable.

**Addendum (0.4.1, owner's order after field PASS).** The owner
field-tested the GTCRN mode on 0.4.0 and judged it good ("الوضع
الباقي جيد الان"), then ordered the three spectral modes deleted
from the Noise screen. The screen now offers the GTCRN engine
alone, with the soften-start fade and start mute retained (both
ride the remux chain). The spectral `denoise` command builder and
its tests remain in the codebase, unreferenced by the UI, pending
the final audit (Command 7) — the same disposition as
`denoiseNeural`. The clarity blend went with the spectral modes:
it existed only to compensate their (and RNNoise's) smearing.

## TD-005 — One shared before/after compare component (0.4.5)

**Context.** The compare-player fixes of 0.4.2–0.4.4 (own
Play/Pause button, restart after end, highlighted tabs,
autoplay on tab switch, full-screen frame, on-screen error
reporting) were earned on the Noise screen. The owner ordered
them applied to EVERY tool that previews original vs processed
— compression, extraction, noise, translation, and all future
ones.

**Decision.** The comparison lives in ONE file,
`ui/ComparePlayer.kt`: `CompareTabs`, `ComparePlayer` (video),
and `AudioComparePlayer` (audio-only outputs such as MP3/WAV
extraction). AudioTools and MediaTools both call it; the M4–M7
tools (transcription, translation, subtitles, enhancement)
must use it too rather than growing their own preview. The
export validator is likewise a single shared function
(`media/ExportValidator.kt`), so its 0.4.2 probe fix already
covered every tool.

## TD-006 — Translation correction layer for M5/M6 (design recorded 2026-11-25)

**Status: DESIGN RECORDED — NOT IMPLEMENTED.** Recorded at the
owner's order ("احفظ الخطة في وثائق المشروع") while the project
is closed; it slots into M5 (translation) and M6 (subtitles)
when the project reopens, and — per the owner's standing rule —
is measured on real samples before any success is claimed.

**Context.** The owner asked whether wrong words in offline
video translation can be discovered and fixed automatically,
and whether the layered plan below is the maximum possible.
The governing lesson comes from his voice-translator project:
general-purpose automatic correctors (Arabic QALB/CAMeL-class
models) corrupted more than they fixed and were rejected, and
an offline Helsinki model invented content and dropped phone
numbers in job ads. A corrector that invents is more dangerous
than an error that shows. This design therefore corrects only
by measurable rules, and otherwise DETECTS and lets the owner
decide — which is also the professional subtitling pipeline's
own ceiling (ASR → MT → quality flagging → human decision),
miniaturised for a phone.

**Layer 1 — Safe automatic fixes (applied silently).**
- Numbers/dates extracted from the source segment and verified
  present and correct in the translation (digit conversion
  ar/en is deterministic).
- Glossary protection: proper names and place names shielded
  from distortion; a known-error replacement list, in the
  spirit of the voice translator's two proven automatic
  corrections («الآن», «سلطنة عُمان»).

**Layer 2 — Automatic detection (flags, never rewrites).**
- Whisper per-segment confidence (avg logprob): weak segments
  are highlighted in the subtitle editor.
- Dual-engine agreement: OPUS-MT and NLLB translate the same
  segment; agreement = trusted, disagreement = flag + show
  both candidates on tap.
- Back-translation divergence: the translation is translated
  back and compared with the source; large divergence flags
  the segment.
- Optional upgrade: a distilled Quality-Estimation (QE) model
  scoring segments without a reference — more precise than
  back-translation, same flag-only role.

**Layer 3 — Personal correction memory (learns from the owner).**
When the owner edits a word in any subtitle, the correction
pair is stored and applied automatically to future occurrences.
His memory, growing with use; it invents nothing.

**Upstream levers (fix errors before they exist).** Most
"translation errors" are born in ASR: VAD-based segmentation
so words are never cut, punctuation restoration, translating
complete sentences rather than fragments, and carrying the
previous sentence as context where the model supports it.

**Bounded extras for flagged segments only.** Minimum-Bayes-risk
voting among several candidate translations; a small on-device
LLM as a CONSTRAINED post-editor (flagged segments only, barred
from altering numbers/names, diff always shown); and an
ear-check button playing the segment's original audio beside
both translations — the owner's ear has twice settled what
metrics could not (start thump, muffled articulation in M3).

**Explicitly excluded.** A free-rewriting "smart corrector"
that silently rephrases text — rejected on the owner's own
evidence above. Cloud-giant translation is likewise outside
the plan by TD-002 (offline-first); its quality is not the
target and never was.

## TD-007 — Milestone 4 binary delivery + segmentation (2026-11-26)

ASR ships Whisper-small via sherpa-onnx 1.12.40 (TD-002). The repo's
source channel carries text only and the model+AAR are ~430 MB of
binaries, so they are NOT committed and NOT base64-stuffed (the
GTCRN trick does not scale past ~1 MB): a Gradle task
(`fetchAsrDeps`) downloads them in CI from their canonical sources
(k2-fsa GitHub release; Hugging Face csukuangfj) and verifies
SHA-256 against the exact artifacts field-proven in the owner's
voice translator before every build. TD-002 already sanctions
builder-side internet; the shipped app remains permission-free.

Segmentation: sherpa's Whisper takes ≤~29.5 s per stream, so audio
is decoded in 25 s windows (the translator's proven chunk); each
window's text is stamped with the window's real bounds. Silent
windows (RMS < 0.004) are skipped rather than transcribed —
Whisper hallucinates on silence. Sentence-level segmentation is
deferred to the Milestone 6 subtitle system, by design.

## TD-008 — Long-job survival + speech gate (0.5.1, 2026-11-27)

Field evidence (first night of 0.5.0): with the screen awake the
owner's phone decoded at ~45 s per 25 s part; overnight, screen
asleep, it managed 13 parts in 5.5 hours (~25 min/part) — the
activity-bound coroutine was frozen by Doze. The engine was never
the problem; the job's host was. Decisions:

- The pipeline moves into a **foreground service**
  (TranscribeService, type dataSync) holding a **partial wake
  lock** (6 h timeout) for the job's duration, with a progress
  notification (part n/N, cancel action) and a completion
  notification. The screen only starts the job and observes its
  state. Permissions added: FOREGROUND_SERVICE,
  FOREGROUND_SERVICE_DATA_SYNC, WAKE_LOCK, POST_NOTIFICATIONS.
  INTERNET remains absent — TD-002 untouched.
- **VAD gate:** silero_vad.onnx (643,854 B, sherpa's own release
  asset, SHA-256 pinned in fetchAsrDeps like every other binary)
  runs before the decoder; a 29 s window with < 1.0 s of detected
  speech is skipped (pure decision in VadGate, unit-tested). The
  RMS silence floor stays as a pre-filter. Any VAD error falls
  back to decoding — the gate may waste time, never speech.
- **Windows 25 s → 29 s** (~14% fewer encoder passes; sherpa's
  ceiling is ~29.5 s) and **recognizer threads 4 → min(8, cores)**.
- Declared limits: VAD behaviour and thread gains are measurable
  only on the owner's phone; the service/wake-lock mechanics are
  standard Android, compile- and CI-verified here. The decisive
  test is the same film re-run with the screen off.
- Amendment (0.5.7, same day): the one-shot 6 h wake-lock timeout
  could lapse mid-film on jobs longer than 6 h (the owner's first
  film crossed that line), so the lock is now renewed on every
  transcribed part — its deadline always sits 6 h ahead of the
  latest part, for exactly as long as the job runs.

## TD-009 — SRT merge option inside Milestone 5 (decided 2026-11-27)

Owner's workflow for very long films: split the film into parts,
transcribe each part separately (shorter jobs, natural rest
points, no single job at the mercy of one failure), then work
with ONE subtitle file. Decision: the Milestone 5 translation
tooling gains a **merge SRT files** option — the user picks two
or more SRT files in order, and the tool emits a single merged
SRT.

Correctness rule (the whole point): each file's timestamps are
offset by the **exact durations of the preceding video parts** —
never by the preceding file's last subtitle timestamp. A part's
last line ends before the part itself ends, so offsetting by it
would shift every later line early and accumulate drift across
parts. The durations come from the user (entered per part) or
are read from the selected video files by the existing
inspection path.

The merge is language-agnostic pure timestamp arithmetic
(offset + continuous renumbering) in the SubtitleFormat family,
unit-tested like exportBaseName; it therefore serves both
orders — merge-then-translate and translate-then-merge.

Owner's ordering rule (2026-11-27, his words): the merge runs
**in order, from the first file to the last file, through to
the production stage** — files are processed strictly in the
sequence the user picked them, offsets accumulate in that same
sequence, and the single merged file is the production output
that continues onward (to translation and final export). No
reordering, no parallel shuffling: first → last → production.
Status: recorded decision only, NOT implemented; it lands with
Milestone 5, not before.

## TD-010 — Milestone 5 implementation choices (0.6.0, 2026-11-27)

- **Engine: the voice translator's proven stack, reused whole.**
  NLLB-200-distilled-600M (quantized) under Transformers.js
  2.17.2 / onnxruntime-web 1.14.0 in a hidden WebView, assets
  served under a fake https host with cross-origin-isolation
  headers (the VT serving pattern). All 13 binaries are fetched
  at build time by fetchMtDeps, SHA-256-pinned to the VT
  field-proven artifacts. The worker keeps VT's proven rules:
  sentence-by-sentence only (merged chunks silently drop
  sentences), per-unit completeness guard (retry once, then
  source passes through visibly), greedy decoding. Cost stated
  plainly: +~950 MB of model/engine assets in the APK.
- **Jobs run in a foreground service** (TranslateService) with
  TD-008's survival contract — wake lock renewed per segment,
  progress notification, instant-visible cancel, auto-save of
  the translated SRT + TXT to Downloads on completion.
  Segments keep their source timestamps untouched, so the
  translated SRT is synchronised by construction.
- **TD-006 as implemented here:** Layer 1 = number verification
  per segment (digit scripts normalised for the comparison);
  a segment whose numbers did not survive is flagged by number
  in the result — detected, never rewritten. Output digit
  script is NOT auto-converted (a display convention, left to
  the owner). Layer 3 = segment-level translation memory: the
  owner's edited lines are harvested at export (only when the
  edited text still line-aligns with the segments) and served
  verbatim on identical future segments. Layer 2's dual-engine
  agreement and QE scoring are NOT in this build: a second
  engine (OPUS-MT) is another ~300 MB per pair and another
  integration, for flag-only value; they remain recorded in
  TD-006 for a later, separately-measured step.
- **TD-009 merge is in:** SrtParser + SubtitleMerge (pure,
  unit-tested), UI in the translation tool — parts added in
  order, each with its video duration entered as mm:ss, merged
  strictly first → last into the production source.
- **Owner's same-day additions:** the transcription importer now
  accepts a video OR an audio clip in any format (the FFmpeg
  pipeline decodes either; an MP3 yields SRT/TXT like a film),
  and both the transcription and translation tools carry a
  «طريقة الاستخدام» (HowToCard) with numbered steps.
- Declared limits: NLLB quality/speed on the owner's phone is
  field-proven for single spoken sentences (voice translator),
  NOT yet for film-length batch translation; the first run's
  model load takes minutes. Both are his to judge in the field.

---

**TD-002 reaffirmed (owner decision, 2026-11-27):** A hybrid online/offline mode was proposed by the owner himself and considered with its trade-offs on the record — cloud transcription would be far faster (a 2.5 h film in minutes on a large model) but costs a provider account and per-minute fees, sends the film audio off the device, and gives the project's offline users nothing. The owner declined: **«لا، يبقى دون اتصال فقط»** — the app stays offline-only; the INTERNET permission is never added. Do not re-propose an online mode without his new order.

## TD-011 — Final transcription revision (0.7.0, owner's orders, 2026-11-27)

The owner declared this the LAST transcription edit and named its
contents himself:

- **Auto-save removed.** The 0.5.4 behaviour (SRT + TXT written to
  Downloads the moment a job completes) is deleted from the
  transcription pipeline at his order — «الحفظ اليدوي أفضل». Saving
  happens only from the Done screen's export buttons, when he
  presses them. (Translation's own save behaviour is untouched —
  his order named transcription.)
- **Speech-only decoding.** The fixed-window decode is replaced by
  a two-pass pipeline: a silero VAD pass over the whole file finds
  the speech spans; `SpeechChunks` (pure, unit-tested) plans decode
  chunks from those spans alone (merge gap 1.5 s, cap 25 s, minimum
  0.35 s of speech); Whisper decodes only the chunks. Non-speech —
  music, noise, effects — never reaches the decoder, so it cannot
  invent words for it. A decoded segment holding no letter or digit,
  or wrapped whole in brackets (a sound annotation), is dropped by
  `SpeechTextFilter`. The TD-008 rule survives: a VAD failure falls
  back to plain windows over the whole file — speech is never lost
  to a VAD error. `VadGate` (TD-008's per-window gate) is superseded
  by the chunk planner and deleted with its test. Declared limit: a
  scream that resembles a human voice can pass the VAD — the gate
  separates voice from non-voice, not shouting from talking.
- **Model size: small stays, by the owner's decision.** Whisper
  medium (int8, ≈946 MB vs small's ≈375 MB) was put to him with the
  measured trade-off — roughly half the Arabic word errors in our
  own corpus study (WER 5.2% vs 11.9%), at ~3× the transcription
  time and +~570 MB of app size — and he chose: «إبقاء small — نفس
  السرعة الحالية». The accuracy gains of 0.7.0 therefore come from
  the speech-only pipeline and the filters, not from a bigger model.

## TD-012 — Saves land in Downloads; audio picker opens there (0.7.1, 2026-11-27)

Field report on 0.7.0, same day: the owner extracted an MP3 from
his clip, pressed «حفظ في الاستيديو», got the saved ✓ — and could
not find the file anywhere he looks. The ✓ was honest but the
destination was wrong for him: `saveToGallery` (his own
2026-11-25 requirement) published audio to Music/VideoAIStudio,
which is neither Downloads nor anywhere the file manager shows
him first. His order replaced the rule: the button now reads
«حفظ في مدير الملفات» (his exact words) and `saveToDownloads`
publishes every media-tool export into the public Downloads
folder via MediaStore.Downloads; the document-picker fallback on
failure is unchanged. GallerySaver.kt is deleted; the Gallery
rule of 2026-11-25 is superseded by this decision.

Same report, second half: importing the extracted MP3 into the
transcription tool should «يوجهك تلقائيا الى ملفات mp3». The
transcription audio picker now launches through
`OpenAudioAtDownloads`, an OpenDocument contract that adds
EXTRA_INITIAL_URI for the Downloads document — a hint each
picker may honor; the audio/* filter applies regardless. That is
the strongest steering the platform offers a caller; it is
recorded here as best-effort by design, not as a guarantee.

## TD-013 — Speech gate completes the noise tool (0.7.2, 2026-11-27)

The owner's standing rule — maximum capability at every milestone
without draining time — was measured against the noise tool by his
own field comparison the same evening: a clip whose leading gasp
CapCut's gated cleanup erased «as if it never was» kept that gasp
through our GTCRN denoise (measured on his file: the processed
copy's first second is absolute digital silence; ours preserved
the breath as voice-like content). GTCRN's ceiling is exactly
this: it removes steady noise and protects everything produced
by a human mouth, breaths included. The gap is closed with a
second stage, not a different engine:

- After GTCRN, the silero VAD (the same model and configuration
  transcription trusts, via the new standalone VadSpans — a
  deliberate small duplication rather than touching AsrEngine,
  whose behaviour 0.7.0 froze) marks the speech spans of the
  denoised WAV.
- SpeechGate silences everything outside those spans, with the
  three protections a naive gate lacks: spans grow by safety
  margins (0.15 s before / 0.25 s after) so word onsets and
  tails are never clipped; pauses under 0.35 s are kept whole
  as natural prosody; all cuts ride 30 ms fades (click-free).
- Safety rails: no speech spans → the gate does not run at all
  (music and nature recordings are never wiped); any gate/VAD
  failure falls back to the ungated denoised audio — the gate
  can never fail a finished denoise. The option is a checkbox,
  default ON, beside the existing soften-start control; the
  manual start-mute remains for what it was built for.

Verified before the push: the pure region/gain logic and a
synthetic-WAV pass (gasp window, mid pause, two speech windows)
run in the host harness against the shipped Kotlin; the Compose
wiring is arbitrated by CI like every UI change before it.

## TD-014 — The dark-and-gold skin (0.8.0, 2026-11-27)

The owner brought a ChatGPT-made template (dark + gold home,
hero banner, two-column tool grid, bottom bar) and code for a
central design system, and ordered it adopted with three
decisions of his own: the crown image and the word "Pro" are
deleted (a free app carries no paid-tier branding); the bottom
bar holds only destinations that exist (Home, and Settings —
which routes exactly where its grid card routes today); and
the decorative noise-level slider shown in the mockup is NOT
adopted (the owner's own 0.4.1 decision removed levels; a
slider that does nothing would violate Rule 1).

Adaptation, not transplantation — the received code was an
uncompiled draft for a foreign package with hardcoded Arabic
strings, forced RTL and emoji icons. What shipped instead:
StudioTokens in Theme.kt is the single design source (the whole
app, transcription and translation included, re-skins from the
theme alone — their files were not touched); the dashboard is
rebuilt to the template (hero, gold import button at its
owner-mandated 64 dp, section rule, icon-chipped grid, bottom
bar) on the existing navigation and import machinery, with
drawn vector icons (material-icons-extended, BOM-managed) in
per-tool colours instead of emoji; shared GoldButton and
ToolPanel components carry the skin into tool screens (the
audio and media run buttons use GoldButton explicitly).
Strings stay bilingual at parity (161 keys); direction follows
the locale, never forced. No engine, pipeline or behaviour
changed anywhere.

## TD-015 — Whisper medium replaces small (0.9.0, owner's decision, 2026-11-28)

At 0.7.0 the owner chose small over medium for speed, with the
trade measured in front of him. In the field he found small's
word accuracy wanting («لا يعطي نتيجة جيدة إلى حد ما»), and on
2026-11-27 he reversed the decision explicitly: «بدّل التفريغ
إلى medium», deferred into the 0.9.0 round with Projects. The
measured basis stands from the voice-translator corpus study:
Arabic WER small 11.9% vs medium 5.2% on the same 20-sentence
corpus through this same sherpa path.

The swap changes model files and folders ONLY — the 0.7.0
pipeline (silero VAD spans, SpeechChunks planning,
SpeechTextFilter, the subtitle segmenter) is byte-identical.
This is deliberately NOT the voice translator's rejected 1.14
experiment: that failure was a different engine (whisper.cpp
medium through a JNI bridge, slower and deafer on his phone);
here the proven sherpa-onnx path stays and only its model
weights grow. fetchAsrDeps now downloads from
csukuangfj/sherpa-onnx-whisper-medium into
models/whisper-medium/ — medium-encoder.int8.onnx
(374,196,283 B), medium-decoder.int8.onnx (571,059,257 B),
tokens (816,730 B; the same vocab file as small's, hence the
same SHA-256) — every pin computed from the verified local
copies, never transcribed. silero_vad.onnx moves into the same
folder (pin unchanged); AsrEngine and VadSpans read it there.
On first run the new engine deletes the retired
asr/whisper-small materialization so its ~375 MB does not stay
orphaned on the phone (best-effort; a cleanup failure never
blocks transcription). Costs, stated to the owner before he
decided: the APK grows by roughly 570 MB and decode is slower
per chunk; both are the price of the accuracy he asked for.

## TD-016 — Projects: the works registry (0.9.0, owner's order, 2026-11-28)

The owner asked why a Projects section should exist when the
grid already carries History, Queue and Batch cards — and the
honest answer shaped the build: Queue is future work, Batch is
an action, History is an event log; none of them hands him back
the work itself. His own definition governed: «المشاريع جيد
لحفظ ما قمت بعمله» — Projects is where finished works live,
reopenable. The M8 History card therefore becomes «مشاريعي»
itself (the registry of completed works IS the history of what
was produced) and routes to the new page; Queue and Batch stay
honest M8 placeholders until their milestone.

Implementation: a pure-Kotlin store (media/Projects.kt — entry
= id, kind, title, locator, source name, creation time;
hand-rolled JSON, no Android dependencies, host-tested 16/16
including Arabic/quote/control-character round-trips and
corrupt-file tolerance) persisted as one small JSON file in
internal storage by media/ProjectsRepository.kt. An entry is
registered ONLY after a save really completes: a Downloads
publish that returned its content URI (saveToDownloads now
returns the URI instead of a boolean), a document-picker copy
that finished without error, or the translation service's
auto-save (which registers both the SRT and the TXT). Kinds
mirror the tools that actually save: MP3 (extraction),
TRANSCRIPT (transcription manual save), TRANSLATION,
ENHANCED (noise and audio-enhance outputs), TRIM, COMPRESS.

The page (ui/ProjectsScreen.kt, dark-and-gold, bottom bar now
Home / Projects / Settings — all three real) lists works
newest-first with kind icon, title, date and source; each row
can open (ACTION_VIEW; plain-path locators resolve through
the Downloads collection by display name, since a raw path
cannot be handed to another app), share, or be removed. A row
whose file was deleted outside the app says «لم يعد الملف
موجودًا» in place instead of crashing or failing silently.
Deletion removes the underlying file ONLY for a plain path
inside the public Downloads folder; every other entry is
removed from the list alone, and its button says exactly that
(«إزالة من القائمة» vs «حذف») before it is pressed. Registry
writes are best-effort: an index failure never fails a save
that already succeeded.

## TD-017 — Translation percent + in-app audio chooser (0.9.0, field defects, 2026-11-28)

Two field reports from the owner's own use, fixed in the same
round by his order («الان تعديل وبناء نموذج medium مع
المشاريع معا»):

1. A 113-cue SRT translation showed no percentage anywhere;
   he cancelled blind. The per-cue count already existed
   (TranslateJobState.Translating done/total) — what was
   missing was the percent and a notification that carried it.
   Now the m5_translating string itself carries the percent in
   both the tool UI (over the existing progress bar) and the
   foreground notification, and progress notifications update
   on whole-percent changes instead of a one-second clock: at
   most 100 updates per job, each carrying a number he can act
   on. The sentence-by-sentence rule and the NLLB engine are
   untouched.

2. The 0.7.1 audio-import steering (TD-012's
   EXTRA_INITIAL_URI towards Downloads) did not land on his
   audio files in his file manager — field verdict negative.
   The transcription audio import's first door is now an
   in-app chooser over MediaStore's audio index (name +
   duration, newest first, capped at 100), feeding the picked
   content URI into the existing import path unchanged. It
   needs a runtime permission the app never needed before —
   READ_MEDIA_AUDIO on API 33+, READ_EXTERNAL_STORAGE
   (maxSdkVersion 32) below — declared in the manifest and
   requested only when he taps the audio import. Denial falls
   back to the existing system picker automatically, and the
   picker remains a visible secondary button («منتقي النظام»)
   in both import states; an empty library says so and offers
   the same door. The video import flow is unchanged.
   Refinement (same round, the owner's follow-up): each
   chooser row also names the folder the file lives in —
   MediaStore RELATIVE_PATH on API 29+, derived from the
   legacy path column below it — because his audio is
   scattered across many folders and the single gathered
   list must say where each file sits while he picks.

## TD-018 — Saves split by output type: video to the Studio, audio to Downloads (0.9.0, owner's order, 2026-11-28)

TD-012 moved every save into Downloads after the owner's MP3
went invisible in a Gallery collection. His correction of
2026-11-28 splits the rule by what is being saved: «عند حفظ
الفيديو تكون خانه الحفظ مكتوبه حفظ في مدير الملفات قم
بتعديلها الى الحفظ في الاستوديو، وحفظ الصوتيات الحفظ في مدير
الملفات». The label and the destination move together — a
button never promises one place and delivers to another.

What changed: a new media/GallerySaver.kt publishes video
outputs through MediaStore.Video into Movies/VideoAIStudio
(the collection the system Studio/Gallery shows) and returns
the content URI, mirroring DownloadsSaver's contract, so the
TD-016 Projects registration works unchanged on both paths.
The document-picker fallback is kept for both. Classified by
the output file itself: MediaTools TRIM and COMPRESS (MP4)
and both AudioTools outputs (the denoised and enhanced clips
are MP4 video — cleaned audio remuxed with the untouched
video stream) now save with the button «الحفظ في
الاستوديو» / "Save to Studio" and confirm «حُفظ في
الاستوديو ✓». MediaTools EXTRACT (MP3/WAV) is untouched:
Downloads, «حفظ في مدير الملفات», «حُفظ في التنزيلات ✓» —
the 0.7.1 behaviour exactly. Text outputs are outside the
split: transcription/translation exports go where the owner
picks in the document picker, and the translation auto-save
still writes its SRT/TXT to Downloads as before.

## TD-019 — Translation stop that stops, visible load progress, and stale-text corrections (0.9.1, 2026-11-28)

**HEADLINE — the defect that outranked the other four.** The
owner's 0.9.0 screenshot showed the engine log tail:
«فشل تحميل نموذج الترجمة: Uncaught SyntaxError: Cannot use
import statement outside a module». Root cause, proven by
byte-level comparison: `mt/engines/mt.html` created the worker
CLASSIC (`new Worker('mt-worker.js')`) while mt-worker.js
opens with an ES-module import of transformers.min.js — a
classic worker dies parsing it, with exactly that error
string. The model therefore NEVER loaded: field translation
had been dead since M5 shipped in 0.6.0, invisible to CI
(which never executes a WebView) and to every host test. The
fix is one construction: `new Worker('mt-worker.js',
{ type: 'module' })` — the exact construction the owner's
voice translator ships (its index.html line 527) for the
identical worker and a transformers.min.js whose sha256 is
byte-identical to the copy pinned here (bcf7cf304e51f470…).
Audit of the same defect class: mt.html holds the ONLY
`new Worker(` in all web assets, and MtEngine's MIME mapping
already matches the voice translator's proven serving
(.js → text/javascript, .wasm → application/wasm,
.json → application/json), so no MIME change was needed.
Honest limit: removing the proven root cause is verified
statically; that the model now loads end-to-end and the
first cue translates can only be proven on the owner's
phone.

The remaining field reports from the owner on 0.9.0, each
root-caused from the shipped code before any change:

1. **Cancel did not stop.** ACTION_CANCEL only set a flag that
was consulted after `MtEngine.ensureLoaded()` returned and
between segments; the awaits themselves rode out the engine's
pathological ceilings (load 15 min, segment 20 min), so
«جارٍ الإيقاف» could hang for many minutes. Fix: a new
`media/AbortableAwait` — the bridge deferreds are awaited in
250 ms poll slices that check the owner's cancel flag, so a
stop lands in about a quarter second in BOTH phases. The
timeouts are untouched and still apply via withTimeout as
ceilings for the non-abort path, throwing the same
TimeoutCancellationException as before. Abort during a segment
abandons the await (the worker finishes that unit in the
background into a deferred nobody awaits; the engine stays
loaded and reusable). Abort during LOAD poisons the engine:
the next ensureLoaded destroys the WebView and recreates page
and worker from scratch rather than trusting a half-loaded
state. Translation semantics are unchanged — sentence by
sentence, same engine, same completeness guard, same saves.

2. **The load phase showed no progress.** The TD-017 cue
percent exists only in the Translating state, while the
owner's whole wait happens loading the ~950 MB NLLB model
behind a bare spinner. The worker already reported per-file
events; a new pure `media/MtLoadTracker` turns them into an
honest "file x of y": a file counts when the worker itself
reports it done (or at 100%), and the total is the fixed
7-file set fetchMtDeps pins (5 JSON + 2 ONNX — byte-weighted
percent was rejected because the WebView asset bridge does
not guarantee byte lengths, and no percentage may be
invented). LoadingModel now carries (filesDone, filesTotal,
currentFile); the tool UI draws the bar and count, and the
foreground notification carries the same numbers.

3. **Stale engine note.** `m4_engine_note` still said
"Whisper (small)" and "29-second parts" — the 0.9.0 engine
is medium and the pipeline decodes VAD speech chunks of up
to 25 seconds. Both locales rewritten with corrected facts
only, same structure and claims otherwise.

4. **Stale save claims in the transcription texts** (same
family, owner's order the same morning). `m4_howto_4` still
promised automatic saving to Downloads — false since 0.7.0
made transcription saves manual; rewritten in both locales
as a plain brief fact (save it yourself with the two export
buttons, wherever you choose), with no narration of the
change. The audit of its siblings found `m4_notif_done_saved`
and `m4_autosave_note` making the same false claim but with
zero usages left in the tree — both removed from both
locales. The m5 strings were NOT touched: translation
auto-save still exists, so its claims remain true.

## TD-020 — Translation confesses, transcription counts, input preview (0.9.2, 2026-11-28)

**Field fact that forced this release.** TD-019's headline
fix is FIELD-PROVEN on the owner's phone: the NLLB model
loads with its file counter running, a 118-cue EN→AR job
ran to completion and auto-saved — the first end-to-end
translation completion in the tool's history. But the
saved output was the English source verbatim for every
segment: every unit had fallen into the worker's
completeness guard (two empty attempts → pass the source
through visibly). Static comparison against the owner's
field-proven voice translator showed the whole chain
identical — worker file, transformers.min.js sha, the 7
pinned model files, the bridge protocol, the FLORES
language mapping, CorrectionMemory, the service loop — so
the failure lives inside the worker's per-unit generation
on his device, and it was INVISIBLE because
`translateOnce` swallowed the real error
(`.catch(function () { return ''; })`) and an empty
`translation_text` is indistinguishable from an exception.
0.9.2 is a diagnostic + honesty release: it makes the
engine confess. It does NOT fix the empty translations —
no speculative cure is attempted; the cure ships in a
later version once the real error is known, and the
owner's screenshot of the new Failed message is the input
to that root-cause fix.

1. **The worker stops swallowing** (`mt-worker.js`).
`translateOnce` now resolves `{text, error}`: an exception
is recorded as `name + ': ' + message`; a resolved-but-
empty `translation_text` stays EMPTY with error null. Each
unit therefore ends in exactly one of three outcomes —
OK (non-empty translation), EMPTY (pipe resolved, no
text), ERROR (pipe threw). The completeness guard's
behaviour is byte-for-byte the old behaviour (retry once
on empty/error, then pass the source unit through);
only its bookkeeping changed. `mt-done` gains
`diagnostics: {unitsTotal, unitsOk, unitsPassed,
firstError, srcLang, tgtLang}` — unitsPassed counts units
whose final result is the passed-through source, firstError
is the first recorded exception string of the request or
null when every failure was EMPTY-only, and the languages
are echoed back exactly as received so a mapping fault
would be visible too. `mt-partial` is unchanged.

2. **Bridge + service aggregate honestly.** `MtEngine`
returns a `MtResult` (text + the six diagnostics fields);
the pending-deferred plumbing carries it; a missing
diagnostics object degrades to zeros/nulls — nothing is
invented — and whole-request `mt-error` behaviour is
unchanged. `TranslateService` aggregates across the job
(segmentsTotal, fully-passed, partially-passed, first
non-null firstError). Segments served from
CorrectionMemory are NOT pass-throughs and count in
neither bucket, only in the total. The end-of-job
decision is a pure function, `TranslateOutcome.outcome`
in `TranslateFix.kt`:
   - every engine-served segment fully passed → **Failed**,
     never a fake Done: the message states plainly that
     every part came back untranslated, plus the firstError
     verbatim when one exists, or the fact that the engine
     reported no error and every result was empty. A
     Failed job is NOT auto-saved.
   - some segments fully or partially passed → Done as
     before (auto-save kept), PLUS a visible warning line
     on the Done screen and in the final notification with
     the owner's prescribed count text («مرّت X من Y مقاطع
     دون ترجمة — بقي نصها الأصلي كما هو»).
   - none passed → Done clean, exactly as before.
   New strings both locales: `m5_err_all_passed`,
   `m5_err_all_empty`, `m5_passed_warning`.

3. **Transcription percent** (owner's field report on
0.9.1, same visibility family as TD-017). Medium Arabic
quality was judged «جميل», but «لا يظهر عداد التقدم»:
`m4_transcribing` never got the percent TD-017 gave
translation, and `m4_extracting` showed a bar fraction
with no number. Both strings now carry the percent
(transcribing mirrors `m5_translating` exactly;
extracting takes the existing fraction ×100, rounded),
and every call site — tool UI and both service
notifications — passes it. **Known limit, stated plainly:
no sub-chunk progress is fabricated.** Sherpa decodes a
whole speech chunk per call, so the percent counts
completed chunks exactly as translation counts completed
cues; a 24-second clip is ONE chunk and reads 0% then
100%.

4. **Input preview player** (owner's explicit order,
screenshot-backed: he imported a WhatsApp voice note,
AUD-20260913-WA0002.opus, and found no way to hear it).
In the Transcribe tool's loaded state, under the input
card: Play/Pause («استماع» / «إيقاف مؤقت»), Stop, and an
elapsed/total readout refreshed while playing. Audio
plays through a platform MediaPlayer prepared from the
imported content URI; a file carrying a video track —
decided by its own inspection (`VideoInfo.videoMime`),
never by file extension — also shows its picture in a
bounded VideoView with the same controls. Works with
content:// URIs from both the in-app chooser and the
system picker. Lifecycle discipline: the player is
released when the input changes or the screen leaves
composition, and paused when a transcription job starts.
A prepare/decode failure (an exotic codec) shows one
honest line («تعذّر تشغيل هذا الملف») — the VideoView
error listener returns true so the platform's own dialog
never appears — and can never crash or block
transcription. New strings: `m4_preview_play`,
`m4_preview_pause`, `m4_preview_stop`, `m4_preview_failed`.
**Phone-only verification, stated honestly: opus decode,
VideoView rendering and the lifecycle on the owner's
Samsung can only be proven on his device; the code is
type-checked locally and in CI, playback itself is
IMPLEMENTED — NOT VERIFIED until his field test.**

**Verification.** Worker JS: `node --check` clean, plus a
node harness running the REAL shipped worker against a
stubbed pipeline — 18/18 (mixed OK/EMPTY/ERROR request:
unitsTotal 3, unitsOk 1, unitsPassed 2,
firstError "TypeError: stub boom", languages echoed,
pass-through text preserved; EMPTY-only → firstError
null; all-OK → clean). `TranslateOutcome`: host harness
8/8 and a JUnit twin (8 tests) in CI's
testDebugUnitTest. Existing suites re-run green:
SpeechChunks 32/32, SpeechGate ALL PASS, Projects 16/16,
MtLoadTracker + AbortableAwait 14/14. Full local
type-check of all 35 app sources with the Compose
compiler plugin: zero errors. Strings parity 187/187
exact key sets; aapt2 compiles both locales clean; the
manifest still carries no INTERNET permission.
Translation semantics, the module-worker fix,
AbortableAwait, MtLoadTracker, Projects, medium ASR,
all save behaviour and timestamps are untouched.

## TD-021 — Arabic is arb_Arab: the translation root cause (0.9.3, 2026-11-28)

**The confession arrived.** 0.9.2's diagnostics worked
exactly as designed: on the owner's first field run the
job ended Failed — honestly, with no fake save — and its
message carried the engine's first real error verbatim:

`Error: Target language code "ara_Arab" is not valid.
Must be one of: {ace_Arab, ..., arb_Arab, ...,
eng_Latn, ..., hin_Deva, ...}`

The valid set contains **arb_Arab**. It does not contain
ara_Arab. Arabic was the only broken code.

**Root cause.** When M5 was ported in 0.6.0, the
UI→FLORES map was written fresh in Kotlin
(`MtLanguages` in `media/MtEngine.kt`) instead of being
copied from the field-proven voice translator, and one
entry slipped: `"ar" to "ara_Arab"`. Every Arabic
request therefore threw inside the worker on its first
unit. From 0.6.0 to 0.9.1 the old worker swallowed
per-unit errors, so the throw was invisible and the
guard's pass-through made jobs "succeed" holding the
source text; TD-019's module-worker fix let the model
load and jobs complete end-to-end, but the output was
still the source — until TD-020's diagnostics surfaced
this error on the first run that could report it.

**Evidence chain (each link checked, none assumed).**
(1) The field error above, screenshotted from the
owner's phone 2026-11-28 10:40. (2) The model's OWN
tokenizer — `tokenizer.json` of Xenova/
nllb-200-distilled-600M, the exact model this app
downloads with pinned hashes: `arb_Arab` is present in
its vocabulary, `ara_Arab` is absent; the other four
app codes (eng_Latn, hin_Deva, urd_Arab, tur_Latn) are
all present — Arabic was the only invalid entry.
(3) The field-proven voice translator's map
(`app/index.html`): `ar: { ..., nllb: 'arb_Arab' }` —
the reference the 0.6.0 port should have copied.
(4) Repo-wide grep before the fix: exactly ONE
occurrence of the bad code existed, MtEngine.kt's map.

**The fix.** One word: `"ar" to "ara_Arab"` →
`"ar" to "arb_Arab"`. Nothing else in the map changes;
no string changes at all in this release.

**Regression lock.** `MtLanguagesTest` (JUnit, runs in
CI's testDebugUnitTest) asserts the map equals exactly
{ar→arb_Arab, en→eng_Latn, hi→hin_Deva, ur→urd_Arab,
tr→tur_Latn} — the five codes verified against the
tokenizer above. A future edit that drifts the map away
from the model's contract now fails the build instead
of failing silently on a phone.

**Lesson.** A language-code map is part of the model's
contract, not a detail to write from memory: verify
every code against the model's own tokenizer before
shipping, exactly as model files are hash-pinned. And
the meta-lesson of the whole arc: the defect survived
three releases because the error was swallowed — the
0.9.2 diagnostics stay permanently, because they are
what caught this.

**Phone-only remainder, stated honestly.** The code's
validity is proven here (tokenizer + reference +
regression lock). What only the owner's phone can prove
is the generation itself — NLLB's Arabic output quality
and speed on his Samsung. His re-run of the same EN→AR
job is the verdict: Arabic text in the result box is
the first true end-to-end translation in the app's
history.

## TD-022 — Field polish: a named load, a counter born at planning, manual-only translation saving (0.9.4, 2026-11-28)

Three items, every one of them ordered by the owner from
his 0.9.2 field runs on 2026-11-28. Nothing else moved:
the 0.9.2 diagnostics and honesty machinery and the
0.9.3 arb_Arab fix are untouched.

**Item 1 — transcription: the load has a name, and the
counter is born at planning.** Field report: «عند تفريغ
فيديو او صوت لايظهر عداد التقدم» — transcribing a video
or audio file shows no progress counter. The mechanics,
verified in the code: `AsrEngine.transcribe` began with
`recognizerFor(language)` — building the sherpa
recognizer over ~946 MB of medium model — then ran the
VAD pass and the chunk planning, and the FIRST
`onProgress` fired only after the first chunk had
decoded. Until then the job sat in `Transcribing(0,0)`,
whose UI fallback was the generic «تجهيز الملف...» over
a 0% bar. On a short clip that invisible stretch is most
of the job, so the counter effectively did not exist.

The fix has three parts. (a) The load is split out:
`AsrEngine.prepare(language)` performs exactly what
`recognizerFor(language)` does, with its caching —
idempotent, a no-op when the recognizer for that
language exists; `transcribe`'s internal call becomes
the cached no-op. (b) `TranscribeService.runPipeline`
runs the load as a new state, `TranscribeJobState.
LoadingEngine`, between extraction and transcription,
shows «جارٍ تحميل نموذج التفريغ...» on screen and in the
notification with an indeterminate indicator — no
percent, because the native load reports none and none
is fabricated — and checks the cancel flag the moment
`prepare` returns, finishing Cancelled BEFORE any VAD
or decode. A defensive `isCancelled()` check also sits
immediately after the internal `recognizerFor` call in
`transcribe`. (c) The counter is born at planning:
`transcribe` now calls `onProgress(0, chunks.size)`
immediately after the chunk plan is built — on both the
VAD path and the fallback-windows path — before the
decode loop. The remaining `Transcribing(0,0)` window
(VAD + planning) is labelled honestly as «جارٍ تحليل
الكلام...» (`m4_analysing`) in the UI fallback and in
the notification, replacing the generic preparing text.

**Item 2 — transcription cancel states its limit.**
Field report: «وعند الالغاء يتوقف عند جار الايقاف» —
cancelling seems to hang at «جارٍ الإيقاف...». A cancel
pressed during the model load must wait out the load:
recognizer construction is a single native call and
cannot be cut mid-way safely. Item 1's post-load check
bounds the wait to the load remainder plus ZERO decodes
— the job stops before any further work. What was
missing was the statement of that limit: the
Transcribing screen's Cancelling state now carries a
smaller line under «جارٍ الإيقاف...» — `m4_cancelling_
hint`: «يُستكمل الإيقاف عند أول نقطة آمنة — تحميل
النموذج أو فكّ جزء جارٍ لا يُقطع من المنتصف.» The
translation Cancelling gets no such line: its waits are
AbortableAwait slices and land in ~250 ms, so there is
no limit to confess.

**Item 3 — translation saving is manual-only.** The
owner's failed 0.9.2 run saved nothing (the TD-020
honesty rule), and HowTo item 5 still claimed the
translated SRT + TXT "are saved automatically to
Downloads" — a claim his own run had just disproved.
Offered both corrections, he chose (2026-11-28 10:50):
«اجعل حفظ الترجمة يدويًا فقط مثل التفريغ، وأزل الحفظ
التلقائي» — make translation saving manual-only like
transcription, remove the auto-save. That mirrors his
0.7.0 transcription rule exactly: the owner's standing
preference is that nothing is written until he presses
the button himself.

So: `TranslateService.autoSave()` and `writeDownload()`
are deleted entirely; no file is written at job
completion for DoneClean or DoneWithWarning; the Done
state no longer carries an `autoSaved` flag; the final
notification is the one plain text (`m5_notif_done` —
"open the app to see and export it"); the Done screen's
auto-save note is gone. The two export buttons (TXT,
SRT) — which operate on the in-memory Done result and
were field-used — are the only save path. `m5_howto_5`
is rewritten truthfully in both locales, opening with
the same sentence as transcription's corrected
`m4_howto_4` ("save the result yourself with the two
export buttons (TXT and SRT), wherever you choose"),
and keeping its other two facts, which remain true: the
⚠ line naming parts whose numbers need his check, and
the correction-memory sentence. The two strings that
existed only to claim the auto-save — `m5_notif_done_
saved` and `m5_autosave_note` — are removed from both
locales (the 0.9.1 precedent). Parity: 188/188.

**Projects coherence.** Translation works joined
Projects at auto-save time (0.9.0, TD-016). The
registration point moves to where saving now happens:
TranslateTool's manual export. That hook already existed
— the save launcher registers `ProjectKind.TRANSLATION`
with the picked document's URI when the copy finishes,
the exact pattern transcription's manual saves use — so
removing the service-side registration leaves precisely
one registration per exported file, and an unexported
translation registers nothing. The Projects model is
unchanged.

**Phone-only remainder, stated honestly.** What is
proven here: the code paths, the state machine, the
strings, the compile, the suites. What only the owner's
phone can prove: how long the named loading phase
actually lasts on his Samsung, whether the counter's
birth at planning reads as promised on a short clip,
and how the bounded cancel FEELS — the load remainder
is still a wait, now a named and bounded one.

## TD-023 — Detached decode: poison-and-drain, a process gate, and a live chunk clock (0.9.5, 2026-11-28)

The radical transcription-responsiveness release, ordered
by the owner after his 0.9.4 field runs («ما زالت مشكلتنا
في التفريغ الصوتي: العداد يقف مع القيمة الظاهرة في الصورة
ولا يتحرك، وعند الإلغاء جارٍ الإيقاف يأخذ وقتًا طويلًا —
أرجو إيجاد حل جذري»). One item-set only; translation, the
diagnostics, the planning math and the media tools are
untouched, and the atoms stay at 25 s (shrinking them is
an unmeasured hypothesis the parent explicitly excluded).

**The root.** A single chunk's sherpa `decode()` is one
long, opaque, uninterruptible native call. Until 0.9.5
the job thread sat inside it, so (a) the progress counter
had nothing to count during a chunk, and (b) a cancel
pressed mid-chunk waited for the whole decode — 0.9.4
named the phases and birthed the counter at planning,
but the atom itself stayed opaque and binding. This
release separates the decode from the screen entirely.
Total transcription time does NOT change; responsiveness
does. That non-claim is part of the decision.

**Thread confinement.** The whisper recognizer's whole
life — construction (`recognizerFor`), every stream's
create/accept/decode/result/release, and the recognizer's
own release — happens on ONE dedicated single-thread
executor owned by the new `media/DecodeCoordinator`. The
job thread never touches sherpa whisper objects; it
submits tasks and polls their futures in 250 ms slices
(the `AbortableAwait` pattern and its `MtAbortException`
signal, applied to a `CompletableFuture` and WITHOUT
AbortableAwait's timeout ceiling — that ceiling exists
for the MT bridge; a decode has no honest ceiling, see
the residual bound below). The silero VAD pass stays on
the job thread as before: a separate object, already
cancel-aware.

**prepare(language, isCancelled).** Construction is
submitted to the decode thread and awaited in slices.
The native build cannot be cut, but the await can: a
cancel during the load returns false at once, the
service's post-load check finishes Cancelled, and the
construction completes on the decode thread into a
ready-but-unused recognizer — harmless, released at
engine close. Abandoning a construction await never
poisons.

**Per-chunk decode.** Each planned chunk is ONE task
(stream create → accept → decode → result → release)
returning its text; the job thread awaits it in slices.
Completion follows the pre-0.9.5 flow exactly
(SpeechTextFilter, segment append, progress callback).

**Abandon + poison.** If the cancel flag rises while
awaiting a chunk, the job thread ABANDONS the await
within one slice (host-measured: 102 ms after the flag
rose, against a fake 10 s decode) and `transcribe`
returns its partial list promptly — the service's flag
check finishes Cancelled and discards the partials, as
a boundary cancel always did. The engine is now
POISONED: the orphan still runs on the decode thread;
when it returns, its result is discarded, its stream is
released by the task itself, and the drain callback
releases the recognizer and the process gate, clears
the poison, and — if the engine was closed meanwhile —
runs the close's finalise and shuts the executor down.
No new decode may ever start on a poisoned engine.

**The process gate — never two recognizers.** A
companion-level fair semaphore in DecodeCoordinator
guarantees at most one recognizer alive in the process
across engine instances (services are recreated per
job; the process is not). A fresh engine's prepare
acquires the gate before constructing; while a poisoned
predecessor drains, it waits — polling its own cancel
hook, so a cancel during that wait aborts the new job
cleanly while the orphan drains regardless. The gate
frees ONLY when the predecessor's recognizer is
actually released (the drain, or a normal close).

**Engine close.** `TranscribeService` still caches `asr`
per service instance. `AsrEngine.release()` releases the
VAD directly (job-thread object) and closes the
coordinator with a finalise that releases the recognizer
and the gate on the decode thread — submitted behind any
queued work, or deferred to the drain when poisoned. No
recognizer is leaked without a scheduled release.

**The live clock.** `TranscribeJobState.Transcribing`
gains `chunkElapsedSec`. The service tracks (done,
total, chunkStartMs) as the single source: the (0,total)
birth and each progress callback restart the current
chunk's clock; a 1-second ticker coroutine, alive only
while the job is in Transcribing and never fighting a
registered cancel, re-emits the state with the elapsed
seconds and refreshes the notification's text with the
same clock at most every ~2 s (its bar already carries
done/total; the existing throttle is respected). The
screen shows, under the unchanged counter line,
`m4_chunk_elapsed` — «جارٍ فكّ هذا الجزء منذ %1$s» —
rendered by the existing pure `formatDuration` (the
preview player's helper; m:ss, h:mm:ss beyond an hour).
A chunk has no internal progress to report; the honest
moving number is how long the atom has been cooking.

**The cancelling hint, rewritten to the new truth.**
`m4_cancelling_hint` now reads: «تتوقف الشاشة فورًا؛
وأي فكّ جارٍ يُنهي نفسه في الخلفية وتُرمى نتيجته.» /
"The screen stops at once; any decoding in flight
finishes in the background and its result is
discarded." The 0.9.4 "first safe point" wording is
gone — it described a wait this release abolished.

**Residual bound, stated plainly.** If a native decode
were to hang FOREVER, transcription would stay gated
until process death: the orphan never returns, the
drain never runs, the gate never frees. There is no
fake timeout and no unsafe kill — interrupting a native
call mid-flight risks corrupting the recognizer for
every later job, which is worse than the wait. In
practice a decode of at most 25 s of speech is finite;
the bound exists so the design's one unfixable case is
named, not hidden.

**Verification.** The orchestration is host-tested
against the REAL shipped `DecodeCoordinator` (harness in
vas-host-test/mt095, 28/28): (a) a cancel during a fake
10 s decode freed the awaiting side 102 ms after the
flag rose (bound: ~300 ms); (b) the orphan's completion
ran the drain, freed the gate, and a second coordinator
acquired it in 1 ms; (c) three normal decodes returned
their results and progress in order; (d) a gate wait
during a predecessor's drain aborted on its own cancel
in 501 ms (flag at 300 ms + one slice) while the orphan
drained regardless, and the gate was free afterwards; a
construction abandon does not poison; `formatDuration`
renders the clock (0:00, 0:07, 1:05, 10:00, 59:59,
1:01:01, negative clamped). A JUnit twin
(`DecodeCoordinatorTest`, shorter sleeps) runs the same
invariants in CI, and FormatTest gained the clock cases.
Existing host suites re-run green: SpeechChunks 32/32,
SpeechGate ALL PASS, Projects 16/16, mt091 14/14,
TranslateOutcome 8/8, MtLanguages 8/8, worker node
18/18. Full local type-check: all 36 app sources, zero
errors. Strings parity 189/189 (one addition:
`m4_chunk_elapsed`; one rewrite: `m4_cancelling_hint`),
aapt2 clean in both locales, `ara_Arab` in code still
0, no INTERNET permission.

**Phone-only remainder, stated honestly.** What is
proven here: the orchestration mechanics against fake
decodes, the compile, the suites, the strings. What
only the owner's Samsung can prove: real medium decode
durations per chunk, how the instant cancel FEELS, how
long a real drain takes after an abandoned long chunk,
and whether the ticking clock reads as promised on his
short clips — his original complaint case.

## TD-024 — Overlapped voices: clause-level cue placement and a minimum cue floor (0.9.6, 2026-11-28)

The phase-closing build, ordered by the owner after 0.9.5
was field-confirmed («نجح الأمر مبروك، ولكن تبقى مشكلة
تداخل الأصوات في الترجمة — بعدها نغلق هذه المرحلة»).
One file's mechanics only: `media/SubtitleSegmenter.kt`.
Everything else is frozen.

**The defect, mechanically.** Translation never retimes
cues, so the drift and interleave the owner sees in
translated subtitles is inherited from the transcription's
cue placement in overlapped-speech regions. Overlapped
voices produce ONE long unbroken VAD span (no pauses)
holding many sentences, and whisper returns
under-punctuated run-on text for the mixture.
`SubtitleSegmenter.distribute` placed sentences by global
character-length proportion, so (1) a single huge sentence
became one huge cue pinned to a wide proportional window —
a guess that visibly drifts — and (2) very short
interjections got sub-second windows that flicker. Cues
were already monotonic and non-overlapping by
construction; this pass tightens PLACEMENT granularity
and readability inside spans without breaking that.

**Change 1 — clause-level splitting of over-long
sentences.** Before distribution, `splitClauses` splits
any sentence longer than 84 characters at clause
boundaries, in this priority: '،', ',', '؛', ';', '—',
'–', and finally ' و ' (space-waw-space). Boundary
punctuation stays attached to the PRECEDING piece; the
conjunction stays attached to the FOLLOWING piece, as
Arabic reads. Within one boundary kind, the cut nearest
the piece's midpoint is chosen. A split is usable only
when both sides keep at least 20 characters (no
shredding); a sentence with no usable boundary stays
whole and is never cut mid-word. HARD INVARIANT:
splitting loses and adds nothing — rejoining the pieces
in order reproduces the original sentence exactly,
character for character, separators included. The pieces
flow into `distribute` as individual sentences; the
sub-cues carry no spans, exactly as distribute's output
was already shaped.

**Change 2 — a minimum cue duration floor of 0.8 s.**
After a span's group is placed by the existing logic, any
cue shorter than the floor is extended by borrowing time
from the other cues of the same span: the FOLLOWING cues
first (nearest first), then the preceding ones — the
preceding fallback exists for a short cue whose following
neighbours are themselves sub-floor, where the time can
only come from earlier in the same span. A donor never
drops below the floor itself. If every donor is already
at the floor, the short cue grows into the span's unused
room. Borrowing never crosses the span's bounds, never
creates overlap or a negative duration, and never
reaches into a silence gap. THE FLOOR YIELDS when the
span cannot fund it: if the span is shorter than
cues × 0.8 s, the existing proportional placement for
that span stands unchanged. When neither the cap nor the
floor binds, behaviour is identical to 0.9.5's
segmenter — verified, not hoped (see below).

**Honest scope.** This tightens cue placement for
app-produced transcriptions; imported SRT files keep
their own timings. Two voices truly simultaneous in the
recording still share one span and one mixed text
stream — no diarization or source-separation model
exists in this offline stack, and that residual is a
physical limit, recorded here as the phase's known
limit at closing.

**Verification.** JUnit (`SubtitleSegmenterTest`, runs
in CI) plus a host twin harness against the REAL shipped
segmenter (vas-host-test/mt096, 47/47): (a) the
text-preservation invariant holds for Arabic and English
samples across every boundary kind, including a ' و '
case (the conjunction opens the following piece) and a
no-boundary case that stays whole; (b) one 25 s span
carrying 10 alternating short sentences yields 10 cues,
monotonic, pairwise non-overlapping, every cue ≥ 0.8 s,
all inside the span; (c) one unpunctuated 303-character
run-on over a 20 s span yields 5 cues whose texts rejoin
to the original sentence exactly, every cue text ≤ 84
characters; (d) ALL pre-existing SubtitleSegmenterTest
cases pass UNCHANGED — no expectation was edited. Two of
them now exercise the new code: the dialogue block's
floor binds (its shortest cue, «Yep.», was 0.42 s under
the old placement and is exactly 0.8 s now; count,
texts, endpoints and contiguity are unchanged), and the
voice-spans case is bit-identical because the floor
never binds there. A floor-yield case (3 cues in a 2.0 s
span) keeps the proportional placement. Existing host
suites re-run green: SpeechChunks 32/32, SpeechGate ALL
PASS, Projects 16/16, mt091 14/14, TranslateOutcome 8/8,
MtLanguages 8/8, DecodeCoordinator 28/28, worker node
18/18. Full local type-check: all 36 app sources, zero
errors, 313 classes — identical to 0.9.5, as expected
for a change inside one existing object. Strings parity
189/189 exact key sets — NO string changes in this
release; aapt2 compiles both locales clean; `ara_Arab`
in code still 0; no INTERNET permission.

**Phone-only remainder, stated honestly.** What is
proven here: the splitting invariant, the floor's
placement guarantees, and non-regression, all against
the shipped code. What only the owner's ear can prove:
the felt sync on real overlapped film dialogue. The
synthetic placement gains are what this build claims —
nothing more.

## TD-025 — The transcription correction station: words corrected inside their timed cues (0.10.0, 2026-11-28)

Ordered by the owner as a big item after the 0.9.x phase
closed by his word: «لدي فكرة — لماذا لا ننسخ النص المفرغ
ونقوم في إصلاح كلماته لغوياً وبعدها نحوله ملف SRT» —
take the transcribed text, fix its words linguistically,
then make the SRT from the fixed text. The scope he
approved by name: a correction screen for the timed
cues, preview at the cue's moment, find & replace across
all cues, a correction memory for transcription, a
narrow automatic-fix mechanism, and correction feeding
everything downstream. The exclusions he approved with
it: no retiming, no cue split/merge, no diarization, no
ASR engine/model change, no general rewriter.

**The one engineering fact that shapes the build.**
Timings live in the cue structure, not in the text. The
naive form of the idea — copy the plain text out, fix
it, convert it back to SRT — throws every timing away,
and rebuilding them from bare text would re-create the
proportional-placement error measured in mt097 (mean
0.26 s, max 0.65 s) or worse. So the station corrects
the words INSIDE their timed cues: the SRT that comes
out carries the original timing lines byte for byte,
and only the text lines change.

**The structural timing lock.** The pure core
(`media/TranscriptionCorrection.kt`) accepts segments
plus text-keyed edits and returns segments built with
`AsrSegment.copy(text = …)` — start, end and speech
spans are the input's own values, and no function in
the layer takes a timing as a parameter, so no caller
can retime a cue even by accident. The screen's
editing state is a list of texts only, one per cue;
timings are not merely displayed read-only, they are
never in the room. The service enforces the other
half: `TranscribeService.applyCorrectedSegments`
replaces the Done state only with a list of the SAME
size — correction can neither add nor remove a cue.

**The six parts.** (1) The correction screen
(`ui/CorrectionTool.kt`), entered from the
transcription Done state by a labelled button: one
card per cue — its time range shown, its text editable
in place. (2) Hear-the-cue preview on the proven
InputPreview pattern (0.9.2): MediaPlayer for audio, a
bounded VideoView when the file's own inspection says
it carries video; tapping a cue seeks to its start and
playback pauses at its end (a 200 ms poll, the input
preview's rhythm). When the screen was recreated and
the imported file forgotten, there is no preview and
the station simply works without it — correction never
depended on it. (3) Find & replace across all cues:
literal `String.replace` — no regex, no word
boundaries, single pass — with the count of cues that
WILL change shown live before applying and the count
that DID change shown after. (4) A correction memory
for transcription, mirroring the translation design
(TD-006 Layer 3): pairs harvested at save time under
`CorrectionMemory.key`, stored in SharedPreferences
(`TranscribeService.CORRECTION_PREFS`, the counterpart
of `translation_memory`); when the same recognized
text recurs, the stored correction is OFFERED on the
cue, visibly marked as his memory — applied only on
his tap, dismissed on his tap, never silent. (5) The
Layer-1 mechanism, `applyRules`, runs at the station's
door over `BUILT_IN_RULES` — which ships EMPTY, and
the emptiness is the honest part: a rule may enter
only with its own measured evidence on whisper-medium
output, no such evidence exists in this project today,
and the voice translator's rules belong to a different
model and were not imported. The live source of fixes
is the owner's memory (part 4), applied by his hand.
There is no general linguistic rewriter in this build,
by the approved scope and by the standing design
(a corrector that invents is worse than an error that
shows). (6) Correction precedes translation: the
corrected list becomes THE transcription result — the
Done state itself is replaced — so the SRT/TXT
exports are built from corrected cues and the
translation tool's in-memory source (which reads the
Done state) receives the corrected text. An already
imported SRT, or a translation source the owner had
already picked from an older transcription, is not
retro-changed: source selection keeps its existing
semantics, and re-picking «the last transcription»
reads the corrected cues.

**Verification.** Host harness on the REAL shipped
files (vas-host-test/mt100, 39/39): (a) after text
edits, replace-all, rule sweeps and memory application
— and after the full chain the screen performs — the
timing fingerprint (every start, end and span) is
identical to the original's; out-of-range edits are
ignored; untouched cues are the same objects. (b)
Replace-all counts and contents exact on Arabic and
English samples, including the guards (empty needle,
find == replacement), single-pass growth (a replacement
containing the needle is not rescanned) and literal
substring semantics. (c) Memory: a taught pair is
offered on recurrence at the right index and changes
nothing by itself; a tap applies it with timings
intact; blank/unchanged edits and size mismatches
teach nothing; the whitespace-normalised key still
offers. (d) The corrected SRT's timing and index lines
are byte-identical to the uncorrected export's, its
text lines differ exactly where edited, and the TXT
reflects the corrections. JUnit twin
(`TranscriptionCorrectionTest`, 14 tests) runs in CI
with the full suite. Full local type-check: all 38 app
sources, zero errors, 333 files in the check jar (313
classes at 0.9.6; the growth is the two new files and
their composables). Strings parity 203/203 — exact key
sets in the same order; aapt2 compiles both locales
clean; `ara_Arab` in code still 0; the manifest is
untouched and still declares no INTERNET permission.

**Phone-only remainder, stated honestly.** What is
proven here: the timing lock, the sweep exactness, the
memory semantics and the export identity, all against
the shipped code, plus CI's full build and test suite.
What only the owner's hands can prove: the station's
feel on a real film's transcription — correcting a cue
while hearing it, teaching a fix and meeting it again
in the next file. The synthetic guarantees are what
this build claims — nothing more.

## TD-026 — Work drafts and the translation correction station: the translator inside the corrector (0.10.1, 2026-11-28)

Ordered by the owner after his first field session on
0.10.0, in his words: «لقد تعبت والله — عندما خرجت من
المصحح اللغوي اختفى كل شي ولم أحفظ ملف SRT، وبحثت في
المشاريع ولم أجده» (he exited the corrector and
everything was gone; no SRT saved; nothing in Projects),
and «يجب أن يكون هناك مترجم أوفلاين في المصحح» (there
must be an offline translator inside the corrector).
Two parts, approved by name; nothing else was built.

**Part A — the work draft.** The 0.10.0 loss was
structural, not a bug in one screen: a finished result
lived only in the services' in-memory state, and
Projects registers only manual exports (TD-016), so
leaving the tool — or the app dying — discarded the
work itself. The fix is a draft, and the draft's
boundary is the decision: a draft is app-internal
working state (filesDir/transcription_draft.json,
filesDir/translation_draft.json, written by
DraftsRepository over the pure WorkDrafts models). It
is written when a job finishes and at every
correction-station save; it is cleared when a new job
starts; opening a tool idle restores it as the Done
state under a visible «مسودة مستعادة» note. A draft
NEVER writes to Downloads or MediaStore, NEVER
registers a Project, and NEVER exports anything — the
owner's manual-save rule (0.7.0, TD-022) is untouched,
because what he ordered then was that no FILE appear
without his tap, not that his work be fragile. The
draft model is pure Kotlin with hand-rolled JSON in
the ProjectStore discipline; doubles round-trip via
Double.toString/parseDouble, so a restored result's
segments are byte-exact in text and bit-identical in
timing (host harness mt101, section a). A corrupt or
foreign draft file reads as no draft at all.

Restore edges, stated plainly: the draft stores the
source media URI when known. MainActivity's 0.5.5
restore usually re-attaches the last imported file on
its own; the tools additionally re-inspect the draft's
URI when nothing is attached. If the URI is no longer
readable, the result, its exports and both stations
work unchanged — only hear-the-cue is unavailable, the
TD-025 forgotten-file degradation. Uninstalling the
app (required between CI-signed builds) clears drafts
and both correction memories together with all app
data, as before.

**Part B — the translation correction station.** The
mirror of TD-025 for a finished translation
(ui/TranslationCorrectionTool.kt over the pure
media/TranslationCorrection.kt): each cue card shows
the SOURCE text read-only above the editable
translation; timings are locked by the same structural
discipline (text-keyed edits only, rebuilt through
AsrSegment.copy; the source list is never an output).
Hear-the-cue works when the source media is known —
the translation tool now tells the service, before a
job starts, whether its source is the latest
transcription (whose media is the transcription's
input); an imported or merged SRT carries no media and
the button is honestly absent.

«أعد ترجمة هذا السطر» runs the existing MtEngine on
the cue's source text as a single unit — the unit
rules, the worker and the guard do not change — using
the station's own engine instance (the service's
engine is released with its job and is never borrowed;
TranslateJobState.Done now carries the job's language
pair so the station re-translates with the pair the
job actually used). The outcome is judged per cue by
TranslationCorrection.evaluate, TD-020's honesty at
cue level: a real rendering is OFFERED in the card and
replaces the cue's text only on his «اعتماد» tap —
applyOffer is the single path from an offer to a cue —
while a complete pass-through or a blank result is a
failure whose card shows the engine's first error
verbatim, and a partial pass-through offer states its
own count. Offering the passed-through source as a
"new translation" would repeat the masquerade TD-020
abolished.

Memory: station saves harvest into the EXISTING
translation CorrectionMemory with the existing
semantics — TranslationCorrection.harvest is the
segment-list form of CorrectionMemory.harvest, and
the mt101 harness proves the two produce identical
pairs from identical final texts. Suggestions key on
the source segment, as the translation job's own
lookup does, and apply only on tap. On save,
TranslateService.applyCorrectedSegments replaces the
Done result under the same size guard as
transcription's, so exports and the Projects
registration at manual export consume the corrected
cues with byte-identical timing lines.

Verification: host harness mt101 on the real shipped
pure files (WorkDrafts, TranslationCorrection,
TranscriptionCorrection, CorrectionMemory,
SubtitleFormat) — draft round-trips for both tools
including timing fingerprints, station timing lock and
source immutability, the offer/accept state machine,
and harvest equivalence; JUnit twins
(WorkDraftsTest, TranslationCorrectionTest) run in CI.
What only the owner's hands can prove: the restore
feel after a real exit, and re-translating a garbled
cue on a real film — the synthetic guarantees are what
this build claims, nothing more.

## TD-027 — Station exit returns to the tool's result screen; selectable source text in the translation station (0.10.2, 2026-11-28)

Ordered by the owner after his field test of 0.10.1
(verdict: everything good except this): exiting the
correction station — in the transcription tool and in
the translation tool alike — threw him to the app's
main dashboard instead of returning him to the tool
screen he had entered from. One narrow fix; nothing
else was built, plus one item the owner added mid-build
(recorded below).

**Root cause — the same two causes in both tools.** A
correction station is a state branch inside its tool's
screen (TranscribeToolScreen, TranslateToolScreen),
not a navigation destination. (1) The tool's own header
was composed ABOVE the branch: the outer Column first
rendered the tool's back button — bound to
nav.popBackStack(), the dashboard — and only then the
station, so while the station was open two back buttons
were stacked on screen and the first of them, in the
position back occupies on every other screen, left the
tool entirely. (2) The system back was not intercepted:
the app had no BackHandler anywhere, so the Android
back button or gesture popped the whole tool
destination off the back stack, station or not. The
station's internal exits (its own back, its save) were
already correct in code; the two paths above are the
ones that betrayed the exit intent.

**The fix.** The screen decision is now a pure shared
core, media/StationNav: screen(stationOpen, hasResult)
returns STATION only while the station is open and a
finished result stands behind it, and exit(stationOpen)
is the single exit transition — the flag clears, the
tool screen returns. Both tool screens take the
decision FIRST, before their header is composed: while
the station is open only the station is composed, so
the only back on screen is the station's own. A
BackHandler(enabled = correcting) in each tool screen
routes the system back through the same exit. Every
exit path — save, the station's back, the system back —
now lands on the owning tool's result screen, with the
corrected result the service already holds, exports and
station re-entry exactly as before entering. The
defensive case (an open flag with no result behind it)
resolves to the tool screen itself, its home state when
no result exists: never a crash, never a dead screen.
Nothing else changed: station internals, the draft
semantics of TD-026, the memories, the exports and the
services' state contracts are untouched.

**The owner's added item (mid-build, by his explicit
order with a field screenshot).** In the translation
station the read-only source text («النص الأصلي») was
plain display text: a long-press selected nothing. The
source value now sits in a SelectionContainer, wrapped
around that Text alone, so he can long-press, select
and copy it. The translation edit field below keeps its
own text-field selection and is unchanged.

Verification: host harness mt102 on the real shipped
StationNav — the full transition table for the decision
both screens call (station shows only open-with-result;
exit from a result-backed session lands on the tool
screen with the result still standing; exit without a
result falls back to the tool home; exit is idempotent;
re-entry works), with a JUnit twin (StationNavTest) in
CI. The selectable source is a Compose affordance over
an unchanged Text; it carries no logic to harness.
What only the owner's phone can prove: the actual
on-device back behaviour (system gesture and button,
per tool and per exit path) and the long-press copy
feel — the harness proves the state decision the UI
makes, not the platform's delivery of the gesture.

## TD-028 — Per-cue timing nudge in both correction stations (0.10.3, 2026-11-28)

Ordered by the owner explicitly («أضف هذا التغيير —
إصلاح الوقت», after «هل يمكن التحكم في توقيت الترجمة من
خلال المصحح كوضع زرين موجب وسالب لزيادة وإنقاص الوقت —
يكون مع كل مربع ترجمة»): every cue card in BOTH
correction stations gains two buttons, − and +, that
shift the cue's start and end together by a tenth of a
second per tap. This deliberately opens the one bounded
exception to the structural timing lock of TD-025 /
TD-026 — by the owner's own order, reversing his
earlier lock for this path and no other. There is still
no free-typed time, no per-endpoint editing, and no
global shift anywhere in the app.

**The pure contract** (media/TranscriptionCorrection
.nudge; media/TranslationCorrection.nudge delegates to
it verbatim): the shift is computed on the millisecond
grid — the resolution SRT itself carries. The applied
shift is the requested one reduced to the room the
walls leave: the cue's start never goes before the
previous cue's end and never before zero; its end never
goes past the next cue's start; the last cue has no
upper wall. Both endpoints move by the SAME applied
amount, so the cue's duration on the grid is preserved
exactly. At a wall the shift is partially applied (a
60 ms gap admits exactly 60 ms of a 100 ms step); at a
closed wall it is a no-op. A degenerate cue (end at or
before start), an out-of-range index, a zero delta, or
a cue already standing outside its walls (a broken
imported chain, where no safe direction can be
promised) is never moved. Speech spans ride through
copy() unchanged, as with every other station
operation: they are creation-time measurements that
nothing downstream reads once the cues exist.

**How it flows.** Each station now keeps a working cue
list beside its texts; the card header reads its times
from the working list, so they move as he taps, and the
hear-the-cue preview seeks to the cue's CURRENT
(nudged) start and stops at its nudged end. Saving lays
the edited texts over the working list and hands the
result to the existing corrected-result paths unchanged
(TranscribeService.applyCorrectedSegments — its size
guard stays valid, since a nudge never adds or removes
a cue — and the translation station's save path
likewise), so the TD-026 work drafts persist the nudged
timings and the SRT/TXT exports carry them. The text
operations are untouched: edit, find-and-replace,
memory harvest and suggestions, and the re-translation
offer flow all still move text only, and their
timing-invariance proofs (mt100 / mt101) still hold for
text operations — the nudge is the single, explicit
timing mutation path, and the pure layer's headers say
so.

Verification: host harness mt103 on the real shipped
pure files — exact ±100 ms steps with durations
preserved; the zero floor (full stop at 0, partial
application from 50 ms); both neighbour walls (closed
on contiguous cues, exactly-60-of-100 partial
application across a 60 ms gap, from both sides); the
last cue's open upper wall; every guard a no-op; a
seeded 500-nudge random sequence over a six-cue chain
keeping global monotonic non-overlap and every
duration after every step; the TD-026 draft round trip
preserving nudged timings byte-exactly for both tools;
the exported SRT showing the nudged cue's new times
with every other cue's line untouched; the translation
delegate value-identical to the core. JUnit twins
(TranscriptionCorrectionTest, TranslationCorrectionTest)
in CI. No new strings — the buttons are the − and +
symbols themselves — so AR/EN parity stands at 216/216.
What only the owner's phone can prove: the feel of the
buttons in the card row and the nudged playback landing
on the speech to his ear — the harness proves the
arithmetic and the clamps, not his audition.

## TD-029 — Preview rebind on input replace; Turkish in, Urdu out (0.10.4, 2026-11-28)

Two items from the owner's field use on the night 0.10.3
landed, each his own report.

**1. The transcription preview never rebound a replaced
input (defect, field-found).** He imported a video,
replaced it with another, and the screen kept the FIRST
video's picture; Play did nothing; only the duration text
changed. Root cause, in ui/TranscribeTool.kt's
InputPreview (0.9.2): the AndroidView's factory creates
the VideoView and calls setVideoURI(uri) — and
AndroidView invokes factory exactly once, when the view
first enters composition. A replaced input only
recomposes (StudioState.currentInfo is snapshot state);
recomposition invokes AndroidView's update, which the
code never supplied, so the new URI never reached the
view. Compounding it, the videoView state holder is
remember(uri): on the change it re-initialised to null,
and with the factory never re-running, nothing ever
re-assigned it — toggle() read null and returned
silently. The info card, rendering the new VideoInfo
parameter directly, updated name and duration correctly:
exactly the owner's symptom split. The error/completion
listeners installed in the factory also captured the
first composition's state holders, so even they wrote to
stale state after a change.

The fix is two-layered. At the call site the preview is
now key(info.uri): a replaced input retires the whole
preview instance — its DisposableEffect releases the old
MediaPlayer and stops the old VideoView through that
instance's own, self-consistent state holders — and a
fresh instance binds the new file. Inside InputPreview
the AndroidView gains the missing update: the view's tag
carries the URI it is bound to, and a different incoming
URI rebinds fully (stopPlayback, listeners re-installed
through a shared binder so they capture the current
holders, setVideoURI, readout reset to 0, failure flag
cleared) while videoView is re-assigned on every update.
The audio path rides the same keying: the old player is
released by the retiring instance and the fresh instance
builds its MediaPlayer from the new URI on first Play.
No emulator exists in the build environment: the proof
here is the full-source type-check and this trace; the
on-device proof is the owner's.

**2. One language set for both tools (owner's order).**
«استبدال لغة اردو في الترجمه لأنها غير موجوده في
التفريغ باللغه التركيه لتفريغ والترجمه» — Urdu existed
only in translation; he replaces it with Turkish so
transcription and translation serve the same languages.
Before: transcription {automatic, ar, en, hi, ur};
translation source/target {ar, en, hi, ur, tr} (the
pickers iterate MtLanguages.codes). After: transcription
{automatic, ar, en, hi, tr}; translation {ar, en, hi,
tr}. Concretely: ASR_LANGS swaps "ur" for "tr";
MtLanguages drops "ur" to "urd_Arab" (tr to tur_Latn
already stood, tokenizer-verified in TD-021) and both
translation pickers follow the map automatically;
langLabel's Urdu branch is deleted (its Turkish branch
already stood). A stored speech-language preference of
"ur" now falls back to automatic in TranscribeTool
instead of feeding the engine an unlisted code, and
TranslateTool's seed already falls back when the stored
code leaves the map. Whisper's side needs no engine
change: AsrEngine.buildConfig assigns the language
string to the sherpa config verbatim, so "tr" flows
exactly where "hi" flows today. The TD-021 regression
lock is updated to the four-code map and gains an
explicit urduNoLongerResolves test — the removal itself
is locked, not just the remaining codes. No strings.xml
change: picker labels are the languages' own names in
code, so AR/EN parity stands at 216/216.

Verification: host harness mt104 (the mt093 twin,
updated) on the real shipped MtEngine.kt — the map is
exactly the four codes, Urdu resolves to null; full
local type-check of all sources, zero errors; JUnit
twins in CI. What only the owner's phone can prove:
that video B's picture replaces video A's and plays,
and the pickers as his eye meets them.

## TD-030 — Language chip rows wrap: FlowRow for the language pickers (0.10.5, 2026-11-29)

A layout defect from the owner's field use of 0.10.4,
his own report with two screenshots. In the translation
tool Turkish exists in both the source and target rows,
but its chip is crushed into a tall pill with the label
stacked letter-by-letter down one column. In the
transcription tool the speech-language row shows only
four chips — تلقائي, العربية, English, and हिन्दी
squeezed tall — and Türkçe is not visible at all.

The root cause is one shared shape, in
ui/TranscribeTool.kt and ui/TranslateTool.kt: the
language chips are rendered by a plain Compose Row —
no wrapping, no scrolling — holding OutlinedButtons at
natural width. Five chips (ASR_LANGS) exceed the screen
width, so the fifth is laid out entirely off-screen
and the fourth is squeezed into the remaining sliver;
four chips (MtLanguages) fit only by crushing the
widest one, and its label wraps inside the crushed
width. Turkish was never missing from the code —
ASR_LANGS and MtLanguages have carried it since
TD-029 — the row simply had nowhere to put it.
0.10.4's checks were mapping-level (MtLanguagesTest
and its host twin); nothing measured the composed row
against a real screen width, so the defect shipped —
the same lesson as TD-029's preview: a passing harness
does not prove a layout.

The fix is the container, nothing else. All three
language-chip rows — transcription speech language,
translation source, translation target — are now
FlowRow (foundation-layout, already on the classpath
via Compose BOM 2024.12.01; no new dependency), and
each chip label is maxLines = 1 with softWrap = false:
chips keep their natural width, flow to a second line
when the row fills, and a label can never stack again.
A sweep of the whole UI for the same rigid pattern (a
Row iterating a language list into OutlinedButton
chips) found no other instance: the correction
stations take their languages from the translation
tool's state and render no chip picker of their own,
and every other Row + forEach in the UI is fixed
button pairs, full-width cards, or vertical radio
rows, not chip lists. No language was added or
removed, no engine or behavior changed, and no string
changed — parity stands at 216/216.

Verification: full local type-check of all sources,
zero errors; CI assembleDebug + unit tests green.
What only the owner's phone can prove: that Türkçe
now sits visible in the transcription row and reads
on one line in both translation rows.

## TD-031 — Phase two: the Subtitles tool completed — editor, soft preview, libass burn-in (0.11.0, 2026-11-29)

Phase two opened by the owner's explicit order on
2026-11-29, the day the transcription-and-translation
phase closed at 0.10.5: dashboard slot 6 stops being a
milestone-status screen and becomes the real Subtitles
tool — pick a video, pick subtitles, edit their text,
preview them over the picture, style them minimally, and
burn them into the video. One tool, completed whole;
nothing beyond it was touched.

ENGINE. No new engine was adopted. The burn runs on the
FFmpegKit full-gpl 6.0-2 the app already ships (TD-001),
whose libavfilter carries libass and the `subtitles`
filter — verified from the actual AAR bytes in deps/raw,
not from the variant's marketing: the arm64-v8a
libavfilter.so contains the libass sources' strings
(ass_cache.c, ass_rasterizer.c, "Could not initialize
libass renderer."), fontconfig, and the registered
filter name; the armeabi-v7a libavfilter_neon.so carries
the same. drawtext was not used: it has no subtitle
timing model and no Arabic shaping story of its own.

FONT. The project shipped no fonts, and device fonts are
not a foundation to build Arabic rendering on, so the
app now bundles Noto Naskh Arabic Regular (Google,
SIL OFL 1.1; copyright file beside it in assets/fonts/)
as a base64 asset — the gtcrn.onnx.b64 precedent — decoded
to filesDir/fonts/ on first use and passed to the filter
as fontsdir with FontName "Noto Naskh Arabic".

ARABIC PROOF (before any app code was written; evidence
in ~/workspace/vas-host-test/mt110/PROOF.md with the
extracted frames). On the host's libass (ffmpeg 8.1.2),
the exact command shape the app issues burned a 3-cue
Arabic SRT into a 12 s sample clip, twice: white/medium/
bottom/outline and gold/large/lower-third/box. Frame
verdicts: cues render shaped, connected and RTL-correct;
the digits cue ("الأرقام 123 …") places the Latin digits
in their correct bidi position inside the sentence; both
outputs are valid MP4s with their audio intact. The
residual only the owner's phone can prove: FFmpegKit's
FFmpeg 6.0 libass drawing the same filter, font and
style string on his device.

STYLE (media/SubtitleBurn.kt, pure and host-tested):
three size steps map to libass FontSize 15/19/24 on the
filter's 288-high stage; colours are ASS primary values
for white, the app gold #FFC52F, and yellow; position is
Alignment 2 with MarginV 25 (bottom) or 80 (lower
third); the background box is BorderStyle 3 with a
half-transparent black BackColour, off means
BorderStyle 1 with a 1.5 outline and shadow. Filtergraph
paths are escaped (backslash, colon, quote — in that
order) by a tested pure function.

RE-ENCODE. A burn changes the picture, so it re-encodes
at the house video settings — libx264 veryfast, CRF 20
(the trim tool's), audio AAC 160k — resolution untouched,
MediaCommands.burnSubtitles beside the other builders,
its argument order pinned by test (the 2026-11-25
compress lesson: an option before the input becomes the
input).

FLOW. Sources: the latest transcription and latest
translation results (the services' Done states), saved
TRANSCRIPT/TRANSLATION Projects read back through their
locators, or an imported SRT file (SrtParser, as in the
translation tool). Editing is cue TEXT only, on a working
copy; timing stays owned by the correction stations
(TD-028) and is not duplicated here, and the source SRT
is never overwritten — the burn reads a snapshot the
screen writes to the cache. The preview is soft:
VideoView (0.10.4 binding discipline) with the current
cue drawn as a Compose overlay in the chosen style,
labelled in the UI as approximate. The burn itself runs
in SubtitleService (notifications 61/62), a foreground
service mirroring TranscribeService: progress percent
from the engine's processed time, a cancel that registers
instantly, a wake lock for long films. Its output lands
in the exports directory; publishing into the Studio
gallery and registering the new ProjectKind.SUBTITLED
happen only when the owner presses Save on the result
card (the manual-save rule, TD-018/TD-022), with the
document picker as fallback, exactly as in MediaTools.

VERIFICATION. Sandbox burn proof above; full local
type-check of all 47 sources, zero errors (only the four
pre-existing deprecation warnings); host harness 34/34
(the JUnit twins of SubtitleBurnTest: both proven
force_style strings byte-for-byte, escaping, command
order, cueAt boundaries, the Arabic buildSrt→SrtParser
round-trip); aapt2 compiles both strings files; parity
253/253 (37 new strings, m6_ + proj_kind_subtitled, in
both languages); CI run #75 SUCCESS (assembleDebug +
testDebugUnitTest), artifact "apk" 1,412.7 MB; push
read back from main (versionCode 58, the new tool file
present). What only the owner's phone can prove: the
burn itself on his hardware, and the subtitled film
playing from his Studio gallery.

## TD-032 — 0.11.0 field fixes: preview seek bars, the Subtitles work draft, auto-hiding full-screen controls (0.11.1, 2026-11-30)

The owner's first 0.11.0 field session (an 8:01 film
transcribed, an external 94-cue SRT imported into the
Subtitles tool, styled large/white/bottom/no-box,
previewed full-screen, taken to the burn) produced
exactly three defects. This release fixes those three —
nothing else; the transcription+translation phase stays
closed and these are fixes under its closure terms.

1) SEEK. Every preview showed the clock (0:17 / 8:01)
but offered no way to move. One shared composable,
PreviewSeekBar (ui/Components.kt), now serves the
transcription input preview, the subtitles soft preview
and the comparison player (inline and full-screen): a
slider plus the elapsed/total readout. While the owner
drags, thumb and readout follow the drag and the seek
lands on release, so no player is chased frame by frame.
All fraction math is the pure media/SeekMath (clamped
both directions, unknown duration reads as zero), and
each surface applies the target to its own player and
its own position state — in the subtitles preview that
state is what the cue overlay reads, so after a seek the
overlay shows the cue of the new position at once,
playing or paused. The transcription preview keeps the
0.10.4 discipline (key(info.uri) at the call site, full
rebind in update); its seek state is remember(uri) like
the rest of its state, so a replaced input starts at
zero. The comparison player polls its ExoPlayer on the
house 250 ms cadence whether or not it is playing, so
its thumb also lands correctly after a paused seek.

2) SUBTITLES DRAFT. The 0.11.0 tool kept its whole
session in screen state: leaving the tool — let alone
the app closing — threw away the video choice, the
source, his cue text edits and the style (and plausibly
explains the greyed burn button in his last screenshot:
an emptied working copy disables it by design). The
correction stations' proven pattern (TD-026) is applied
whole: a pure SubtitlesDraft in media/WorkDrafts.kt
(video uri/name/duration, source kind — transcription /
translation / project / imported — with the Project
locator kept, the working cue list WITH edits, and the
style) persisted by DraftsRepository to
filesDir/subtitles_draft.json. An imported SRT is
additionally copied to filesDir/subtitles_import.srt at
import time, so the source survives even if the picked
document later vanishes; restore always reads the cue
list from the draft itself, never re-reads the source.
Entering the tool restores everything (a draft video
that no longer inspects keeps its cues and style, shows
one clear line — m6_draft_video_gone — and re-importing
any video re-enables the burn; no crash). The draft is
re-saved, debounced, on any change to the working copy,
its provenance, the style or the video. Lifetime: the
draft ends when he starts a genuinely new job — a
different video chosen while work is loaded clears the
copy and the draft; a source chosen afresh replaces the
working copy and the draft follows it — or when a burn
completes AND is saved (either save path). A draft is
not a save: it writes only inside filesDir, exports
nothing and registers no Project; the manual-save rule
is untouched, and a completed burn's exports/Projects
behaviour is exactly 0.11.0's.

3) FULL-SCREEN CONTROLS. The comparison player's
full-screen dialog pinned its Play/Pause and Close
buttons under the picture forever. The controls now
overlay the picture's foot over a dimmed band, are
visible on entry, and fade after ~3 s without
interaction; every touch restarts the clock — a tap on
the film (a dedicated tap layer sits above the
PlayerView, which may swallow its own touches, and
below the controls), a button press, or a seek drag
(PreviewSeekBar reports drags through an onDrag hook).
Close therefore stays one tap away at all times, and
hiding is visibility only: playback never pauses for it.

VERIFICATION. Full local type-check of all 48 sources,
zero errors (only the four pre-existing deprecation
warnings); host harness mt111 29/29 (SeekMath clamping
and fraction↔target round trips; the SubtitlesDraft
round trip byte-exact — Arabic edited text, spans,
project locator, style extremes — foreign/truncated/
missing-segment drafts read as no draft; restored cues
build the identical SRT), with JUnit twins SeekMathTest
and SubtitlesDraftTest shipped for CI; aapt2 compiles
and links both strings files; parity 254/254 (one new
string, m6_draft_video_gone, in both languages); no
INTERNET permission in the manifest. CI run and push
read-back are recorded in the sync record entry for
0.11.1. What only the owner's phone can prove: the
three fixes in his hands — the seek bars under his
thumb, a subtitles session surviving an app close, and
the full-screen controls fading on his screen.

## TD-033 — 0.11.1 field refinements: immersive full-screen, screen held awake, the in-film mini seek bar (0.11.2, 2026-11-30)

The owner's first 0.11.1 field session confirmed the
full-screen auto-hide works — his landscape screenshot
shows the app's buttons gone — and produced exactly
three refinements. This release implements those
three, nothing else.

1) IMMERSIVE FULL-SCREEN. The app's controls faded,
but the phone's own status and navigation bars stayed
on screen (his portrait screenshot: the nav glyphs
down the side edge). The comparison player's full-screen
dialog now hides both system bars for exactly the
dialog's lifetime — WindowInsetsControllerCompat with
BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE, so an edge swipe
peeks them back briefly — and a DisposableEffect
restores them on every exit path, so no other screen
can inherit a bar-less window. The dialog window is
reached through DialogWindowProvider from the dialog's
own view; nothing about the activity window changes.

2) SCREEN HELD AWAKE WHILE PLAYING. His words: the
screen turns off mid-preview and does not stay lit to
the end of the film. A shared KeepScreenOnWhile
(ui/Components.kt) now binds the composition view's
keepScreenOn to the surface's playing state on every
video preview — transcription input, subtitles soft
preview, comparison player inline and full-screen.
The flag is re-applied when playing flips and cleared
on dispose, so a paused, finished or abandoned preview
returns the phone to its normal sleep; inside the
full-screen dialog the view is the dialog's, so that
window is held independently.

3) THE IN-FILM MINI SEEK BAR. The 0.11.1 below-picture
seek bar is replaced, on the owner's ask, by a smaller,
prettier bar INSIDE the film: InFilmSeekBar
(ui/Components.kt) — a slim gold-on-dark pill overlaid
at the picture's foot (3 dp track, 11 dp thumb, compact
elapsed/total readout). It sits on all three surfaces
(transcription, subtitles, the comparison player
inline and in its full-screen band); a tap on its track
seeks straight to the point, a drag moves thumb and
readout together and seeks on release — the SeekMath
of TD-032, unchanged, still the only fraction math.
Visibility is one shared machine now: the pure
media/ControlsVisibility (born visible; a tap on the
film toggles; any button or drag shows it and restarts
the clock; it expires at exactly 3,000 ms), driven from
Compose by AutoHideControls on the house 250 ms poll.
The full-screen band of TD-032 uses the same machine,
so its tap behaviour is now a toggle too. In the
subtitles preview the burned-cue overlay rides above
the bar while it is visible (bottom padding 46 dp
instead of 14; the lower-third placement already
clears it), so cue and bar never collide. An audio-only
input has no film to hide a bar inside, so there the
same slim bar stays under the buttons, always visible.
The old PreviewSeekBar composable is deleted; no
strings were added or removed.

VERIFICATION. Full local type-check of all 49 sources,
zero errors (only the four pre-existing deprecation
warnings); host harness mt112 44/44 — the whole mt111
suite re-run against the shipped sources (SeekMath
clamping and round trips, the SubtitlesDraft round
trip) plus 15 ControlsVisibility checks (born visible,
tap toggles both ways, interact shows and restarts the
clock, expiry at exactly 3,000 ms and not a tick
earlier, a hidden state never reviving itself) — with
the JUnit twin ControlsVisibilityTest shipped, and the
full unit suite green on the host JVM (OK, 156 tests);
aapt2 compiles and links both strings files and the
regenerated R.java is identical to the type-checked
one; parity 254/254 (no string changes); no INTERNET
permission in the manifest. CI run and push read-back
are recorded in the sync record entry for 0.11.2. What
only the owner's phone can prove: the three refinements
in his hands — the phone's bars gone in full-screen,
a preview staying lit to the end of the film, and the
little bar appearing inside the picture at his tap.

## TD-034 — 0.11.2 field notes: the Translate tool follows the latest transcription, full screen fills the screen (0.11.3, 2026-11-30)

Mid-field-test on 0.11.2 the owner sent two simple
notes. This release implements those two, nothing else.

1) THE TRANSLATE TOOL SHOWS — AND USES — THE LATEST
TRANSCRIPTION. His Translate screenshot named an older
file (167414.mp4) as its source while that morning's
transcription was of 219629.mp4. Root cause, proven
from the code: the holder is TranscribeService.state,
the companion MutableStateFlow the service replaces at
every finish (a fresh job's finish(Done), a correction
save via applyCorrectedSegments, a draft restore via
restoreFromDraft) — the holder itself was never stale.
The read site was: TranslateToolScreen's auto-adopt
LaunchedEffect(lastAsr) fired on every new Done but
adopted only while sourceSegments == null, so the tool
pinned the Done it first composed over — in his case
the older, draft-restored result — and a transcription
finished afterwards never replaced it, though the flow
had long moved on. Two fixes in TranslateTool.kt:
(a) freshness — the tool now remembers the exact Done
instance it adopted (adoptedAsr) and re-adopts whenever
a NEW Done arrives while the working source is that
adopted transcription; a source the owner picked
himself (an imported SRT, merged parts) is never
overridden, and the manual latest-transcription button
records its adoption too. (b) visibility — the source
states its identity plainly before the job starts, as
the Subtitles tool already did (m6_source_info): the
latest-transcription choice now names its file and
counts its lines as lines (m5_source_last takes the
input name and the cue count; until now it showed a
bare count labelled "parts"), and the chosen-source
line (new m5_source_identity, replacing m5_source_file)
shows file name, line count and part count — one part
for a plain transcription or an imported SRT, the
merge-part count for a merged source. What gets
translated and the TD-009 merge flow are untouched.

2) FULL SCREEN FILLS THE SCREEN. Previewing the burned
film full-screen showed gold slivers at both edges —
the themed UI behind peeking past a dialog that did
not span the display. Three layers, all in
ComparePlayer's full-screen dialog, none touching the
inline view: (i) the dialog window is full-bleed —
WindowCompat.setDecorFitsSystemWindows(false),
match-parent layout, LAYOUT_IN_DISPLAY_CUTOUT_MODE_
SHORT_EDGES — set in the same DisposableEffect that
hides the system bars, so the window spans the whole
display under the hidden bars; (ii) the full-screen
PlayerView crops to cover (AspectRatioFrameLayout.
RESIZE_MODE_ZOOM) instead of letterboxing; (iii) the
backdrop is pure black at every level — the dialog
window's own background is an opaque black
ColorDrawable and the surface shutter is black, over
the already-black content box — so no aspect
difference can ever show the UI behind. The inline
preview keeps its fit behaviour.

VERIFICATION. Full local type-check of all 49 sources
(48 Kotlin + the regenerated R.java), zero errors —
only the four pre-existing deprecation warnings
(MainActivity icons, MtEngine file-URL flags), the
same baseline as 0.11.2. aapt2 compiles and links both
strings files; parity 254/254 (m5_source_last rewritten
in place, m5_source_file replaced by m5_source_identity
in both locales — the count never moved), and the
regenerated R.java carries m5_source_identity and no
m5_source_file. No INTERNET permission in the manifest
(the only match is the comment stating its absence).
No host harness this time: neither fix extracts pure
logic — Fix A is Compose state/effect wiring at the
read site, Fix B is window and view configuration —
so there was nothing pure to host-test; SeekMath and
ControlsVisibility are untouched and their shipped
unit tests ride the CI suite as before. CI run and
push read-back are recorded in the sync record entry
for 0.11.3. What only the owner's phone can prove: in
Translate, a transcription finished after the tool was
opened names itself as the source with its line count;
and the burned film full-screen covers edge to edge
with no gold at the sides.

## TD-035 — Automatic subtitle synchronisation inside the burn (0.11.4, 2026-11-30)

The owner's order, in his words: the synchronisation
must be automatic and live INSIDE the burn press — the
app listens to the film itself, and fixes the timing
difference (or reports that it cannot) as part of the
burn. Built exactly to that scope: no manual-offset
control (he did not ask for one this round), no word
rewriting, no drift/stretch correction.

THE TOGGLE. The Subtitles tool gains «مزامنة تلقائية
قبل الحرق» (auto-sync before burn), default OFF,
persisted in the work draft with the style
(SubtitlesDraft.autoSync; drafts written before 0.11.4
read as off). With the toggle off, the burn path is
the pre-0.11.4 behaviour unchanged — the service skips
phase 1 entirely.

THE TWO PHASES. SubtitleService runs one job: phase 1
(listenForSync) extracts the film's audio with the
existing extractWav16k command, loads the app's
existing AsrEngine — the same VAD + whisper-medium
pipeline, the same DecodeCoordinator discipline, no
second recognizer lifecycle — with the Transcribe
tool's stored speech-language preference (automatic
included; an unknown stored code falls back to
automatic, the TD-029 rule), transcribes, and
resegments the hearing into sentence cues exactly as
a transcription result is built. Phase 2 aligns and
burns. Progress and instant cancel span both phases:
phase 1 reports the ASR chunk counter (SyncListening
state, the TD-022 born-with-the-plan discipline), the
burn reports its fraction as before, and the one wake
lock covers the job. An extraction failure is the
JOB's failure (a film whose audio cannot be extracted
cannot be burned either); a sync failure never is.

THE ALIGNER. New pure module media/AutoSync.kt (no
Android imports). Texts are normalized for comparison
only — case folded, punctuation dropped, Arabic
written forms unified (diacritics/tatweel stripped,
alef variants to bare alef, maksura to ya, ta marbuta
to ha, hamza carriers to their base letters) — and
scored by Dice similarity over token multisets.
Matching is order-respecting: a reference segment may
only anchor a cue at or after the previous cue's
anchor, within a ±30 s search window. Each strong
match (Dice ≥ 0.45) contributes one shift sample
(reference start − cue start); the consensus is the
MEDIAN; a sample agrees when it lands within ±0.5 s
of the median (the window sized to the engine's
measured timing error, mt097: mean 0.26 s, max
0.65 s). The shift is applied only when at least 3
cues agree AND the agreeing cues are at least 60% of
all cues. Otherwise nothing is applied and the burn
proceeds with the original timing. One constant shift
only: a drifted file's samples disagree by
construction and fall into the honest failure. Words
are never touched — the shifted cues carry the input
texts byte-identical; timings only, starts clamped
at zero with a 0.1 s minimum duration.

VISIBILITY. The Done state carries the AutoSync
result. The result card and the final notification
say the same truth in words: applied — «المزامنة
التلقائية: وُجد فرق +2.3 ث — صُحّح قبل الحرق» (the
real measured value, sign and one decimal, from
AutoSync.formatShift); not applied — «المزامنة
التلقائية: تعذّرت مطابقة واثقة — حُرق بالتوقيت
الأصلي». When a shift was applied, the screen adopts
the corrected cues as its working copy, so the
preview overlay and the work draft carry the
corrected timings and a later re-burn re-measures
≈ 0 instead of compounding (proven in the harness).

PROOF (harness mt114, on the shipped AutoSync.kt).
Synthetic: a 14-cue file against a corrupted
reference (timing jitter ±0.3 s, ~10% word
substitutions, ~5% dropouts, 2 segments missing, one
pair merged) — planted +2.5 s late recovered as
−2.314 s, planted −1.2 s early as +1.386 s, planted
0 as +0.186 s (every error ≤ 0.19 s, inside the
±0.35 s bar; the residual is the reference's own
jitter, which is the disclosed ±0.3 s precision); an
Arabic file against the Arabic hearing recovered
−1.801 s against the −1.8 s plant with 8/8 agreeing;
a different-language file and a shuffled-edit file
both ended at low confidence with zero shift applied;
empty reference and empty cues are safe no-ops; the
corrected file re-measures at exactly 0.
Real-ear end-to-end: ten piper sentences (lessac +
ryan) assembled with measured onsets as ground truth,
the SRT planted +2.0 s late; the app's pipeline
replicated step-for-step on the host JVM (silero VAD
with AsrEngine's exact configuration, shipped
SpeechChunks, whisper-medium decode with
buildConfig's exact configuration, shipped
resegment) heard all ten sentences — with real ASR
errors in the reference ("harbor" for "harbour",
"lake house" for "lighthouse") — and AutoSync
recovered −2024 ms against the −2000 ms plant:
an error of 0.024 s, 10/10 matched, 10/10 agreeing.

VERIFICATION. Full local type-check of all 50
sources (49 Kotlin + the regenerated R.java), zero
errors — only the four pre-existing deprecation
warnings, the same baseline as 0.11.3. Host harness
mt114: the synthetic suite ALL PASS and the real-ear
run PASS (above). The shipped JUnit twin
AutoSyncTest (10 tests) plus the whole suite ran
green on the host JVM BEFORE the push: OK (166
tests) — the 0.11.1/#77 lesson applied. The draft
codec's new field round-trips both ways (autoSync
true survives; a pre-0.11.4 draft reads as off).
aapt2 compiles and links both strings files; parity
261/261 (seven new m6_sync_*/m6_notif_sync strings);
the manifest declares no INTERNET permission (the
only match is the comment stating its absence). CI
run and push read-back are recorded in the sync
record entry for 0.11.4. What only the owner's phone
can prove: a knowingly-off SRT burned with the
toggle on comes out aligned, the burn screen naming
the found difference; and with the toggle off, burns
exactly as before.

## TD-036 — Full screen leaves the Compose Dialog for a platform dialog (0.11.5, 2026-11-30)

The owner's field report on 0.11.4, in his words: after
the fill fix, previewing the burned film full screen
still shows «جزء زائد» — an extra strip of the app
itself. His geometry, given unprompted: the strip sits
on the RIGHT of the screen in portrait and at the
BOTTOM in landscape — that is, always on the
navigation-bar side, exactly the size of the system-bar
area the window never covered.

THE DIAGNOSIS, read out of the pinned compose-ui
bytecode. Two compounding defects, both in the old
Compose Dialog path:
(1) DialogLayout measures itself from the
APPLICATION-area display metrics — the display area
with the system bars excluded — and re-asserts
window.setLayout to its child's measured size on EVERY
layout pass. The window therefore never reaches the
display's real edges, and any one-shot sizing written
by app code (the 0.11.3 geometry block) is overwritten
at the next layout pass. The band the owner saw is the
uncovered application-area margin, on whichever side
the navigation bar sits.
(2) The window lookup in the 0.11.2/0.11.3 code cast
view.parent to DialogWindowProvider, but the provider
in this Compose version is DialogLayout itself — so
those window blocks could not be trusted to have run
at all (consistent with the owner's 0.11.2 field
report that the phone's bars never hid).

THE FIX. Full screen no longer rides the Compose
Dialog. ComparePlayer now builds a platform
ComponentDialog (the same base class Compose's own
dialog uses, so the content ComposeView finds its
view-tree owners) with a plain ComposeView as content —
no DialogLayout sits between the content and the
window. The dialog's window is held by direct
reference and pinned by applyFullscreenGeometry to the
display's REAL metrics: maximum window metrics bounds
on API 30+, the display's real size below; origin at
the display's top-left under absolute gravity; decor
not fitted to the system windows; FLAG_LAYOUT_IN_SCREEN
and FLAG_LAYOUT_INSET_DECOR set; the cutout area fully
used (LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS on API 30+,
SHORT_EDGES below); the window background opaque
black. The pin is idempotent — attributes are only
rewritten when something differs — and is re-asserted
from a SideEffect after every recomposition: the 250 ms
seek poll keeps that cadence alive, and a rotation
(the activity handles configuration changes itself, so
the dialog survives it) re-runs it with the new
orientation's real metrics. The immersive bar hiding is
pointed at the dialog's own window by the same direct
reference; on close, the system bars are shown again
on the activity window so no screen inherits a bar-less
app. Kept intact: RESIZE_MODE_ZOOM with the black
shutter, the in-film seek bar and AutoHideControls,
KeepScreenOnWhile, the inline view's fit, and the
0.11.4 auto-sync (TD-035) untouched.

VERIFICATION. Tree audit: the only source changes vs
0.11.4 are ui/ComparePlayer.kt and the
app/build.gradle.kts version (vc63 / "0.11.5"); the
pre-edit backup ComparePlayer.kt.0.11.4.bak is kept
per the project's .bak discipline; no stray files in
the repo tree. Full local type-check of all 50 sources
(49 Kotlin + the regenerated R.java), zero errors —
the four pre-existing deprecation warnings plus one
new benign one (FLAG_LAYOUT_INSET_DECOR is marked
deprecated in Java; the flag still functions and is
part of the geometry pin). The full host unit suite
ran green BEFORE the push: OK (166 tests), the same
count as 0.11.4 — no test sources changed. aapt2
compiles both strings files; parity 261/261, unchanged
(no strings added or removed). The manifest declares
no INTERNET permission (the only match is the comment
stating its absence). CI run and push read-back are
recorded in the sync record entry for 0.11.5. What
only the owner's phone can prove: the burned film
full screen, in portrait and in landscape and across a
mid-play rotation, reaches every edge with no strip of
the app anywhere.

## TD-038 — Milestone 9: fixed release signing (0.12.0, 2026-12-01)

(TD-037 does not appear in this file; the number for this
decision was assigned as TD-038.)

THE PROBLEM. Every CI build so far is debug-signed, and a
GitHub Actions runner mints a fresh debug key on each run —
so no build's signature ever matches the previous build's,
and Android refuses every update install. The owner's only
path to a new version has been uninstall-first, which wipes
the app's private storage: both correction memories and
every work draft. That tax was paid at every single
delivery of the 0.11.x line.

THE DECISION. One fixed release key for the life of the
app, generated and held on this machine only, under the
same discipline as the owner's other projects: the
keystore (android/vas-release.keystore, alias "vas",
RSA 2048, validity 10000 days) and its password
(android/keystore-password.txt, one random password for
store and key) live in the local tree and NEVER enter the
repo — no push set contains them, in any encoding. The
certificate's SHA-256 fingerprint is
9E:1C:66:E7:9F:6D:46:70:41:96:E1:44:05:9B:76:B7:0D:84:
61:B0:CD:95:44:C6:3C:72:F6:0B:D6:60:B4:FB.

THE WIRING (app/build.gradle.kts, the only code change).
Two environment variables — VAS_KEYSTORE_FILE and
VAS_KEYSTORE_PASSWORD — are read at the top of the
android block. Only when BOTH are present and non-empty
is a "release" signing config created (storeFile from the
path, alias "vas", the one password for store and key)
and applied to the release build type. When they are
absent — every local build and the current debug
workflow — no signing config exists, the release type is
exactly what it was, and this push changes nothing that
any existing build path can observe. No app code, no
strings, no manifest: parity stays 261/261 and the
manifest keeps no INTERNET permission.

MINIFY. Release minify was already off and stays off.
Signing is this milestone; shrinking is not: the native
engines (sherpa-onnx through JNI, FFmpegKit) and the
WebView translation bridge lean on reflection and exact
class and member names, and an R8 pass is a field risk
this milestone does not need and the owner did not order.

THE CI SIDE (owner-pasted kit, by design outside the
repo until the owner pastes it). The connector cannot
push workflow files (403), so the replacement build.yml
was prepared as a paste kit (~/workspace/vas-m9-kit/:
build.yml, keystore-b64.txt, INSTRUCTIONS-AR.md). It
preserves the current workflow step for step — same
triggers, checkout, JDK 17 setup, Gradle 8.9 setup,
testDebugUnitTest, artifact named "apk" — and changes
only the signing plumbing: a step decodes the secret
VAS_KEYSTORE_B64 into $RUNNER_TEMP/vas-release.keystore;
the build step gains the two env vars (the password from
the secret VAS_KEYSTORE_PASSWORD) and builds
assembleRelease instead of assembleDebug; a verification
step runs apksigner verify --print-certs on the release
APK and echoes the signer SHA-256 into the run log so it
can be checked against the fingerprint above; the upload
path points at app-release.apk. The owner creates the
two secrets and pastes the file himself, in the web UI.

VERIFICATION (what this sandbox can and cannot prove).
Gradle cannot run here (the sandbox intercepts loopback
TCP), so no gradle build is claimed. Proven locally:
keytool lists the keystore with the password from the
file (one entry, alias "vas", the fingerprint above);
the kit's base64 decodes to a byte-identical keystore
(SHA-256 503740132fc3b41d5bc4fea39d22ce812540acd3fb0d
ffc96d83fc8c588a0bd0) and that decoded copy opens with
the same password showing the same fingerprint; the
build.gradle.kts diff is exactly three hunks (version
64 / "0.12.0", the env read + signingConfigs block
placed before buildTypes so getByName resolves, the
conditional apply in the release type) with balanced
braces and the conditional wiring re-read twice; the kit
workflow parses as valid YAML and its non-signing steps
compare identical to the current workflow's, step for
step. NOT verified until the owner pastes the kit and a
run completes: that CI assembles and signs the release
APK with this key — the run log's apksigner step is the
proof, and its digest must equal the fingerprint above.

THE ONE FINAL UNINSTALL. The first release-signed build
still differs in signature from the debug-signed 0.11.5
on the owner's phone, so it too needs one uninstall
first, with the usual wipe. That is the last one: from
0.12.0 onward every build carries the same signature and
installs over its predecessor, memories and drafts
intact. If the key were ever lost, updates would be
impossible — the keystore and its password stay backed
up on this machine, and the password is relayed to the
owner once, for his secret, through the main chat only.

## TD-039 — Milestone 8 completed: Batch + Queue, one engine (0.13.0, 2026-12-01)

THE INVENTORY (from the shipped 0.12.0 code, before any
building). Of the five dashboard entries this milestone
was charged with, three were already real and are NOT
rebuilt: Compress (dashboard index 7) routes to
MediaToolScreen(ToolKind.COMPRESS) — MediaCommands.compress
with the CRF/height presets; Trim (index 8) routes to
MediaToolScreen(ToolKind.TRIM) — frame-accurate re-encode
with trimRangeError validation; the audio tool (index 9)
routes to AudioToolScreen(AudioKind.ENHANCE) — the shipped
enhance chain. The owner confirmed the same from the
field: those three are finished and working. Only Batch
(index 10) and Queue (index 11) still fell through to the
milestone-status placeholder screen. This milestone
builds exactly those two, and nothing else: no M7 work
(the enhance and 4K cards stay placeholders), no change
to any seek bar, ComparePlayer, preview playback,
auto-sync, transcription, translation, or the burn path.

THE SEMANTICS (agreed with the owner, 2026-11-28). The
Queue is the work order of upcoming jobs; Batch is one
operation applied to several files, and each file becomes
one queued job. One engine serves both cards.

THE DESIGN. (1) media/JobQueue.kt — pure, host-tested:
QueueJob captures one of the three M2 operations
(COMPRESS / TRIM / EXTRACT) with its own settings frozen
at enqueue time; JobQueueStore keeps strict FIFO order
and the state machine WAITING → RUNNING → DONE / FAILED /
CANCELLED (WAITING → CANCELLED too), persisted as
hand-rolled JSON in the ProjectStore discipline (a
corrupt file yields what could be read, never a crash).
A job a dead process left RUNNING is returned to WAITING
when the drain next starts. Command construction
delegates to the same pure MediaCommands builders the
single-file tools use — compress presets are the tool's
own (CRF 20/1080, 26/720, 32/480) — so a queued job is
the same operation as a hand-run one. (2)
media/JobQueueRepository.kt — filesDir/jobqueue.json,
the ProjectsRepository pattern; the persisted queue is
the single source of truth for all three faces (Batch
enqueues, the service drains, the Queue screen edits).
(3) QueueService — the SubtitleService pattern:
foreground service (dataSync), partial wake lock,
notification with live progress and an instant
cancel-current action, one job at a time in FIFO order.
Cancelling the current job marks it CANCELLED and the
drain moves on; stopping the queue cancels the current
job and leaves the rest WAITING. A failed job records
its FFmpeg error excerpt (or its trim-range reason, or
"output failed validation" when validateExport rejects
the result) on itself and never kills the drain. A
final notification reports the drain's done/failed
counts. (4) ui/QueueTools.kt — BatchScreen (operation +
its own settings, the tools' own controls and strings;
multi-pick up to 20 videos; each is inspected and
enqueued; an unreadable file is skipped and reported; a
trim whose range cannot fit a file is enqueued already
FAILED with its reason, visible rather than silently
dropped) and QueueScreen (the work order with per-job
state, the running job's progress, cancel-current /
stop / clear-waiting / start controls, per-job Remove,
and per-job Save). Outputs land in the exports
directory; publishing follows the standing split
(TD-018) — video to the Studio gallery, audio to
Downloads, document-picker fallback — and registers
the Project on the same press (TD-016), exactly like
the single-file tools. No work draft: the queue itself
is the durable state, persisted at every change.

THE PROOFS (host, this sandbox; Gradle cannot run
here). Full type-check of all 53 main sources plus the
generated R.java with the embeddable Kotlin 2.0.21
compiler and the embeddable Compose plugin: 0 errors
(5 warnings, all pre-existing). Test source set (25
files) compiles clean. Full host unit suite: OK (183
tests) — the 166 of 0.12.0 plus 17 new JobQueueTest
cases covering FIFO order, replace-by-id, every legal
and illegal state transition, remove-refuses-running,
clear-waiting, requeue-running, mark-saved gating, the
JSON round-trip including an Arabic file name,
garbage-decode safety, unknown-op skipping, the
compress preset mapping, output naming, project kinds,
and the exact FFmpeg arguments per operation. aapt2
compiles and links both strings files (the link also
regenerated R.java with the 23 new m8 strings);
strings parity 284/284 with identical name sets.
Manifest gains only the QueueService declaration; no
INTERNET permission. The first CI run under the signed
release workflow is the remaining proof and is reported
with the delivery.

## TD-040 — Milestone 7: AI enhancement + 4K upscale (0.14.0, 2026-12-01)

THE ORDER. The owner closed the editor with "finish the
rest today": the last two placeholder cards — AI video
enhancement (dashboard index 0) and 4K upscale (index 1)
— become real, with the honest limits disclosed to and
accepted by him that morning written into the tools
themselves. Scope fences held throughout: no seek-bar,
ComparePlayer or preview changes; no change to any
existing tool, auto-sync, transcription, translation,
the burn, or the queue; no INTERNET permission; the M7
dashboard tags are removed for exactly what shipped.

THE PROOF GATE (measured BEFORE any app code, on this
throttled host: 1.5 shared CPUs, ffmpeg 8.1.2, ONNX
Runtime). The AI card ships only if a small genuine
super-resolution network beats a plain Lanczos upscale
measurably on real frames. Three candidates were tried:

(1) FSRCNN x2 (Saafke/FSRCNN_Tensorflow, Apache-2.0;
38,973 B .pb converted to ONNX via tf2onnx, conversion
verified numerically against the TF original, max abs
diff 0.0003). Y-channel PSNR vs the Lanczos upscale of
the same frame: test pattern -2.08 dB, synthetic detail
-0.42 dB, real photograph -0.96 dB — WORSE than Lanczos
on every content type, under both PIL-bicubic and
ffmpeg-bicubic degradations. The checkpoint is
undertrained (the OpenCV tutorial itself notes the
brief training). REJECTED on measurement.

(2) ESPCN x2 (fannymonori/TF-ESPCN, Apache-2.0). As
converted it produced 5 dB garbage — unusable.
REJECTED.

(3) QuickSRNetSmall x4 (Qualcomm AI Hub Models release
v0.67.0 float ONNX asset; licence BSD-3-Clause at every
link of the chain: the HF repo tag, the
qualcomm/ai-hub-models repo, and the trained weights'
origin, quic/aimet-model-zoo's LICENSE.md). Fixed
shape: 1x3x128x128 RGB in [0,1] ("image") to 1x3x512x512
("upscaled_image"). The release ships the weights as an
external data file; they were inlined into a single
self-contained ONNX (153,940 B, sha256
d617f4d4d7a7956bb54fb549be62c4477f68fd4c87b755933d376fa0c67dfb17)
and the inlined file's outputs verified BIT-IDENTICAL
to the upstream asset. RGB-PSNR vs Lanczos x4, native
protocol: test pattern +0.13 dB, synthetic detail
+0.29 dB, real photograph +0.42 dB — positive on every
frame. PASSED, and it is the model the APK bundles
(assets/quicksrnet_small_x4.onnx.b64, decoded on first
use like gtcrn.onnx.b64; the BSD-3 text ships beside it
as assets/QUICKSRNET-LICENSE.txt). The bundled asset
was re-hashed after packaging: identical sha256.

TIMING (same host). One 128x128 tile: 21.5 ms. A
320x180 frame (6 tiles): ~105 ms inference-only,
~478 ms/frame for the FULL pipeline (decode, inference,
x4 PNG write, segment encode) measured in the
end-to-end run below. A 640x360 frame (18 tiles):
624 ms inference-only. The upfront estimate plans a
mid-range phone at 20 s per input megapixel-frame
(the host's full-pipeline 8.3 s x ~2.4), and the UI
labels it an estimate.

END-TO-END HOST PROOF with the bundled file: a 3 s
320x180 @24 fps clip with tone audio was extracted to
72 PNG frames, tile-enhanced (the exact SrPlan tiling
the app ships), encoded in 24-frame segments
(libx264 CRF 18), concatenated by stream copy and
muxed with the original audio. ffprobe of the result:
1280x720 (exactly x4), 72 frames, 3.000 s, AAC audio
present.

THE CEILING (from the measurements, enforced in the
pure plan and re-checked in the service against the
extracted frame count, the ground truth): input at
most 854x480 px and 120 s; at most 25 input
megapixel-frames and at most 900 frames. At the budget
edge that is ~4.5 s of 640x360 @24 fps or ~18 s of
320x180 @24 fps, an estimated ~8 minutes on a typical
phone worst case — shown BEFORE starting, with cancel
available throughout. Beyond the ceiling the tool
refuses with the reason on screen and suggests the
trim tool or the 4K upscale instead of starting a job
that cannot finish sanely.

KNOWN LIMITS, stated plainly. Frame timing is rebuilt
at a constant rate (the source's declared fps), so a
strongly variable-frame-rate recording can drift
against its audio; the x4 output of a large input is
heavy to encode, which is why the ceiling exists; the
measured gain over Lanczos is real but modest
(+0.13..+0.42 dB) — the card's hint says the network
is real and slow, not magic.

THE DESIGN. (1) The 4K tool: media/VideoFxPlan.kt
(Upscale4kPlan, pure) fits the source inside
3840x2160 by its limiting dimension — one scale factor,
aspect preserved, never a crop — with even-dimension
targets for libx264; a source that already fits the
box returns null and the screen says so instead of
faking an upscale. MediaCommands.upscale4k runs the
house encode family (libx264 veryfast CRF 20, AAC
160k, scale decided in Kotlin per the compress
lesson) inside UpscaleService (the SubtitleService
pattern: foreground dataSync service, wake lock,
progress notification, instant cancel). The card's
hint line is honest in both languages: dimensions
grow, detail is not invented. (2) The AI tool:
media/SrEngine.kt runs the bundled network through
the shipped ONNX Runtime (4 intra-op threads) over
overlapping 128x128 tiles (stride 120, 4 LR px seam
drop); SrPlan.keepRange partitions the output axis
exactly — proven by a property test over ten axis
lengths — and frames smaller than a tile are
edge-padded and cropped by the same ranges.
EnhanceService runs the proven pipeline: extract
PNGs, enhance in 24-frame chunks (each chunk encoded
to a CRF 18 segment and its PNGs deleted, so disk
stays bounded), concat by stream copy, mux the
original audio (MediaCommands.muxSrAudio). Cancel is
checked between frames, not just between FFmpeg runs.
(3) Both services stop at the exports directory;
publishing to the Studio gallery and registering the
Project (new kinds UPSCALED and AI_ENHANCED, with
Projects-screen icon and label branches) happen only
on Save — the standing manual-save rule. Dashboard
milestone tags for both cards removed (7 -> 0).

THE PROOFS (host, this sandbox; Gradle cannot run
here). Full type-check of all 58 main sources plus
the generated R.java (embeddable Kotlin 2.0.21 +
embeddable Compose plugin): 0 errors (5 warnings,
all pre-existing). Test source set (26 files)
compiles clean. Full host unit suite: OK (201
tests) — the 183 of 0.13.0 plus 18 new: 13
VideoFxPlanTest (fit geometry incl. portrait and
already-fitting, tile starts, the partition property,
budget math, all three refusals, the estimate rate)
and 5 MediaCommandsTest additions (argument ORDER
for the upscale, frame extraction, segment encode,
concat, and the audio mux). aapt2 compiles and links
both strings files and the manifest (two new service
declarations); strings parity 307/307 with identical
name sets (23 new m7/proj strings). No INTERNET
permission. The first CI run under the signed
release workflow is the remaining proof and is
reported with the delivery.

## TD-041 — 0.14.1: the three field findings on 0.14.0 (2026-12-01)

THE ORDER. The owner field-tested 0.14.0 the same day and
reported three findings, in his words: (1) «الذكاء
الاصطناعي لايعمل» — the AI enhance refused his real clip;
(2) «الترقيه الى 4k لاتوجد معاينه للفيديو قبل وبعد
المعالجه» — no before/after preview after the 4K run
(the run itself worked: 360x640 -> 1216x2160 inside the
box, saved to the Studio gallery); (3) «مرحلة الاعدادات
فارغه» — the Settings page was still the milestone stub.
Exactly these three items were fixed, nothing else.

ITEM A — THE CEILING, RE-DERIVED BY MEASUREMENT. His
clip: 360x640 portrait, 8 s, 263 extracted frames =
60.6 input megapixel-frames. The shipped plan refused
it ("needs 263 frames, above the limit of 108 frames
for this size") because TD-040's 25 MP-frame budget
binds first at that size (floor(25 / 0.2304) = 108).
The refusal mechanics were correct; the budget was
wrong for real use. The end-to-end pipeline of TD-040
(mt117/e2e.py, the exact tiling the app ships, the
bundled model file — sha256 d617f4d4..., re-verified
against the packaged .b64 asset) was re-run on the
host at exactly 360x640 (mt118/measure360.py): 72
frames, 18 tiles/frame; extraction 0.87 s, enhance +
segment encode 80.43 s (of which inference alone
19.06 s), concat + mux 0.49 s — full pipeline 81.79 s
= 1.136 s/frame = 4.93 s per input megapixel-frame;
inference alone 0.265 s/frame. ffprobe of the result:
1440x2560 (exactly x4), 72 frames, 3.000 s, AAC
present. From the two full-pipeline host points —
TD-040's 320x180 (0.478 s/frame at 0.0576 MP) and this
run (1.136 s/frame at 0.2304 MP) — the cost fits a
fixed 0.259 s/frame plus 3.81 s per MP-frame. The
budget is now 100 MP-frames: the owner's case
(60.6 MP-frames, cap 434 frames at his size) is
admitted with headroom, and a genuine ceiling still
binds beyond it — the largest frame for the longest
duration (854x480 x 120 s at 30 fps, 3,600 frames
against a 243-frame cap) is still refused
OVER_BUDGET, and the 854x480 / 120 s / 900-frame
limits are unchanged. The upfront estimate switched
to the fitted two-term model at TD-040's phone factor
(~2.4x host): 0.621 s/frame + 9.140 s per MP-frame.
At that rate the owner's clip estimates at ~717 s
(~12 minutes, shown before starting, labelled an
estimate, with frame count and output size as
before), and the worst admitted job estimates at
~25 minutes — tens of minutes, not hours. Model,
tiling, chunking, cancel and both services' pipeline
behaviour are untouched; EnhanceService's re-check
against the extracted frame count follows the same
SrPlan.maxFramesFor, so it admits and refuses in step
with the plan automatically.

ITEM B — BEFORE/AFTER PREVIEW, BY REUSE ONLY. Both
services already hold the prepared local input file
(prepareInputFile); their Done states now carry it.
FxResultCard renders the MediaTools pattern verbatim
on top of the result: the «compare» title, the shipped
CompareTabs, and the shipped ComparePlayer switching
between the input file and the output file — applied
to both the 4K result card and the AI-enhance result
card. ComparePlayer, every seek bar, and all preview
playback behaviour are byte-untouched: reuse only,
exactly as the order's hard fence required.

ITEM C — A REAL SETTINGS SCREEN. Inventory of the
shipped app's real preference/storage facts first:
STUDIO_PREFS ("studio") holds current_uri (session
state) and asr_lang (KEY_ASR_LANG — written by the
transcription tool's picker, read by that tool and by
SubtitleService's auto-sync); the correction memories
live in their own prefs stores; on-disk stores are the
exports directory (exportsDir), the decoded model
files (filesDir/asr, quicksrnet_small_x4.onnx,
gtcrn.onnx, std.rnnn, fonts), the four work-draft
files (DraftsRepository), projects.json and
jobqueue.json; the MT models never leave the APK
assets. The new ui/SettingsScreen.kt shows only what
truly wires: (a) the version the package manager
reports for the installed build; (b) the speech-
language default — the same five values the
transcription picker offers, written to the same
KEY_ASR_LANG, so changing it here changes the stored
value the tools read (it is the value itself, not a
copy); (c) storage usage measured live by the pure
media/StorageStats.kt (exports / on-disk models /
drafts), with a working clear-exports action behind
a confirmation — the sweep deletes the exports
folder's contents only; copies saved to the Studio
gallery or Downloads live elsewhere and are never
touched. DraftsRepository grew one accessor
(draftFiles) so the draft file names stay owned in
one place. Deliberately excluded, with reasons: the
correction memories (working data the correction
stations manage in place — a global wipe was never
asked for), current_uri (session state, not a
setting), Projects and the job queue (managed on
their own screens), and the cache (transient and
OS-managed). No fake toggles, no decorative rows.
Dashboard index 13 now routes to this screen; the
«تُبنى هذه الأداة في المرحلة ٩» stub no longer
appears for Settings (ToolStatusScreen remains only
as the fallback for an out-of-range index).

PROOFS. Type-check: all 60 main sources + generated
R.java, 0 errors (5 warnings, all pre-existing); the
test source set (27 files) compiles clean. Host unit
suite OK (206 tests) = 201 at 0.14.0 + planAdmits-
TheOwnersClip + the two re-derived budget/estimate
tests updated + 4 new StorageStatsTest cases. aapt2
compiles and links both strings files and the
manifest; parity 318/318 with identical name sets
(11 new settings strings). Manifest unchanged — no
INTERNET permission. Scope fences held: no other
tool touched; the AI model and pipeline unchanged
beyond the plan's budget/estimate; ComparePlayer
untouched. The signed CI run is reported with the
delivery.

## TD-042 — 0.14.2: the AI enhance cut two seconds off a VFR clip (2026-12-01)

THE FIELD REPORT. The owner enhanced his clip on
0.14.1 (217920.mp4: 360x640, 8 s, 263 frames — a
variable-frame-rate phone recording, true average
263 / 8.0 = 32.875 fps) and the result
(217920_ai_enhanced.mp4) reported a duration of 0:06:
«بعد المعالجه اقتطع ثانيتين من الفيديو» — two seconds
cut after processing. One defect, fixed alone.

DIAGNOSIS (from the shipped code). The pipeline
stamped its reassembled frames at the container's
DECLARED rate, never at the source's true average.
VideoInfo.fps is METADATA_KEY_CAPTURE_FRAMERATE,
falling back to the track's MediaFormat
KEY_FRAME_RATE — for a VFR phone recording that is
the nominal capture rate (~44 fps on the owner's
file), not the average the frames actually span. The
screen passed it to EnhanceService, which handed it
unchanged to MediaCommands.encodeSrSegment
(-framerate before the PNG input). Extraction
(-vsync 0) had faithfully dumped all 263 real frames,
but stamping 263 frames at 44 fps lays them over
263 / 44 = 5.98 s instead of 8.0 s. The final mux
(MediaCommands.muxSrAudio) then applied -shortest,
truncating the original 8 s audio to the squeezed
video — so the delivered file was ~6 s in BOTH
streams. TD-040 had recorded the constant-rate
rebuild as a known limitation; this is that
limitation biting a real clip.

REPRODUCTION (host, mt119, the shipped pipeline
shape and the bundled model file). A VFR-style test
clip was built to the owner's numbers: 132 frames at
44 fps (3.0 s) + 131 frames at 26.2 fps (5.0 s),
concatenated stream-copy on a shared 90 kHz
timescale, plus an 8.000 s tone — ffprobe: 263
frames, format duration 8.000 s, r_frame_rate 44/1
(the declared rate), avg_frame_rate ~33. Run through
the 0.14.1 pipeline exactly as shipped (extract
-vsync 0, enhance, segments at -framerate 44, concat
copy, mux with -shortest): output duration
**5.977 s**, video 263 frames / 5.977 s, audio cut to
5.967 s. Shrink = 2.02 s — the owner's two seconds,
to the frame: 263 / 44 = 5.977.

THE FIX (smallest change that is correct for VFR and
CFR alike). (1) New pure SrPlan.effectiveFps(frame
count, durationMs, declaredFps): the stamp rate is
derived from the extracted truth — the count the
service already counts on disk over the source
duration. EnhanceService computes it after the
ceiling re-check and passes it to encodeSrSegment in
place of the declared rate, which survives only as
the fallback when the truth is unavailable (no
frames, unknown duration, or a derivation above
240 fps, which can only be a metadata glitch). For a
CFR source the derivation hands the declared rate
straight back, so CFR behaviour is unchanged.
(2) muxSrAudio drops -shortest: with the video at
the true duration, neither stream needs trimming,
and the flag's only remaining effect would be
tail-cutting the audio on any residual sub-second
difference. Nothing else moved: model, tiling,
chunking, ceiling/budget, estimate, the plan the
screen shows, and every other tool are untouched.
Honest residue, unchanged from TD-040: the frames
are stamped EVENLY at the one derived rate — a VFR
source's total duration and audio sync are now
preserved, but its internal timing pattern is still
averaged, not carried per-frame.

PROOFS (host, mt119, same harness). The same VFR
clip through the fixed pipeline (segments at the
derived 32.875, mux without -shortest): output
video 263 frames / **8.000 s**, audio 8.011 s at the
source's full 345 audio frames, format duration
8.011 s — within 0.011 s of the input's 8.000 s.
CFR control (320x180, exactly 30 fps, 3 s, 90
frames): derived rate = 30.000 = the declared rate;
output video 90 frames / 3.000 s, audio at full
length (130 frames, 3.018 s) — duration and frames
preserved as before. Type-check: all 60 main
sources + generated R.java, 0 errors (5 warnings,
all pre-existing); the test source set (27 files)
compiles clean. Host unit suite OK (211 tests) =
206 at 0.14.1 + 5 new SrPlan.effectiveFps cases
(VFR average, CFR identity, single-frame,
missing-truth fallbacks, unbelievable-derivation
rejection); MediaCommandsTest's mux case now asserts
-shortest is ABSENT. aapt2 compiles both strings
files; parity 318/318 with identical name sets (no
new strings). Manifest unchanged — no INTERNET
permission. The signed CI run is reported with the
delivery. NOT yet field-verified: the owner's clip
re-run on his phone is the remaining proof.

## TD-043 — 0.14.3: the NLLB 'لا' loop on broken Hindi fragments, and Devanagari fragment joining (2026-12-09)

THE FIELD REPORT. The owner translated a Hindi horror
film (DAANAV) to Arabic on 0.14.2 and found whole
subtitle lines replaced by the word 'لا' repeated
about ninety times, plus lines whose words never
translated. He exported both transcripts from the app
itself: the Arabic output (447 lines) and the Hindi
original (447 lines).

DIAGNOSIS (measured, host, the app's own engine).
The flood line in the Arabic file is 'لا' x99 at
exactly 395 chars, and it appears FOUR times (lines
19, 171, 187, 190) — the same broken source fragment
recurring in the film. The four Hindi source lines are
short ASR-garbled fragments. Run through the shipped
NLLB-200-distilled-600M (quantized, Transformers.js,
the worker's exact call shape: greedy, no generation
bounds), all four reproduced the flood exactly: 99
words, one run of 99. Two control lines reproduced the
phone's outputs word for word ('من هو السير؟'), proving
the host stack is faithful to the phone's engine. Root
cause: the worker called the pipeline with no
repetition guard and no length bound, so on a fragment
the decoder cannot ground, it loops its most likely
token to the generation ceiling — each loop also
burning over a minute of translation time.

THE GUARD (measured before adoption). Five candidate
settings were run on the flood lines plus good lines.
repetition_penalty (1.2 and 1.5) cured the floods but
REWROTE good lines — rejected. no_repeat_ngram_size 2
cured the floods but altered one good line. The winner,
no_repeat_ngram_size 3: flood-19 becomes
'لا، لا، أنا لست كذلك' (5 words, ~7 s instead of ~90 s),
flood-187 becomes 'لا، لا، أنا لا أجد نفسي', and every
good line stayed byte-identical. A proportional token
cap rides along as a hard ceiling for loop shapes a
trigram ban cannot catch: max_new_tokens =
min(200, max(64, 3 x unit words + 40)); measured
combined with the ban, it changed no output. Final
regression with the shipped formula: 21 good lines
across ar->en, en->ar, en->hi, ar->hi, hi->en, hi->ar,
en->tr, tr->ar (reference sentences plus one long
English sentence) — 21 identical, 0 different. The
shipped worker was also driven through a stubbed-
pipeline harness proving the guard options reach every
unit call with the right caps (8/8 checks).

DEVANAGARI JOINING (the owner's second ask: improve
the Hindi transcription itself). The pipeline was
inspected first: language is already locked to the
user's choice, the model is the whisper-medium he
chose at TD-015, decoding is greedy, chunks are sane.
The visible fracture in his lines ('मे र ी ा') is the
recognizer splitting letters from their combining
signs. DevanagariJoin removes exactly the spaces that
can never be word boundaries — before a Devanagari
combining mark, and right after a virama — collapses
3+ space runs and trims. Measured on his real 447
lines before adoption: 254 lines change, and an
integrity check proves only spaces are removed (the
space-stripped before/after strings are identical);
the shipped Kotlin passes the same test on the same
file (254 changed, integrity held, Latin text
untouched). Applied in AsrEngine to Hindi output only,
so the translator downstream receives the joined text
too. HONEST SCOPE, stated to the owner: joining is
cosmetic glue — on badly garbled lines it joins junk
to junk, and it cannot restore letters the recognizer
never heard. A greedy-vs-beam ASR comparison was NOT
run: the sherpa medium model is not present host-side
and downloading ~1 GB on speculation breaks the
owner's no-downloads-without-his-word rule; it stays
an offered, unmeasured option with its 2-3x time cost
named.

NOT changed: the completeness guard, sentence
splitting, the ASR model, decoding method, chunking,
and every other language's behaviour (the MT guard is
in the shared worker, so all pairs gain the loop
protection with the no-harm proof above). NOT yet
field-verified: 0.14.3 on the owner's phone against
the same film is the remaining proof.

## TD-044 — 0.14.4: tofu boxes in the burned Arabic subtitles (2026-12-10)

Field report with screenshot: after transcription,
translation and burn of the DAANAV film, the burned
Arabic cues show boxes between clauses, and some words
have no translation. Measured on the owner's real
447-line Arabic output against the bundled burn font
(Noto Naskh Arabic, 1122 glyphs in cmap): 415 characters
the font cannot draw — `"` x179 (the boxes between
clauses; NLLB wraps speech in quotes), `(` x80, `)` x73,
`-` x10, `[`/`_` x3 each, and whole hallucinated lines
in foreign scripts (Latin «Mind your own»,
«[BLANK_AUDIO», Cyrillic, Japanese, Chinese, Spanish,
Portuguese) — those lines are the «words without
translation». The font has no Latin letters at all, so
any such character burns as a box; the translation file
itself is fine in a text editor.

Owner's order, verbatim: «فقط كتابة بدون أي شيء ولكن
الكتابة تتزامن مع الكلمات» — plain writing only, and
the writing stays in sync with the words. Fix:
BurnTextClean, applied in SubtitleService to the burn
copy only (exports untouched). Decoration — quotes,
brackets, dashes, ellipsis and kin — is stripped in
every language. When the majority of cues carry Arabic
letters the file is an Arabic burn: only what the font
can draw survives (Arabic blocks, digits, sentence
punctuation), and a cue left with no Arabic letter is
dropped rather than shown as boxes. A non-Arabic file
keeps its letters; Latin burn boxes remain a
pre-existing font limit, outside this fix's scope. Cue
timings pass through untouched.

Measured before adoption on the owner's 447 lines:
boxes 415 -> 0, 108 cues stripped of decoration, 13
cues dropped — every dropped cue a foreign
hallucination or bare punctuation («Hmm», «!», the
Cyrillic/Japanese/Chinese lines), no Arabic word lost;
«"أحسنت"» -> «أحسنت», «(ماري)» -> «ماري»,
«¿Sin duda، دي؟» -> «دي؟». The shipped Kotlin passes
the same counts host-side (kept=434, dropped=13,
changed=108, timings asserted unchanged, English-mode
sanity). NOT yet field-verified: 0.14.4 on the owner's
phone, re-burning the same film, is the remaining
proof. Still open from 0.14.3: the owner's verdict on
the four former flood lines, and the cause of the
long-film transcription auto-cancel at ~3% (short clip
transcribes fine; the full pipeline later completed).

## TD-045 — 0.14.5: MP3 extraction dies on a corrupt channel layout (2026-12-11)

Field report with screenshot: converting a video to MP3
(192 kbps) fails outright. The engine log is decisive:
the AAC decoder hits a corrupt frame ("Reserved bit
set", "Invalid data found when processing input") and
reports 13 channels with no layout; libmp3lame accepts
mono/stereo only, so the automatic aresample rematrix
to stereo cannot be built — "Rematrix is needed between
13 channels and stereo but there is not enough
information to do it" — and the whole conversion dies
with a zero-byte output. An AAC encoder refuses 13
channels, so the 13 is decoder misreading, not a real
encode.

Reproduced host-side with a synthesized 13-channel
unknown-layout stream: the shipped command fails with
that exact rematrix line; the same command plus an
explicit pan downmix (`pan=stereo|c0=c0|c1=c1`, first
two channels) yields a valid stereo MP3, and pan also
survives mono and 5.1 inputs. Normal stereo, 5.1 and
mono files all pass the plain command unchanged.

Fix: a rescue ladder in MediaEngine.runExtractAudio —
plain command first (its proper downmix keeps the centre
channel on sane surround tracks, which pan c0/c1 would
drop), and on failure, never on cancel, one retry with
the pan command. Wired into both extraction call sites:
the single-file tool and the queue service. Unit test
asserts the pan argument's position and that the plain
command stays pan-free. NOT yet field-verified: 0.14.5
on the owner's phone against the same video.

## TD-046 — 0.14.6: the rescue ladder meets the corrupt frame itself (2026-12-11)

Field report, same evening as 0.14.5: MP3 extraction now
closes the whole app (Samsung error dialog), and clearing
cache did not help. Reading: 0.14.4 stopped at the
rematrix wall with an error card; the 0.14.5 pan rescue
passes that wall and decodes INTO the corrupt AAC frame
that invented 13 channels, and the native decoder dies
there — a process crash no Kotlin catch can hold. The
exact crash point on the owner's file is unproven (he did
not report the progress percentage, and the file is not
here); the mechanism is the only new code path between
the error card and the crash.

Fix: harden the rescue command only — discard corrupt
packets before decode (-fflags +discardcorrupt,
-err_detect ignore_err, both input options) and append
aresample=async=1 after the pan so dropped packets leave
no timestamp hole. A dropped corrupt packet costs a
fraction of a second of audio; the alternative is the
crash. Host-side the hardened command produces valid
stereo MP3s from all five synthetic cases: 13-channel
unknown layout, byte-corrupted AAC (40 flipped bytes),
mono, stereo, 5.1. The plain primary command is
unchanged. NOT yet field-verified: 0.14.6 on the owner's
phone against the same video; if it still crashes, the
next evidence step is the file itself, or the progress
percentage at the crash.

## TD-047 — 0.14.7: extraction rescue moves to the platform decoder (2026-12-12)

Field verdict on 0.14.6: same crash, ~3 s after the tap.
Host-side, FFmpeg 6.0.1 (the shipped FFmpegKit 6.0-2's
version) survives both synthetic cases (13-channel unknown
layout; byte-corrupted AAC) through the hardened rescue
command — so the crash lives in that file's specific
corruption inside FFmpeg's AAC decoder, unreproducible and
unpatchable blind. Two rescue attempts on conjecture are
enough; the FFmpeg pan rescue is REMOVED, and no FFmpeg
decode of a stream that already failed is attempted again.

New ladder: plain FFmpeg extraction first; on failure, the
platform decoder rung (media/PlatformAudioExtract.kt) —
MediaExtractor + MediaCodec decode the audio track to a
16-bit PCM WAV (first two channels kept), then FFmpeg only
encodes that clean WAV to MP3; for WAV output the platform
WAV is the result. The platform decoder runs in the media
server process, so a corrupt frame surfaces as a catchable
codec error and the app survives to show it. Stall guard
(~30 s without buffer movement), cancel flag wired through
MediaEngine.cancel(), partial WAV deleted on any failure.
Cost: a temporary WAV beside the output (~176 KB/s of
audio) during the rescue only.

Verified host-side: the shipped PlatformAudioExtract.kt
compiles against android.jar and its pure helpers (WAV
header, 13->2 channel downmix, mono/stereo passthrough)
pass; the same assertions are unit tests in CI. NOT yet
field-verified: the MediaCodec decode itself on the
owner's phone against the same video — that is the test
0.14.7 asks for, and if the platform decoder also refuses
the stream, the error card will now say so instead of the
app dying.

## TD-048 — 0.14.8: 64/96 kbps extraction choices (2026-12-12)

Owner's order, same morning his 80-minute film's MP3 came
out 115 MB at 192 kbps — too large to send for subtitle
translation. The extract tool (and the queue's extract
options, kept in step) now offer 64, 96, 128, 192, 320
kbps. At 64 kbps his film's audio is ~38 MB with speech
still clear enough to transcribe. No engine change: the
bitrate already flowed through MediaCommands.extractAudio;
host-checked that libmp3lame honours 64k/96k exactly.
