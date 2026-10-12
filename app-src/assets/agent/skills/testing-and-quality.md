# Testing and quality

Use for test design, validation, regression prevention, acceptance checks, or release confidence.

1. Turn the request into observable acceptance cases: target behavior, failure trigger, expected output/state, and one nearby regression case.
2. Choose the narrowest meaningful proof first; keep fixture, environment, input, and expected result deterministic. Reproduce the failing case before fixing anything.
3. Expand static checks -> unit -> integration -> device/user-visible verification only as evidence requires. Record exact commands and inputs.
4. Distinguish test execution, build success, installation, and observed product behavior — each proves a different claim; only the last proves the user-visible outcome.
5. When a suite is the deliverable, prove it fails for the right reason: mutate the protected behavior, watch the assertion fire, then restore it.
6. Leave the failing output in place until the fix is verified against it.

## Report
- Exact commands/checks, result, coverage boundary, meaningful untested risk.
