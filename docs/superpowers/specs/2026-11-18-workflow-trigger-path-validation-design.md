# Workflow Trigger Path Validation Design

**Status:** Approved for implementation by the user's instruction to proceed with this plan.

**Supersedes:** The 2026-08-28 workflow simulation design's trigger-agnostic structure traversal for path coverage. Device temporary-instance behavior outside path coverage is unchanged by this feature.

## Intent

Workflow simulation must determine whether every reachable trigger-driven execution can reach a successful END. It must follow the same trigger conditions, action order, lifecycle transitions, variable updates, and signal routing as normal workflow execution. The current graph walk follows every connection without evaluating triggers, and treats a revisited node as completed coverage; that cannot prove execution reaches END.

## Goals

- Explore workflow execution in memory, without creating tasks or writing database rows.
- Use the production workflow condition, expression, and trigger-action semantics so validation does not drift from runtime.
- Explore each feasible branch, preserve independent variable/lifecycle state per path, and report a concrete path when it stalls, fails, or loops forever.
- Let ordinary connections form cycles. Use the full execution state, including internal variables and pending signals, to detect repeated states.
- Keep the existing compiler and structural checks as the initial validation stage.
- Keep device-model and capability checks; simulate device completion and failure signals in memory rather than dispatching temporary instances through asynchronous state-machine output.

## Outcomes

- A path passes only after END's successful lifecycle behavior completes.
- An explicit FAILED/TERMINATED outcome is reported as a controlled unsuccessful path.
- A state with no pending event, no enabled trigger, and no successful END is reported as stalled.
- A repeated full state is reported as a nonterminating cycle.
- Unknown external inputs are explored over supported finite domains (BOOLEAN and enumerated values). Unsupported/unbounded domains produce an inconclusive issue instead of a pass.
- Exploration budget exhaustion is inconclusive, never success.

## Architecture

Add an in-memory path simulator over `CompiledWorkflow`. It consumes workflow events from an explicit queue, applies lifecycle and variable changes, evaluates eligible triggers with the shared `WorkflowConditionEvaluator`, executes ordered `UPDATE`/`EMIT` actions with shared expression semantics, and routes emitted signals only over matching compiled interface connections. Device nodes use deterministic in-memory command events. Path states are copied at nondeterministic inputs and keyed canonically for cycle detection.

The simulator is invoked by `WorkflowSimulationService` after normal workflow preparation/compilation. The structural walker is no longer used as proof of executable paths. Interface signals are evaluated once per received event; polling/lifecycle/variable conditions retain production edge-state behavior. Existing report DTOs carry path traces and issues; no schema or database changes are part of this feature.

## Scope and constraints

- Do not alter database schemas, migrations, task execution links, real device dispatch, MQTT, adapters, or unrelated UI.
- Do not require an explicit loop/back-edge declaration.
- Preserve the production workflow engine's event-driven trigger eligibility, rising-edge behavior, and action order.
- Reuse existing expression and condition evaluators; do not invent new operators.
- Bound total explored states and events. Report inconclusive on budget exhaustion.

## Implementation approach

Use a dedicated in-memory simulator and extract only the workflow trigger semantics needed to share condition evaluation, event eligibility, action order, and edge-state behavior. Keep database persistence and task scheduling in `WorkflowEngine`; the simulator supplies an in-memory execution boundary. This avoids invoking temporary device instances and their asynchronous state snapshots during path proof.

## Verification

Cover a straight path to END, conditional branches with both outcomes, multi-input aggregation, action order with a counter update, finite ordinary-edge cycles, unbounded cycles, dead ends, device completion/failure, unsupported external domains, and state-budget exhaustion. Existing structural/compiler validation remains covered by its current tests.

## Current implementation boundaries

- `SUBFLOW_NODE` is reported as inconclusive until nested trigger-path expansion is implemented; it is never counted as a successful path.
- Device commands use an in-memory `COMPLETED` result by default after workflow preparation checks. Tests can supply a deterministic `FAILED`/`ABORTED` result; this does not predict physical device faults.
- BOOLEAN variables without an initial value are explored as both values. Other missing/unbounded values are reported inconclusive.
