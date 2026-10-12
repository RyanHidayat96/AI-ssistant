# Testing and quality

Use for test design, validation, regression prevention, acceptance checks, or release confidence.

1. Turn the request into observable acceptance cases: target behaviour, failure trigger, expected output/state, and one nearby regression case.
2. Choose the narrowest meaningful proof first; keep fixture, environment, input, and expected result deterministic. Reproduce the failing case before fixing anything.
3. Expand static checks -> unit -> integration -> device/user-visible verification only as evidence requires. Record exact commands and inputs.
4. Distinguish test execution, build success, installation, and observed product behaviour - each proves a different claim; only the last proves the user-visible outcome.
5. When a suite is the deliverable, prove it fails for the right reason: mutate the protected behaviour, watch the assertion fire, then restore it.
6. Leave the failing output in place until the fix is verified against it.
7. A green suite that never exercises the risky branch proves nothing: for guards and gates, test the REFUSAL path too (assert the blocked branch fires and explains itself), not only the happy path.
8. Prefer host-runnable tests for pure modules: a module with no platform imports can be compiled and executed on any machine, which makes it cheap to run after every edit. Say clearly what such a suite cannot cover (host availability, device APIs) instead of implying it verified them.
9. When the same suite must be run repeatedly during a long task, run it after each applied change - a suite that only runs at the end hides which change broke it.

## Report
- Exact commands/checks, result, coverage boundary, meaningful untested risk, and any check that only passed because it was never exercised.
