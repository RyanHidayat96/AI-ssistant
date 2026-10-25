# Codex-Informed Behavioral Contract

## Purpose

AI-ssistant will target observable agent behavior, not proprietary Codex implementation. This contract defines stable behavior that later phases must test with synthetic fixtures. Fixtures use generated prompts, mock tool outputs, and fake artifact paths only.

## Core turn contract

1. A submitted prompt receives immutable client identity before any model request.
2. One coordinator owns one active turn. Model dispatch is serial unless a future explicit parallel contract is added.
3. A model response may request a bounded tool batch. Tool outcomes become durable evidence before the next model request.
4. User-visible milestones are committed events. They remain visible while active and after stop/pause/failure.
5. A final response may replace the live presentation, but raw activity remains expandable and exportable.
6. A side effect records intent, idempotency key, execution result, and fresh postcondition evidence where possible.
7. A verified success ends the relevant action path. The coordinator does not continue unrelated inspection or repeat effectful action.

## Required synthetic traces

| Trace | Required observation |
|---|---|
| Answer-only turn | One user event, one final answer, no live activity terminal label misuse. |
| Planned task | Goal, bounded next step, meaningful milestone, final verified summary. |
| One tool call | Request, result, evidence reference, concise activity row, no raw-output flood. |
| Tool batch | All bounded calls finish before next model turn; batch outcome is durable. |
| Long command | Grouped command card, streaming tail cap, cancel/exit distinction, artifact link. |
| Provider wait | Durable waiting state, retry metadata, manual retry/resume does not duplicate prior tool batch. |
| Stop during work | Current activity freezes, last checkpoint remains visible, no lost prior milestone. |
| Process restart | Coordinator rehydrates durable state; no prompt/effect replay. |
| Queue and steer | Stable intent IDs, deterministic order, conflicting request reports code not duplicate work. |
| Verified external action | Postcondition prevents second identical input/click/send/install/file mutation. |
| Missing capability | Structured unavailable result and remediation; no false success. |
| Target operation | Target lease/border state tracks actual operation, and AI-ssistant UI cannot become action target. |

## Compatibility rule for existing user configuration

Model, provider, behavior/personality configuration, skills, prompts, and task options selected by the user are configuration inputs. A migration may version, display, and scope them, but may not silently replace their meaning or mutate an active-turn snapshot.

## Deliberate Android differences

| Desktop pattern | Android behavior |
|---|---|
| Browser reconnect | Activity/service/repository recovery with durable event cursor. |
| Rust gateway process | Native repository plus foreground-capable execution service. |
| Browser terminal | Root/non-root execution adapter and optional Termux bridge. |
| Desktop visual computer use | Accessibility/capture adapters with Android target lease and overlay filter. |
| Monaco editor | Native bounded file and diff renderer. |

## Unknown behavior register

No proprietary-binary behavior is assumed merely because a similar wrapper/UI control exists. Unknown items remain unknown until a non-secret observable contract or supported public interface verifies them. Current REA audit did not recover executable source or internal function behavior.
