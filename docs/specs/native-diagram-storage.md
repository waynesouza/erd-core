# Spec: Store diagrams as native MongoDB documents

| | |
|---|---|
| **Status** | Proposed |
| **Date** | 2026-12-01 |
| **Revised** | 2026-12-02: the stored diagrams are discarded instead of migrated (section 5.6) |
| **Projects** | `erd-core` (required changes), `erd-client` (optional type cleanup only) |
| **Origin** | Post-defense review of the monograph: Prof. Paim (P4, P6) and Prof. Valadão (V2.3, A.11) |

## 1. Summary

The diagram collection stores the GoJS model as JSON **text**: `nodeData` and `linkData` are strings that
`DiagramMapper` serializes on every write and parses on every read, and the coordinates inside each node are
strings too. This spec changes the persisted shape to native BSON — arrays of subdocuments and numeric
coordinates — without changing the REST or WebSocket payloads.

Only `erd-core` needs to change for the feature to work. The client already sends and expects arrays and
numeric coordinates (section 6).

## 2. Context

### 2.1 Current state

| Where | What it does today |
|---|---|
| `model/mongo/Diagram.java` | `private String nodeData;` and `private String linkData;` |
| `mapper/DiagramMapper.java` | `convertToSting(...)` writes the lists with `ObjectMapper.writeValueAsString`; `toResponseDto(...)` reads them back with `readValue` |
| `service/WebSocketService.java` | `save`, `applyPatch` and `replaceDiagram` call `convertToSting` on the merged lists before saving; an empty diagram is created as `new Diagram("[]", "[]", projectId)` |
| `dto/LocationDTO.java` | `private String x;` and `private String y;` |
| `ddl/DdlScriptReader.java` | places imported tables with `location.setX(String.valueOf(...))` and `location.setY("50")` |
| `dto/response/DiagramDataResponseDTO.java` | besides `nodeDataArray`/`linkDataArray`, declares `String nodeData` and `String linkData`, which are never filled |

A stored document therefore looks like this:

```json
{
  "_id": "<uuid>",
  "_class": "com.erd.core.model.mongo.Diagram",
  "projectId": "6f0c…",
  "revision": 3,
  "nodeData": "[{\"id\":\"…\",\"key\":\"users\",\"items\":[…],\"location\":{\"x\":\"120.5\",\"y\":\"50\"}}]",
  "linkData": "[{\"id\":\"…\",\"from\":\"orders\",\"to\":\"users\",\"text\":\"N:1\",\"toText\":1,\"fromColumn\":\"user_id\"}]"
}
```

### 2.2 Why it matters

- **Review P6 (Paim)** and **V2.3 (Valadão)**: coordinates typed as strings in the documented schema
  (Quadro 2 of the monograph).
- **Review A.11 (Valadão)**: JSON stored as text cannot be indexed or partially updated (`$set`, `$push`),
  which removes the technical advantage of MongoDB over a `JSONB` column in PostgreSQL.
- **Review P4 (Paim)**: the monograph should justify MongoDB by domain fit — the document model matches the
  JSON produced by GoJS. That argument only holds if the diagram is stored as a document, not as text.
- The monograph states that the GoJS model is stored "without conversions between formats", which is not
  true while the server serializes it to a string.

## 3. Goals and non-goals

**Goals**

1. Persist `nodeData` and `linkData` as arrays of subdocuments.
2. Persist `location.x` and `location.y` as numbers (`double`).
3. Discard the documents already stored, locally and in the deployed MongoDB Atlas database, instead of
   converting them (section 5.6).
4. Keep the REST and WebSocket contracts unchanged, so the client works without a release.

**Non-goals**

- Partial updates with `$set`/`$push` per node. This change makes them possible, but `applyPatch` keeps
  replacing the whole document under the per-project monitor.
- Indexes on nested fields.
- Changes to the GoJS model or to how the client computes patches.

## 4. Target document shape

```json
{
  "_id": "<uuid>",
  "_class": "com.erd.core.model.mongo.Diagram",
  "projectId": "6f0c…",
  "revision": 3,
  "nodeData": [
    {
      "id": "3f1b…",
      "key": "users",
      "items": [
        { "name": "id", "type": "INTEGER", "pk": true, "fk": false, "unique": false,
          "notNull": true, "autoIncrement": true, "defaultValue": null }
      ],
      "location": { "x": 120.5, "y": 50.0 },
      "firstEntityId": null,
      "secondEntityId": null
    }
  ],
  "linkData": [
    { "id": "9a2c…", "from": "orders", "to": "users", "text": "N:1", "toText": 1, "fromColumn": "user_id" }
  ]
}
```

Field names stay the same as in today's JSON; only the types change.

## 5. Changes in `erd-core` (required)

### 5.1 Persistence model

Add embedded classes under `model/mongo/`, separate from the API DTOs, so storage annotations do not leak
into the WebSocket/REST contract:

| New class | Fields |
|---|---|
| `DiagramNode` | `String id`, `String key`, `List<DiagramAttribute> items`, `DiagramLocation location`, `String firstEntityId`, `String secondEntityId` |
| `DiagramAttribute` | `String name`, `String type`, `Boolean pk`, `Boolean fk`, `Boolean unique`, `Boolean notNull`, `Boolean autoIncrement`, `String defaultValue` |
| `DiagramLocation` | `double x`, `double y` |
| `DiagramLink` | `String id`, `String from`, `String to`, `String text`, `Integer toText`, `String fromColumn` |

`Diagram` changes to:

```java
private List<DiagramNode> nodeData = new ArrayList<>();
private List<DiagramLink> linkData = new ArrayList<>();
```

and the constructor `Diagram(String nodeData, String linkData, String projectId)` becomes
`Diagram(String projectId)` (empty lists).

Decisions:

- **Node id stored as `String`.** `NodeDataDTO.id` is a `UUID`, but storing it as text keeps the GoJS shape
  and avoids depending on the driver's UUID binary representation, which `application.yml` does not
  configure. The mapper converts with `UUID.toString()` / `UUID.fromString()`.
- **Embedded `id` kept as `id`.** Spring Data MongoDB treats a property named `id` as an identifier even
  inside an embedded type, and writes and reads it as `_id`. This was confirmed with `MappingMongoConverter`
  (`DiagramDocumentMappingTest`), so `DiagramNode.id` and `DiagramLink.id` are annotated with `@Field("id")`
  and the stored key matches the GoJS model.
- **`location` as `double`.** GoJS positions are fractional (`go.Point`), and `double` round-trips them
  exactly.
- **`toText` stays `Integer`.** It is the label drawn at the `to` end of a link and is always `1` today
  (`DdlScriptReader` and the client both set it to `1`).

### 5.2 Mapping

`DiagramMapper`:

- Replace `convertToSting` and `convertJsonToList` with `toNodes(List<NodeDataDTO>)`,
  `toLinks(List<LinkDataDTO>)`, `toNodeDtos(List<DiagramNode>)` and `toLinkDtos(List<DiagramLink>)`.
  Plain Java mapping is enough; ModelMapper, already a dependency, is an option.
- `toEntity(DiagramDataRequestDTO)` builds the entity from the mapped lists.
- `toResponseDto(Diagram)` maps the lists back; a `null` list (old document or new diagram) becomes empty.
- `DiagramService.getDiagramByProjectId` logs `convertToSting(dataResponseDto)`. Replace it with a log of the
  node and link counts, so the helper can go.

### 5.3 Services

- `WebSocketService.save`, `applyPatch` and `replaceDiagram`: call `diagram.setNodeData(diagramMapper.toNodes(...))`
  and `setLinkData(diagramMapper.toLinks(...))` instead of `convertToSting`, and create missing diagrams with
  `new Diagram(projectId)`.
- `applyPatch` keeps merging DTO lists (`merge(...)` and `withIds(...)` do not change); only the final write
  goes through the new mapper methods.
- `DiagramService.createDiagram`: no change beyond the constructor.

### 5.4 DTOs

- `LocationDTO`: `String x, y` → `Double x, y`. Jackson's default scalar coercion still accepts a numeric
  string (`"120.5"`), so an old client or test fixture keeps working.
- `DiagramDataResponseDTO`: remove the unused `String nodeData` / `String linkData` fields. The client does
  not read them (checked: only `nodeDataArray` and `linkDataArray` are used).

### 5.5 SQL import

`DdlScriptReader`: place imported tables with `location.setX((double) nodes.size() * TABLE_SPACING)` and
`location.setY(50.0)`.

### 5.6 Stored documents

The documents saved before this change are not converted. Instead, the `diagram` collection is emptied once
the new version is live, so the server needs no migration code. Only the diagrams are lost: the projects,
users and teams stay in PostgreSQL.

A project whose diagram document is gone keeps working:

- `GET /api/diagram/{projectId}` answers 404, and the client opens an empty canvas
  (`setupEmptyDiagram` in `diagram.component.ts`).
- The first patch or SQL import creates the document, already in the native format: `applyPatch` and
  `replaceDiagram` fall back to `new Diagram(projectId)`.
- Exporting SQL before that answers 404, as it already does for a project without a diagram.

The collection **must** be emptied. Spring Data does not fail on a legacy document: it puts the JSON text in
the list as a single element, and `DiagramMapper` then fails with a `ClassCastException`. The project opens
empty, every patch to it is discarded with only a log line, and an import into it fails.

```bash
# Drops only the diagram collection of the database named in the URI.
mongosh "$SPRING_DATA_MONGODB_URI" --eval 'db.diagram.drop()'
```

Run it after the new version is live, not before: until Render switches instances, the old version keeps
writing diagrams as text. A diagram saved through the new version between the switch and the drop is lost
too.

### 5.7 Tests

The build enforces **100% line, branch, method and class coverage** (JaCoCo `check`, `pom.xml`), and PIT runs
over `com.erd.core.*`. Every new class needs tests.

Tests that build or assert on the stored strings or on `LocationDTO` and must be updated:

- `DiagramMapperTest`, `DiagramTest`, `DiagramServiceTest`
- `WebSocketServiceTest`, `WebSocketServicePatchTest`
- `DdlScriptReaderTest`, `DdlScriptWriterTest`, `DdlServiceTest`, `DdlServiceCoverageTest`
- `PojoContractTest` (getters and setters of the new classes)
- `RealTimeChannelIntegrationTest` (mocks the diagram repository; check its fixtures)

New tests:

- Mapper round trip DTO → document → DTO, including `null` lists and `null` location.
- `DiagramDocumentMappingTest`: the document `MappingMongoConverter` writes for a `Diagram` (arrays of
  subdocuments, numeric coordinates, `id` rather than `_id`, no `_class` inside the lists) and reads back,
  without a database.
- `LocationDTOTest`: coordinates sent as text are still accepted and are sent back as numbers.

## 6. Changes in `erd-client`

**No change is required.** The client already works with arrays and numbers:

- `model/entity.model.ts` declares `Location { x: number; y: number }`.
- `diagram/diagram-patch.ts` sends positions as `Number(entity.location?.x ?? 0)`.
- `diagram/diagram-renderer.service.ts` reads them with `new go.Point(Number(loc.x), Number(loc.y))`.
- `diagram/diagram.component.ts` only reads `nodeDataArray` and `linkDataArray` from the server.

The `Number(...)` conversions stay useful while a server with string coordinates may still answer; they are
harmless afterwards. The test "should turn the positions the backend sends as strings into numbers"
(`diagram-patch.spec.ts`) keeps passing.

**Optional cleanup:** `model/diagram.model.ts` types `linkDataArray[].toText` as `string`, while
`LinkDataModel` and the server use a number. Typing `linkDataArray` as `LinkDataModel[]` removes the
inconsistency. It does not change behavior and can ship in a separate, small PR.

## 7. Rollout

1. **Merge the open PRs first.** `erd-core` #19 and #20 and `erd-client` #29 and #30 change `DiagramService`,
   `WebSocketService`, the DDL reader and the client diagram models, which this spec also touches.
2. Create `feat/native-diagram-storage` in `erd-core` from the updated `main`.
3. Implement sections 5.1 to 5.7 and run `./mvnw verify` (JaCoCo 100%) and the PIT goal.
4. Validate locally with `docker-compose-local.yml`: create a project with the current `main`, switch to the
   branch and start it, drop the local `diagram` collection (section 5.6), open that project (empty canvas),
   edit and reload it, and run the checks in section 8.
5. *(Optional)* Back up the production collection if a copy of the current diagrams should be kept, for
   example with `mongodump --uri "$SPRING_DATA_MONGODB_URI" --collection diagram`.
6. Deploy `erd-core` on Render. Once the new version is live, drop the `diagram` collection in Atlas
   (section 5.6).
7. Run the checks in section 8 against Atlas and smoke-test the deployed app: open an existing project (empty
   canvas), create and move a table, edit an entity, reload the page, import and export SQL.
8. `erd-client` does not need a deploy. Ship the optional cleanup whenever convenient.

## 8. Verification

```javascript
// No document left in the legacy format
db.diagram.countDocuments({ $or: [{ nodeData: { $type: "string" } }, { linkData: { $type: "string" } }] })  // 0

// Arrays and numeric coordinates
db.diagram.findOne({}, { "nodeData.location": 1, "nodeData.id": 1, "linkData.id": 1 })
db.diagram.countDocuments({ "nodeData.location.x": { $type: "string" } })  // 0
```

## 9. Impact on the monograph

To be done in the monograph repository after the code is merged and deployed:

| Item | Change |
|---|---|
| P4 (Paim), V2.1 (Valadão) | Rewrite the MongoDB justification (subsection "Dados Não Relacionais") around domain fit, without claiming superiority over PostgreSQL. |
| P6 (Paim), V2.3 (Valadão) | Quadro 2 (`nodeData`): `location.x`/`y` as `number`. Add the optional `firstEntityId`/`secondEntityId`. |
| V2.3 (Valadão) | Quadro 1 (`linkData`): add `id`; state that `toText` is the integer label shown at the target end. |
| A.11 (Valadão) | Section 4.2: "em formato serializado" becomes "como listas de subdocumentos". |
| Figure 16 | Capture the collection again (it shows `nodeData` and `linkData` as `string`). |
| Section 4.3 | Check the sentence about storing the GoJS model "sem a necessidade de conversões entre formatos", now accurate. |
| Test tables | Re-run the suites and update the automated tests, back-end coverage and mutation tables, since new classes and tests change the counts. |

## 10. Risks and open points

| Risk | Mitigation |
|---|---|
| Embedded `id` written as `_id` | Confirmed; `@Field("id")` on `DiagramNode` and `DiagramLink` (section 5.1). |
| Diagrams saved before the change are lost | Intended (section 5.6). Projects, users and teams stay in PostgreSQL. Back up first if a copy is wanted (rollout step 5). |
| The collection is not emptied, or is emptied before the new version is live | Its legacy documents make their projects open empty and discard every edit (section 5.6). Drop it after the switch; the first check in section 8 must return 0. |
| Conflicts with open PRs | Start after they are merged (rollout step 1). |
| `DiagramRepository extends MongoRepository<Diagram, String>` while `Diagram.id` is a `UUID` | Existing mismatch, not changed here; worth aligning in a separate change. |

## 11. Acceptance criteria

- [ ] New and updated documents store `nodeData` and `linkData` as arrays and `location.x`/`y` as numbers.
- [ ] The `diagram` collection is emptied locally and in Atlas once the new version is live. A project
      created before that opens with an empty diagram, which is saved in the native format on its first edit.
- [ ] REST and WebSocket payloads are unchanged; the current client works without a new release.
- [ ] `./mvnw verify` passes with 100% coverage, and the PIT run shows no new surviving mutants.
- [ ] The Playwright collaboration suite (`erd-client/e2e`) passes against the new server.
- [ ] Production checks in section 8 return 0 legacy documents.
