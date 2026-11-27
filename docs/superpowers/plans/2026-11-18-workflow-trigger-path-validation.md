# Workflow Trigger Path Validation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task.

**Goal:** Make workflow simulation evaluate trigger-driven execution paths in memory and report whether every feasible path reaches END.

**Architecture:** Introduce an in-memory path simulator using compiled workflow nodes, an explicit event queue, per-path lifecycle/variable/trigger state, and canonical state-cycle detection. Share production condition and action semantics; leave database persistence and production execution in `WorkflowEngine`.

**Tech Stack:** Java 21, Spring, Jackson `JsonNode`, existing `WorkflowConditionEvaluator`, `ConstraintExpressionEvaluator`, and JUnit 5/AssertJ.

**Spec:** `docs/superpowers/specs/2026-11-18-workflow-trigger-path-validation-design.md`

## Global Constraints

- No database schema, migration, or write-path changes.
- No changes to real device dispatch, MQTT, adapter behavior, task lifecycle links, or unrelated UI.
- Ordinary `NODE_TO_NODE` connections may form cycles; no loop metadata is required.
- Trigger conditions and action ordering must match normal workflow execution.
- A budget limit produces an inconclusive result, never a passing result.

## Review Focus

- Multiple triggers on one signal: preserve configured trigger/action ordering and edge re-arming.
- Branch inputs: explore each supported feasible value without sharing mutable path state.
- Aggregate inputs: wait for runtime trigger semantics, not graph arrival order.
- Counter loops: evaluate the pre-action value and apply actions in order on each iteration.
- Unknown/unbounded values and state explosion: report inconclusive rather than silently skipping paths.

---

### Task 1: Shared Trigger Semantics

**Files:**
- Create: `Backend/src/main/java/com/smartlab/engine/workflow/WorkflowTriggerSemantics.java`
- Modify: `Backend/src/main/java/com/smartlab/engine/workflow/WorkflowEngine.java`
- Test: `Backend/src/test/java/com/smartlab/engine/workflow/WorkflowTriggerSemanticsTest.java`
- Modify: `Backend/src/test/java/com/smartlab/engine/workflow/WorkflowEngineExecutionTest.java`

**Interfaces:**
- Produces immutable helpers for signal/lifecycle/variable event eligibility, trigger ordering, and condition evaluation against a variable snapshot.
- Existing `WorkflowEngine` uses these helpers without changing persistence, event receipt, or lifecycle behavior.

- [x] Add tests proving an interface signal selects only event-eligible triggers and preserves declaration order.
- [x] Add tests proving interface signals are processed per received event and polling/lifecycle/variable conditions retain production edge-state rules.
- [x] Refactor `WorkflowEngine` to call the shared helpers; keep action execution and persistence in the engine.
- [x] Run `WorkflowEngineExecutionTest` and `WorkflowTriggerSemanticsTest`.

### Task 2: In-Memory Event and State Model

**Files:**
- Create: `Backend/src/main/java/com/smartlab/management/service/db/workflow/WorkflowPathState.java`
- Create: `Backend/src/main/java/com/smartlab/management/service/db/workflow/WorkflowPathEvent.java`
- Create: `Backend/src/main/java/com/smartlab/management/service/db/workflow/WorkflowTriggerPathSimulator.java`
- Test: `Backend/src/test/java/com/smartlab/management/service/db/workflow/WorkflowTriggerPathSimulatorTest.java`

**Interfaces:**
- `WorkflowTriggerPathSimulator.simulate(CompiledWorkflow, JsonNode connections, int stateBudget)` returns immutable path results with outcomes, traces, and issues.
- A path state owns each node's lifecycle, internal variables, trigger edge states, and pending events; forks deep-copy all mutable state.

- [x] Test a single ACTIVE event that transitions START → device/function node → END via declared triggers.
- [x] Test independent branch state copies and verify one branch's variable update cannot affect another.
- [x] Test event queue processing, per-node lifecycle transition validation, variable initialization, and deterministic state fingerprinting.
- [x] Implement the in-memory state/event model; do not call repositories or create temporary device instances.
- [x] Run `WorkflowTriggerPathSimulatorTest`.

### Task 3: Trigger Actions, Branching, and Aggregation

**Files:**
- Modify: `Backend/src/main/java/com/smartlab/management/service/db/workflow/WorkflowTriggerPathSimulator.java`
- Modify: `Backend/src/main/java/com/smartlab/engine/workflow/WorkflowTriggerSemantics.java`
- Test: `Backend/src/test/java/com/smartlab/management/service/db/workflow/WorkflowTriggerPathSimulatorTest.java`

**Interfaces:**
- Simulator consumes ordered `WorkflowTriggerState.actions(trigger)` and shared condition/action semantics; signals are processed per event ID and polling conditions use edge state.
- `EMIT` queues a signal for the connected target interface; `UPDATE` mutates only the current path's state.

- [x] Test UPDATE-before-EMIT and EMIT-before-UPDATE behavior with a loop counter and verify the next event sees the completed action sequence.
- [x] Test conditional true/false paths reach their corresponding END or issue a concrete stalled-path result.
- [x] Test multi-input aggregation is activated by its own triggers and declared threshold, independent of traversal order.
- [x] Test BOOLEAN unknown inputs fork into feasible values; unsupported domains yield an inconclusive issue.
- [x] Implement action execution, connection routing, branch forks, and aggregate behavior using trigger definitions only.
- [x] Run `WorkflowTriggerPathSimulatorTest` and shared semantics tests.

### Task 4: Cycles, Termination, and Device Events

**Files:**
- Modify: `Backend/src/main/java/com/smartlab/management/service/db/workflow/WorkflowTriggerPathSimulator.java`
- Modify: `Backend/src/main/java/com/smartlab/management/service/db/workflow/WorkflowSimulationService.java`
- Modify: `Backend/src/main/java/com/smartlab/management/service/db/workflow/WorkflowStructureWalker.java`
- Test: `Backend/src/test/java/com/smartlab/management/service/db/workflow/WorkflowTriggerPathSimulatorTest.java`
- Modify: `Backend/src/test/java/com/smartlab/management/service/db/workflow/WorkflowSimulationServiceTest.java`

**Interfaces:**
- Device node completion/failure is represented as deterministic in-memory `CMD_STATE` events after model/capability contract checks.
- Repeated canonical state is a nonterminating cycle; state/event budget exhaustion is inconclusive.

- [x] Test a bounded loop whose internal counter exits to END, an unbounded loop, a deadlocked branch, explicit FAILED, device failure, and budget exhaustion.
- [x] Replace `WorkflowStructureWalker` as the proof mechanism with the trigger-path simulator after compiler/preparation checks.
- [x] Preserve current response shape and populate path traces/issues from simulator results.
- [x] Ensure simulation no longer creates temporary instances or dispatches through asynchronous state-machine observation.
- [x] Run `WorkflowTriggerPathSimulatorTest` and `WorkflowSimulationServiceTest`.

### Task 5: Integration Verification

**Files:**
- No additional production files unless a Task 1–4 regression requires a focused fix.

- [x] Run backend workflow-focused tests: `WorkflowDefinitionCompilerTest`, `WorkflowEngineExecutionTest`, `WorkflowTriggerSemanticsTest`, `WorkflowTriggerPathSimulatorTest`, `WorkflowSimulationServiceTest`, and `WorkflowStructureWalkerTest`.
- [x] Run the backend test suite if focused tests pass within the available environment. (Attempted; one unrelated existing `StateMachineEngineTest` error remains.)
- [x] Inspect the final diff and confirm no schema, migration, unrelated adapter, device, or frontend changes were introduced by this feature.
