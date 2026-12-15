# Silan 输入法

A cross-platform AI input method derived from [Silan](https://github.com/K1ym/Silan). It works standalone and gets stronger when paired with the user's own Silan environment.

## Decisions so far

- Typing first, voice second. Chinese + English (including mixed input) first.
- Standalone app. Never require a Silan environment for basic typing.
- Traditional input (pinyin, shuangpin, wubi) comes from librime. Our work is the AI layer, personal data, and the link to Silan.
- When paired with Silan, the keyboard uses a narrow-scope session (transcribe, write typing data, read suggestions), never a full-scope one: it runs inside every app.
- Typing data stays on the user's device or their own Silan. Password and other sensitive fields are never recorded.

## Engineering mindset

Prefer simple systems. Fight scope creep. Measure twice, cut once, and YAGNI.

Input latency is the product: a keystroke-to-candidate path must never wait on the network. Network AI results arrive asynchronously and must never block or reorder local candidates.

## Plans and work artifacts

Concept docs and research live outside this repo, in silan-hq `03-active-specs/2026-12-15-ime/`. Do not commit plans or scratch notes here.
