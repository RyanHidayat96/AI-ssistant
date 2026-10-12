# Privacy and secrets

Use whenever a task touches credentials, personal data, private UI, media, logs, provider calls, or exported artifacts.

1. Classify secret, personal data, private content, public metadata, and derived summary before logging or transmitting.
2. Redact API keys, tokens, passwords, contacts, and private UI text from bubbles, evidence, command previews, and errors.
3. Use least exposure: bounded excerpts, private storage, restricted output paths, and no durable learning for sensitive values.
4. Before data leaves the device, identify the destination, purpose, minimum content, and retention behavior.
5. When printing config or state that may contain a secret, mask the value in the same command that prints it.
6. Preserve enough non-sensitive evidence to verify the result without reconstructing private values.

## Report
- What was touched, redaction applied, destination, retention.
