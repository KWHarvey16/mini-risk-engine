# Mini risk engine

A learning project in low-latency Java. Read private/SPEC.md (not in Git) before doing any work.

@private/CLAUDE.md

## Scope

- Work on one milestone at a time. Current: **milestone 1**. Do not start the next one
  or add its dependencies until told to.
- Write everything from general knowledge. Never use any employer's code, message
  formats or internal design details.
- Do not weaken or delete a test to make it pass. If a test looks wrong, say so.

## Commands

- All tests: `mvn test`
- One class: `mvn test -Dtest=RiskHandlerTest`

## Decisions the tests rely on

- Exposure is quantity * price, reserved and released at the order's own price.
- A value exactly at its limit is accepted.
- Order size is checked first, then position, then exposure. The first failure sets the result code.
