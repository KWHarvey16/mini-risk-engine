# Mini risk engine

A learning project in low-latency Java. Read private/SPEC.md (not in Git) before doing any work.

@private/CLAUDE.md

## Scope

- Work on one milestone at a time. Current: **milestone 1**. Do not start the next one
  or add its dependencies until told to.
- Write everything from general knowledge. Never use any employer's code, message
  formats or internal design details.
- Do not weaken or delete a test to make it pass. If a test looks wrong, say so.

## Javadoc

- Every Java file has complete Javadoc: each class, constructor, method and field, whatever
  its visibility.
- In main code, include `@param`, `@return` and `@throws` where they apply. In tests, a sentence
  that says what is being checked is enough.
- Update the Javadoc and comments in the same change as the code they describe.

## Commands

- All tests: `mvn test`
- One class: `mvn test -Dtest=RiskHandlerTest`

## Decisions the tests rely on

- Exposure is quantity * price, reserved and released at the order's own price.
- A value exactly at its limit is accepted.
- Order size is checked first, then position, then exposure. The first failure sets the result code.
- A full order table is reported before any failed limit check.
- An event whose type is not new, fill or cancel is rejected and changes nothing.
- A fill larger than the order's remaining quantity is rejected and changes nothing. The order stays open.
- Fills and cancels find their order by ID and use its saved client, symbol and side, not the event's.
- A new order with the ID of an open order is rejected, and the open order is unchanged.
- A zero or negative quantity (new order or fill) or price (new order) is rejected.
- `RiskLimits` defines absolute maximums so that no calculation overflows a `long`. `RiskLimits.set`
  enforces them for limits, and the handler rejects a new order whose price is above the maximum.
