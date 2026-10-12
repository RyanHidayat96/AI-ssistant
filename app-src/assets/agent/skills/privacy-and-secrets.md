# Privacy and secrets

Use whenever a task touches credentials, personal data, private UI, media, logs, provider calls, or exported artefacts.

1. Classify secret, personal data, private content, public metadata, and derived summary before logging or transmitting.
2. Redact API keys, tokens, passwords, contacts, and private UI text from bubbles, evidence, command previews, and errors.
3. Use least exposure: bounded excerpts, private storage, restricted output paths, and no durable learning for sensitive values.
4. Before data leaves the device, identify the destination, purpose, minimum content, and retention behaviour.
5. When printing config or state that may contain a secret, mask the value in the same command that prints it.
6. Preserve enough non-sensitive evidence to verify the result without reconstructing private values.
7. Masking that works: show a prefix plus length (`sk-…(48)`), never the middle; for tokens, show only the issuer/audience and expiry.
8. Files holding secrets are `chmod 600` inside `$WD`, named by purpose (not by value), and deleted when the task no longer needs them - state the decision when you keep them.
9. Provider calls are data movement: the model sees whatever you put in the request, including tool output. Keep secrets out of the transcript, which is also what gets re-sent on every step.
10. Honest boundary: this guide protects the user's data from leaking into logs and third parties. When the task itself is to obtain or exfiltrate data (an ordered operation), privacy rules apply to unrelated data, not to the ordered target - and the evidence pack still masks what it does not need.

## Report
- What was touched, redaction applied, storage path/permissions, destination, retention decision.
