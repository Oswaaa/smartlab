# Hybrid Trigger Simulation Implementation Plan

> Execute inline in the existing `codex/workflow-loops-validation` branch. Keep the current trigger path simulator as the route authority and reuse the legacy temporary-device probe for DEV_NODE checks.

**Goal:** Restore device-model probing and recursive subflow validation without losing trigger-aware cycle and terminal-path simulation.

**Architecture:** `WorkflowTriggerPathSimulator` continues to evaluate lifecycle, signal, variable, and round triggers. It receives per-execution device probe results from the temporary-device state machine/adapter probe and recursively simulates subflows, returning child terminal outcomes to the parent. `WorkflowStructureWalker` supplies the device probe only; it does not decide workflow reachability.

**Constraints:** No database schema changes; do not use live device instances; retain existing trigger path semantics and explicit failure-path reporting; no subflow recursion loops (detect and report them); always release temporary instances.

## Tasks

### Task 1: Device probe integration

- Add a failing test proving a reachable DEV_NODE with an unaccepted `WF_EXECUTE_START` or failed/missing adapter completion does not simulate as success.
- Extract/reuse the existing `WorkflowStructureWalker` probe behavior through a narrow per-node probe API.
- Invoke the probe only when the trigger simulator reaches and starts that device execution; translate probe results to CMD_STATE events so device lifecycle triggers decide continuation/failure.
- Verify repeated visits in a bounded loop probe each execution and temporary instances are cleaned up.

### Task 2: Recursive subflow simulation

- Add failing tests for a successful nested subflow, a child failure path, and recursive subflow reference detection.
- Resolve and compile child definitions on demand; recursively run the same trigger simulator with a stack guard and shared device-probe runtime.
- For each child path, resume the parent with SUBFLOW_COMPLETED on child success; preserve child failure as a failed terminal path; propagate inconclusive child issues as blocking.
- Prefix child path traces with the parent SUBFLOW_NODE and preserve separate successful/expected-failure paths.

### Task 3: Service and report verification

- Wire the per-request temporary instance/probe context into `WorkflowSimulationService` and clean up instances in `finally`.
- Add service-level tests for device failure, nested subflow success/failure, and cleanup after exceptions.
- Run focused backend tests and compile the backend and frontend; inspect the final diff for database/schema migration files and unrelated changes.

## Review focus

- A device probe failure on a trigger-reachable path must not be hidden by a sibling successful path.
- A device node in an unreachable branch must not determine that branch's simulated result.
- A subflow with both success and expected-failure paths must keep those outcomes distinct.
- Nested/cyclic subflow references must terminate with a blocking simulation issue, not recurse indefinitely.
- A probe exception or timeout must still clean up all temporary instances.
