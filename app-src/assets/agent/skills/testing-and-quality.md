# Testing and quality

Use for test design, validation, regression prevention, acceptance checks, or release confidence.

1. Turn request into observable acceptance cases: target behavior, failure trigger, expected output/state, and one nearby regression case.
2. Choose narrowest meaningful proof first. Keep fixture, environment, input, and expected result deterministic.
3. Preserve failing output before fix. Expand from static to unit, integration, device, or user-visible verification only when evidence requires it.
4. Distinguish test execution, build success, installation, and observed product behavior; each proves different claim.

Report exact commands/checks, result, coverage boundary, and meaningful untested risk.
