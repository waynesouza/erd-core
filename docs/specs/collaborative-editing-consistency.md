# Spec: Consistent collaborative editing (erd-core)

| | |
|---|---|
| **Status** | Proposed |
| **Date** | 2026-12-02 |
| **Project** | `erd-core`. The client side is in `erd-client/docs/specs/collaborative-editing-consistency.md`. |
| **Origin** | Post-defense review of the monograph by Prof. Valadão: questions A.2, A.3 and A.4 of the defense, and decision D5 (fix the inexpensive defects, document the rest) |

## 1. Summary

The review asked what happens when collaborators' edits collide with the table locks. Reading the code
confirmed four defects. This spec fixes them on the server:

| # | Change | Review item | Priority |
|---|---|---|---|
| C1 | Patches tell created elements from updated ones, so an update never re-creates an element another user deleted; links left without one of their tables are dropped | A.4 | Required |
| C2 | Every lock release is announced with its reason, including expiry, which today is silent | A.3 | Required |
| C3 | Asking again for a lock the user already holds renews it, so an editor left open does not lose its lock | A.3 | Required |
| C4 | The server enforces lock ownership when it applies a patch and tells the sender what it rejected | A.2, A.3 | Required (decided on 2026-12-02) |

C1 changes the `/app/patch` contract, so the client must follow (companion spec). Every change is backward
compatible, so the server ships first.

### Assumption: a single instance

The prototype runs as **one instance** of `erd-core`, by design: there is no horizontal scaling. This spec
relies on that:

- Locks stay in the in-memory `ConcurrentHashMap` of `CollaborationService`; nothing is shared between
  processes.
- Patches to a project stay serialized by the per-project monitor of `WebSocketService`
  (`synchronized (monitorOf(projectId))`). The lock checks of C4 run inside that same monitor.
- The stale-lock scheduler (C2) runs once, in that instance.

Nothing here adds distributed locking or coordination. Several instances remain Future Work (section 8).

## 2. Current behavior

| Scenario (review) | What happens today | Where |
|---|---|---|
| **A.4.** A moves table X; before A's change is sent, B deletes X | A's patch carries X in `upsertNodes`; the server merges by id and **re-creates X for everyone** | `WebSocketService.merge` (`byId.put` for every upsert) |
| **A.2a.** B deletes a table A is editing | The delete is not checked against locks, on either side; A's editor stays open, and A's save re-creates the table (A.4) | client `deleteSelection` → `handleRemove`; server `applyPatch` |
| **A.2b.** B creates or removes a relationship whose `from` table A is editing | B's client adds or removes the foreign key column in that table without checking the lock; when A saves, A's copy of the table replaces it and the column disappears while the link stays | client `createOneToOneOrOneToManyRelationship`, `removeRelationship`; server `applyPatch` |
| **A.2c.** Someone imports an SQL script while A is editing | Already handled: `DdlService.importDdl` releases the project locks and announces them, and the new revision discards stale patches | `DdlService`, `WebSocketService.replaceDiagram` |
| **A.3.** A keeps the editor open past 5 minutes | `cleanupStaleLocks` (every 2 min) drops A's lock **without notifying anyone**; B can then lock and edit; when A saves, the last write wins and B's edit is lost, because `applyPatch` does not check ownership | `CollaborationService.cleanupStaleLocks`, `WebSocketService.applyPatch` |
| **A.5.** Two server instances | Out of scope: the prototype runs a single instance (see section 8) | |

## 3. C1: created and updated elements

### 3.1 Contract

`DiagramPatchRequestDTO` gains four lists:

| Field | Meaning |
|---|---|
| `createdNodes`, `createdLinks` | Elements the sender created (their ids were not in the sender's base state) |
| `updatedNodes`, `updatedLinks` | Elements that existed in the sender's base state and changed |
| `removedNodeIds`, `removedLinkIds` | Unchanged |
| `upsertNodes`, `upsertLinks` | **Deprecated.** Still accepted with today's rule, so a client that has not been updated keeps working; remove them once the new client is live |

### 3.2 Merge rules in `WebSocketService.applyPatch`

1. Removals: as today.
2. **Updates apply only to elements that still exist.** An update for an id missing from the current state
   is dropped: another collaborator deleted that element.
3. Creations append elements whose id is new. A creation whose id already exists is treated as an update
   (the same patch sent twice).
4. Legacy upserts keep today's behavior.
5. **Links without one of their tables are dropped** after nodes and links are merged: a link survives only
   if both `from` and `to` match the `key` of a node in the result. Links name their tables by key, not by
   id.
6. The revision check and the broadcast stay as they are.

`merge(current, upserts, removedIds, idOf)` becomes
`merge(current, created, updated, upserts, removedIds, idOf)`, or a small `PatchMerge` helper, kept static
and pure so it can be tested without Spring.

## 4. C2: announce every lock release, with its reason

- Add the enum `LockReleaseReason { USER, DISCONNECTED, IMPORT, EXPIRED }`.
- `CollaborationNotifier.lockReleased(lock, reason)` adds `"reason"` to the payload of `ENTITY_UNLOCKED`.
  Existing callers pass:
  - `CollaborationController.unlockEntity` → `USER`
  - `WebSocketEventListener` (session disconnect) → `DISCONNECTED`
  - `DdlService.importDdl` → `IMPORT`
- Split expiry in two:
  - `CollaborationService.removeStaleLocks(LocalDateTime cutoff)` removes and **returns** the expired
    locks (pure enough to unit-test);
  - a small `@Component StaleLockScheduler` with the existing `@Scheduled(fixedRate = 120000)` calls it with
    `now - 5 min` and announces each lock with `EXPIRED`.

  This keeps `CollaborationService` free of messaging and avoids a dependency cycle.
- Keep the 2- and 5-minute values. Moving them to constants (or to `erd.app.collaboration.*` properties)
  makes it clear, also in the monograph, that they are parameters of the prototype.

The current client ignores unlock messages about the user's own locks; it starts reading `reason` in the
companion spec. Clients that do not know the field ignore it.

## 5. C3: renew a lock its owner asks for again

`CollaborationService.lockEntity` returns the existing lock unchanged when its owner asks again. It should
renew it instead:

```java
EntityLockDTO result = entityLocks.compute(entityId, (id, existing) ->
        existing == null || existing.getUserEmail().equals(userEmail) ? candidate : existing);
if (!result.getUserEmail().equals(userEmail)) {
    throw new RuntimeException("Entity is already locked by " + result.getUserEmail());
}
return result;
```

`compute` keeps check-and-claim atomic, as `putIfAbsent` does today. The client renews the lock every
2 minutes while the editor is open (companion spec), so a lock only expires when the client stops
responding.

## 6. C4: enforce lock ownership on patches

The client checks (companion spec) give immediate feedback, but only the server is authoritative: it is the
only place where every collaborator's changes meet.

- `WebSocketController.handlePatch` passes `principal.getName()` (the email, as in `canEdit`) to
  `applyPatch(patch, editorEmail)`.
- Before merging, look up each affected node in the lock map (lock key = node id; the client locks by
  `entity.id`):
  - **Removal** of a node locked by someone else → rejected.
  - **Update** of a node locked by someone else → only `location` is applied: moving a table stays free, as
    today. If anything other than `location` changed, the rest is rejected.
  - **Creation, update or removal of a link** whose `from` node is locked by someone else → rejected. The
    `from` table holds the foreign key column (`fromColumn`).
- Run the checks inside the per-project monitor, right before the merge, reading the lock map directly
  (`CollaborationService` needs a read method such as `findLock(entityId)`). In a single instance this is
  enough. The lock is taken over REST, outside the monitor, so a patch can still be applied an instant
  before another user takes the lock. That is the same order the two requests reached the server, and no
  extra synchronization is needed on the server. The new lock owner's editor, however, may have opened with
  the previous version of the table; the client brings it up to date (companion spec, K5).
- Accepted operations are applied and broadcast as usual.
- If something was rejected, announce `PATCH_REJECTED` on `/topic/collaboration/{projectId}` with payload
  `{ userEmail, nodeIds, linkIds, reason: "LOCKED" }`. The sender's client reverts those elements and
  explains why (companion spec).

## 7. Tests

The build requires **100% line, branch, method and class coverage** (JaCoCo), and PIT runs over
`com.erd.core.*`.

| Test | Cases |
|---|---|
| `WebSocketServicePatchTest` | update of a deleted node dropped; creation appended; repeated creation treated as update; legacy `upsert*` unchanged; dangling links dropped; C4: removal, structural update and link change of a node locked by someone else rejected, location-only update accepted, `PATCH_REJECTED` sent only when something was rejected |
| `CollaborationServiceTest` | renewal by the owner refreshes `lockedAt`; another user still fails; `removeStaleLocks` returns only expired locks |
| `StaleLockSchedulerTest` (new) | announces each expired lock with `EXPIRED`; nothing when none expired |
| `CollaborationNotifierTest` (new; the notifier has no dedicated test today) | `reason` in the payload of `ENTITY_UNLOCKED`; payload of `PATCH_REJECTED` |
| `CollaborationControllerTest`, `WebSocketEventListenerTest`, `DdlServiceTest` | pass `USER`, `DISCONNECTED`, `IMPORT` |
| `WebSocketControllerTest` | principal email reaches `applyPatch` |
| `RealTimeChannelIntegrationTest` | delete then stale update: the table stays deleted; expiry announced on the topic; C4 rejection over the real channel |
| `PojoContractTest` | new DTO fields |

## 8. Out of scope (to document in the monograph)

- **A.5, several instances.** The prototype runs as a single instance by design. Locks live in memory, and
  every write replaces the whole document. With the
  native documents of erd-core #22, a multi-instance version could update single elements atomically
  (`$set` on the array element by id, `$pull`), or apply optimistic concurrency on `revision` (update only
  if `revision` matches). This belongs in Future Work, next to the Redis and RabbitMQ items.
- **Positions of unlocked tables.** Two users dragging the same unlocked table still resolve by last write
  (limitation 5 of the monograph).
- **Broadcast of the whole diagram after each patch** (A.7): kept; it belongs in Limitations and Future Work.

## 9. Rollout

1. Implement C1 to C4 on `feat/collaborative-editing-consistency`; run `./mvnw verify` and the PIT goal.
2. Deploy to Render. The current client keeps working: legacy `upsert*`, an extra `reason` it ignores.
3. Ship the client (companion spec) and run the Playwright suite, with the new cases it defines.
4. Remove the legacy `upsert*` path in a later PR.

## 10. Impact on the monograph

- **Metodologia, "Estratégia de Concorrência":** describe created × updated elements, lock renewal, the
  announced expiry and server-side enforcement; state that 2 and 5 minutes are parameters of the prototype
  (review V2.1) and that the design assumes a single instance.
- **Discussão:** answer A.2 to A.5 with the behavior above; A.5, positions and the broadcast in Limitations
  and Future Work.
- **Tests:** new test counts, coverage and mutation results, and any new system test case, in the last phase.

## 11. Acceptance criteria

- [ ] An update to an element deleted meanwhile does not bring it back, through the server or the client.
- [ ] Links whose table no longer exists are dropped.
- [ ] Every lock release reaches the project with a reason, including `EXPIRED`.
- [ ] The owner renewing a lock refreshes `lockedAt`; another user still cannot take it.
- [ ] Edits to tables locked by someone else are rejected, except moves, and the sender is told.
- [ ] Current client keeps working against the new server.
- [ ] `./mvnw verify` passes with 100% coverage; PIT shows no new surviving mutants.
