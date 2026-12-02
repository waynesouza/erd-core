package com.erd.core.service;

import com.erd.core.dto.ItemDTO;
import com.erd.core.dto.LinkDataDTO;
import com.erd.core.dto.LocationDTO;
import com.erd.core.dto.NodeDataDTO;
import com.erd.core.dto.request.DiagramPatchRequestDTO;
import com.erd.core.dto.response.DiagramDataResponseDTO;
import com.erd.core.mapper.DiagramMapper;
import com.erd.core.model.mongo.Diagram;
import com.erd.core.repository.mongo.DiagramRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link WebSocketService#applyPatch} is mostly mapping between the DTOs and the stored document, so
 * it runs here with the real {@link DiagramMapper} and a repository double that keeps the stored
 * document in memory and hands out a copy on each read - the same read-modify-write cycle MongoDB sees.
 */
@ExtendWith(MockitoExtension.class)
class WebSocketServicePatchTest {

    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final String EDITOR = "ada@erd.com";
    private static final String OTHER_EDITOR = "grace@erd.com";

    @Mock
    private DiagramRepository diagramRepository;

    @Mock
    private SimpMessagingTemplate messagingTemplate;

    @Mock
    private CollaborationNotifier collaborationNotifier;

    private final CollaborationService collaborationService = new CollaborationService();
    private final DiagramMapper diagramMapper = new DiagramMapper();
    private final AtomicReference<Diagram> stored = new AtomicReference<>();
    private WebSocketService webSocketService;

    @BeforeEach
    void setUp() {
        webSocketService = new WebSocketService(diagramRepository, diagramMapper, messagingTemplate,
                collaborationService, collaborationNotifier);
        lenient().when(diagramRepository.findByProjectId(PROJECT_ID.toString()))
                .thenAnswer(invocation -> Optional.ofNullable(stored.get()).map(this::copyOf));
        lenient().when(diagramRepository.save(any(Diagram.class))).thenAnswer(invocation -> {
            Diagram saved = invocation.getArgument(0);
            stored.set(saved);
            return saved;
        });
    }

    // A read from MongoDB builds new objects, so changes to them never reach the stored document.
    private Diagram copyOf(Diagram current) {
        Diagram copy = new Diagram(current.getProjectId());
        copy.setNodeData(diagramMapper.toNodes(diagramMapper.toNodeDtos(current.getNodeData())));
        copy.setLinkData(diagramMapper.toLinks(diagramMapper.toLinkDtos(current.getLinkData())));
        copy.setRevision(current.getRevision());
        return copy;
    }

    private void store(List<NodeDataDTO> nodes, List<LinkDataDTO> links) {
        Diagram diagram = new Diagram(PROJECT_ID.toString());
        diagram.setNodeData(diagramMapper.toNodes(nodes));
        diagram.setLinkData(diagramMapper.toLinks(links));
        stored.set(diagram);
    }

    private void store(List<NodeDataDTO> nodes, long revision) {
        store(nodes, List.of());
        stored.get().setRevision(revision);
    }

    private DiagramDataResponseDTO storedState() {
        return diagramMapper.toResponseDto(stored.get());
    }

    private static NodeDataDTO node(UUID id, String key) {
        NodeDataDTO node = new NodeDataDTO();
        node.setId(id);
        node.setKey(key);
        node.setItems(List.of());
        return node;
    }

    private static LinkDataDTO link(String id, String from, String to) {
        LinkDataDTO link = new LinkDataDTO();
        link.setId(id);
        link.setFrom(from);
        link.setTo(to);
        return link;
    }

    private static DiagramPatchRequestDTO patch() {
        DiagramPatchRequestDTO patch = new DiagramPatchRequestDTO();
        patch.setProjectId(PROJECT_ID);
        return patch;
    }

    private static NodeDataDTO nodeAt(UUID id, String key, double x, double y) {
        LocationDTO location = new LocationDTO();
        location.setX(x);
        location.setY(y);
        NodeDataDTO node = node(id, key);
        node.setLocation(location);
        return node;
    }

    private static ItemDTO column(String name) {
        ItemDTO column = new ItemDTO();
        column.setName(name);
        column.setType("INTEGER");
        return column;
    }

    private void lockedBy(String userEmail, UUID nodeId) {
        collaborationService.lockEntity(nodeId.toString(), PROJECT_ID.toString(), userEmail, userEmail);
    }

    private void verifyRejected(Set<String> nodeIds, Set<String> linkIds) {
        verify(collaborationNotifier).patchRejected(PROJECT_ID.toString(), EDITOR, nodeIds, linkIds);
    }

    private void verifyNothingRejected() {
        verifyNoInteractions(collaborationNotifier);
    }

    private static String describe(LinkDataDTO link) {
        return link.getId() + ": " + link.getFrom() + " -> " + link.getTo();
    }

    private List<String> storedLinks() {
        return storedState().getLinkDataArray().stream().map(WebSocketServicePatchTest::describe).toList();
    }

    private static List<String> keys(DiagramDataResponseDTO state) {
        return state.getNodeDataArray().stream().map(NodeDataDTO::getKey).toList();
    }

    @Test
    void testApplyPatch_replacesAppendsAndRemovesNodesById() {
        // Given
        UUID users = UUID.randomUUID();
        UUID orders = UUID.randomUUID();
        store(List.of(node(users, "users"), node(orders, "orders")), List.of());
        DiagramPatchRequestDTO patch = patch();
        patch.setUpsertNodes(List.of(node(users, "customers"), node(UUID.randomUUID(), "products")));
        patch.setRemovedNodeIds(List.of(orders.toString()));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals(List.of("customers", "products"), keys(storedState()));
        ArgumentCaptor<DiagramDataResponseDTO> broadcast = ArgumentCaptor.forClass(DiagramDataResponseDTO.class);
        verify(messagingTemplate).convertAndSend(eq("/topic/diagram/" + PROJECT_ID), broadcast.capture());
        assertEquals(List.of("customers", "products"), keys(broadcast.getValue()));
    }

    @Test
    void testApplyPatch_keepsTheChangesOfAnotherClientToOtherElements() {
        // Given - client A already renamed "users"; client B, unaware of it, edits "orders"
        UUID users = UUID.randomUUID();
        UUID orders = UUID.randomUUID();
        store(List.of(node(users, "users_renamed_by_a"), node(orders, "orders")), List.of());
        DiagramPatchRequestDTO fromB = patch();
        fromB.setUpsertNodes(List.of(node(orders, "orders_edited_by_b")));

        // When
        webSocketService.applyPatch(fromB, EDITOR);

        // Then - sending B's whole diagram would have reverted A's rename
        assertEquals(List.of("users_renamed_by_a", "orders_edited_by_b"), keys(storedState()));
    }

    @Test
    void testApplyPatch_createsTheDiagramOnTheFirstPatch() {
        // Given
        DiagramPatchRequestDTO patch = patch();
        patch.setUpsertNodes(List.of(node(UUID.randomUUID(), "users")));
        patch.setUpsertLinks(List.of(link("link-1", "users", "users")));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals(PROJECT_ID.toString(), stored.get().getProjectId());
        assertEquals(List.of("users"), keys(storedState()));
        assertEquals("link-1", storedState().getLinkDataArray().getFirst().getId());
    }

    @Test
    void testApplyPatch_givesLegacyLinksAnIdAndLetsThemBeRemoved() {
        // Given - a link saved before links carried an id
        store(List.of(node(UUID.randomUUID(), "orders"), node(UUID.randomUUID(), "users")),
                List.of(link(null, "orders", "users")));

        // When
        webSocketService.applyPatch(patch(), EDITOR);

        // Then
        LinkDataDTO legacy = storedState().getLinkDataArray().getFirst();
        assertNotNull(legacy.getId());

        // When - a client removes it by the id it received
        DiagramPatchRequestDTO removal = patch();
        removal.setRemovedLinkIds(List.of(legacy.getId()));
        webSocketService.applyPatch(removal, EDITOR);

        // Then
        assertEquals(List.of(), storedState().getLinkDataArray());
    }

    @Test
    void testApplyPatch_keepsNodesWithoutAnIdAndIgnoresUpsertsWithoutOne() {
        // Given
        store(List.of(node(null, "legacy_table")), List.of());
        DiagramPatchRequestDTO patch = patch();
        patch.setUpsertNodes(List.of(node(null, "unaddressable")));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals(List.of("legacy_table"), keys(storedState()));
    }

    @Test
    void testApplyPatch_toleratesMissingLists() {
        // Given - a client that only sends removals leaves the other lists out of the JSON
        UUID users = UUID.randomUUID();
        store(List.of(node(users, "users")), List.of(link("link-1", "users", "users")));
        DiagramPatchRequestDTO patch = patch();
        patch.setCreatedNodes(null);
        patch.setUpdatedNodes(null);
        patch.setUpsertNodes(null);
        patch.setRemovedNodeIds(null);
        patch.setCreatedLinks(null);
        patch.setUpdatedLinks(null);
        patch.setUpsertLinks(null);
        patch.setRemovedLinkIds(null);

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals(List.of("users"), keys(storedState()));
        assertEquals(1, storedState().getLinkDataArray().size());
    }

    @Test
    void testApplyPatch_doesNotBroadcastWhenPersistenceFails() {
        // Given
        when(diagramRepository.findByProjectId(anyString())).thenThrow(new IllegalStateException("mongo down"));

        // When - must not propagate to the broker
        webSocketService.applyPatch(patch(), EDITOR);

        // Then
        verify(messagingTemplate, never()).convertAndSend(anyString(), any(Object.class));
    }

    @Test
    void testApplyPatch_keepsEveryConcurrentPatchToTheSameProject() throws Exception {
        // Given - the repository pauses between read and write, widening the window in which an
        // unsynchronised read-modify-write would lose the other clients' tables
        store(List.of(), List.of());
        when(diagramRepository.findByProjectId(PROJECT_ID.toString())).thenAnswer(invocation -> {
            Diagram current = stored.get();
            Thread.sleep(5);
            return Optional.of(copyOf(current));
        });
        int clients = 8;
        ExecutorService pool = Executors.newFixedThreadPool(clients);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> sent = new ArrayList<>();
        try {
            for (int c = 0; c < clients; c++) {
                DiagramPatchRequestDTO patch = patch();
                patch.setUpsertNodes(List.of(node(UUID.randomUUID(), "table_" + c)));
                sent.add(pool.submit(() -> {
                    start.await();
                    webSocketService.applyPatch(patch, EDITOR);
                    return null;
                }));
            }

            // When
            start.countDown();
            for (Future<?> future : sent) {
                future.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        // Then
        assertEquals(clients, storedState().getNodeDataArray().size());
    }


    // ------------------------------------------------------------------
    // Revisions: a replaced diagram must not take back patches computed against its old content
    // ------------------------------------------------------------------

    @Test
    void testApplyPatch_discardsAPatchComputedAgainstAnEarlierRevision() {
        // Given - the diagram was replaced (revision 2) after the client computed its patch on revision 1
        UUID imported = UUID.randomUUID();
        store(List.of(node(imported, "imported")), 2);
        DiagramPatchRequestDTO stale = patch();
        stale.setBaseRevision(1L);
        stale.setUpsertNodes(List.of(node(UUID.randomUUID(), "table_from_before_the_import")));

        // When
        webSocketService.applyPatch(stale, EDITOR);

        // Then - nothing is saved, and the client is sent the current state so it drops the patch too
        verify(diagramRepository, never()).save(any(Diagram.class));
        assertEquals(List.of("imported"), keys(storedState()));
        ArgumentCaptor<DiagramDataResponseDTO> broadcast = ArgumentCaptor.forClass(DiagramDataResponseDTO.class);
        verify(messagingTemplate).convertAndSend(eq("/topic/diagram/" + PROJECT_ID), broadcast.capture());
        assertEquals(List.of("imported"), keys(broadcast.getValue()));
        assertEquals(2L, broadcast.getValue().getRevision());
    }

    @Test
    void testApplyPatch_appliesAPatchComputedAgainstTheCurrentRevision() {
        // Given
        store(List.of(node(UUID.randomUUID(), "imported")), 2);
        DiagramPatchRequestDTO current = patch();
        current.setBaseRevision(2L);
        current.setUpsertNodes(List.of(node(UUID.randomUUID(), "added_after_the_import")));

        // When
        webSocketService.applyPatch(current, EDITOR);

        // Then - a patch does not change the revision; only a replacement does
        assertEquals(List.of("imported", "added_after_the_import"), keys(storedState()));
        assertEquals(2L, stored.get().getRevision());
    }

    @Test
    void testReplaceDiagram_replacesTheContentIncrementsTheRevisionAndBroadcastsIt() {
        // Given
        store(List.of(node(UUID.randomUUID(), "old_table")), 3);
        LinkDataDTO imported = link("link-1", "orders", "users");

        // When
        DiagramDataResponseDTO result = webSocketService.replaceDiagram(PROJECT_ID.toString(),
                List.of(node(UUID.randomUUID(), "users"), node(UUID.randomUUID(), "orders")), List.of(imported));

        // Then
        assertEquals(List.of("users", "orders"), keys(storedState()));
        assertEquals("link-1", storedState().getLinkDataArray().getFirst().getId());
        assertEquals(4L, stored.get().getRevision());
        assertEquals(4L, result.getRevision());
        verify(messagingTemplate).convertAndSend("/topic/diagram/" + PROJECT_ID, result);
    }

    @Test
    void testReplaceDiagram_createsTheDiagramWhenTheProjectHasNone() {
        // When
        webSocketService.replaceDiagram(PROJECT_ID.toString(), List.of(node(UUID.randomUUID(), "users")), List.of());

        // Then
        assertEquals(PROJECT_ID.toString(), stored.get().getProjectId());
        assertEquals(List.of("users"), keys(storedState()));
        assertEquals(1L, stored.get().getRevision());
    }

    // ------------------------------------------------------------------
    // Created and updated elements
    // ------------------------------------------------------------------

    @Test
    void testApplyPatch_doesNotBringBackATableDeletedMeanwhile() {
        // Given - the sender moved "orders" before knowing that it was deleted
        UUID users = UUID.randomUUID();
        store(List.of(node(users, "users")), List.of());
        DiagramPatchRequestDTO patch = patch();
        patch.setUpdatedNodes(List.of(nodeAt(UUID.randomUUID(), "orders", 10, 20), node(users, "customers")));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals(List.of("customers"), keys(storedState()));
        verifyNothingRejected();
    }

    @Test
    void testApplyPatch_doesNotBringBackALinkDeletedMeanwhile() {
        // Given - "orders" is locked, but there is no link left to reject a change to
        UUID orders = UUID.randomUUID();
        store(List.of(node(orders, "orders"), node(UUID.randomUUID(), "users")), List.of());
        lockedBy(OTHER_EDITOR, orders);
        DiagramPatchRequestDTO patch = patch();
        patch.setUpdatedLinks(List.of(link("link-1", "orders", "users")));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals(List.of(), storedLinks());
        verifyNothingRejected();
    }

    @Test
    void testApplyPatch_appendsCreatedTablesAndLinks() {
        // Given
        store(List.of(node(UUID.randomUUID(), "users")), List.of());
        DiagramPatchRequestDTO patch = patch();
        patch.setCreatedNodes(List.of(node(UUID.randomUUID(), "orders"), node(null, "unaddressable")));
        patch.setCreatedLinks(List.of(link("link-1", "orders", "users")));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals(List.of("users", "orders"), keys(storedState()));
        assertEquals(List.of("link-1: orders -> users"), storedLinks());
    }

    @Test
    void testApplyPatch_treatsARepeatedCreationAsAnUpdate() {
        // Given
        UUID users = UUID.randomUUID();
        store(List.of(node(users, "users"), node(UUID.randomUUID(), "orders")),
                List.of(link("link-1", "orders", "users")));
        DiagramPatchRequestDTO patch = patch();
        patch.setCreatedNodes(List.of(nodeAt(users, "users", 10, 20)));
        patch.setCreatedLinks(List.of(link("link-1", "users", "orders")));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals(List.of("users", "orders"), keys(storedState()));
        assertEquals(10.0, storedState().getNodeDataArray().getFirst().getLocation().getX());
        assertEquals(List.of("link-1: users -> orders"), storedLinks());
    }

    @Test
    void testApplyPatch_updatesAnExistingLink() {
        // Given
        store(List.of(node(UUID.randomUUID(), "users"), node(UUID.randomUUID(), "orders")),
                List.of(link("link-1", "orders", "users")));
        LinkDataDTO changed = link("link-1", "orders", "users");
        changed.setText("1:1");
        DiagramPatchRequestDTO patch = patch();
        patch.setUpdatedLinks(List.of(changed));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals("1:1", storedState().getLinkDataArray().getFirst().getText());
    }

    @Test
    void testApplyPatch_keepsAddingTheLegacyUpsertsItDoesNotKnow() {
        // Given - a client that does not tell created elements from updated ones, and a locked table
        UUID orders = UUID.randomUUID();
        store(List.of(node(orders, "orders")), List.of());
        lockedBy(OTHER_EDITOR, orders);
        DiagramPatchRequestDTO patch = patch();
        patch.setUpsertNodes(List.of(node(orders, "purchases"), node(UUID.randomUUID(), "users")));
        patch.setUpsertLinks(List.of(link("link-1", "purchases", "users")));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals(List.of("purchases", "users"), keys(storedState()));
        assertEquals(List.of("link-1: purchases -> users"), storedLinks());
        verifyNothingRejected();
    }

    @Test
    void testApplyPatch_dropsTheLinksLeftWithoutOneOfTheirTables() {
        // Given
        UUID users = UUID.randomUUID();
        store(List.of(node(users, "users"), node(UUID.randomUUID(), "orders"), node(UUID.randomUUID(), "items")),
                List.of(link("from-removed", "users", "orders"), link("to-removed", "orders", "users"),
                        link("kept", "items", "orders")));
        DiagramPatchRequestDTO patch = patch();
        patch.setRemovedNodeIds(List.of(users.toString()));
        patch.setCreatedLinks(List.of(link("created", "items", "users")));
        patch.setUpsertLinks(List.of(link("upserted", "users", "items")));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals(List.of("kept: items -> orders"), storedLinks());
    }

    @Test
    void testApplyPatch_keepsTheLinksOfARenamedTable() {
        // Given - the sender does not know about the links, so its patch does not rename their ends
        UUID users = UUID.randomUUID();
        store(List.of(node(users, "users"), node(UUID.randomUUID(), "orders")),
                List.of(link("to-users", "orders", "users"), link("from-users", "users", "orders")));
        DiagramPatchRequestDTO patch = patch();
        patch.setUpdatedNodes(List.of(node(users, "customers")));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals(List.of("to-users: orders -> customers", "from-users: customers -> orders"), storedLinks());
    }

    @Test
    void testApplyPatch_leavesTheLinksOfANameAnotherTableStillHas() {
        // Given
        UUID second = UUID.randomUUID();
        store(List.of(node(UUID.randomUUID(), "users"), node(second, "users"), node(UUID.randomUUID(), "orders")),
                List.of(link("link-1", "orders", "users")));
        DiagramPatchRequestDTO patch = patch();
        patch.setUpdatedNodes(List.of(node(second, "customers")));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals(List.of("link-1: orders -> users"), storedLinks());
    }

    @Test
    void testApplyPatch_keepsTheLinkWhenBothOfItsTablesAreRenamedAtOnce() {
        // Given - "users" was already renamed, while the sender, unaware of it, renames "orders"
        UUID orders = UUID.randomUUID();
        store(List.of(node(UUID.randomUUID(), "customers"), node(orders, "orders")),
                List.of(link("link-1", "orders", "customers")));
        DiagramPatchRequestDTO patch = patch();
        patch.setUpdatedNodes(List.of(node(orders, "purchases")));
        patch.setUpdatedLinks(List.of(link("link-1", "purchases", "users")));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals(List.of("link-1: purchases -> customers"), storedLinks());
    }

    @Test
    void testApplyPatch_keepsTheLinkWhenARepeatedCreationNamesAMissingTable() {
        // Given
        store(List.of(node(UUID.randomUUID(), "customers"), node(UUID.randomUUID(), "orders")),
                List.of(link("link-1", "orders", "customers")));
        DiagramPatchRequestDTO patch = patch();
        patch.setCreatedLinks(List.of(link("link-1", "orders", "users")));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals(List.of("link-1: orders -> customers"), storedLinks());
    }

    // ------------------------------------------------------------------
    // Lock ownership
    // ------------------------------------------------------------------

    @Test
    void testApplyPatch_rejectsTheRemovalOfATableLockedByAnotherUser() {
        // Given
        UUID users = UUID.randomUUID();
        UUID orders = UUID.randomUUID();
        store(List.of(node(users, "users"), node(orders, "orders")), List.of());
        lockedBy(OTHER_EDITOR, users);
        DiagramPatchRequestDTO patch = patch();
        patch.setRemovedNodeIds(List.of(users.toString(), orders.toString()));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then - what was accepted is applied and broadcast, and the sender is told about the rest
        assertEquals(List.of("users"), keys(storedState()));
        verify(messagingTemplate).convertAndSend(eq("/topic/diagram/" + PROJECT_ID), any(Object.class));
        verifyRejected(Set.of(users.toString()), Set.of());
    }

    @Test
    void testApplyPatch_acceptsEveryChangeToATableItsSenderLocked() {
        // Given
        UUID users = UUID.randomUUID();
        UUID orders = UUID.randomUUID();
        store(List.of(node(users, "users"), node(orders, "orders"), node(UUID.randomUUID(), "items")),
                List.of(link("removed", "users", "items")));
        lockedBy(EDITOR, users);
        lockedBy(EDITOR, orders);
        DiagramPatchRequestDTO patch = patch();
        patch.setUpdatedNodes(List.of(node(users, "customers")));
        patch.setRemovedNodeIds(List.of(orders.toString()));
        patch.setCreatedLinks(List.of(link("created", "customers", "items")));
        patch.setRemovedLinkIds(List.of("removed"));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals(List.of("customers", "items"), keys(storedState()));
        assertEquals(List.of("created: customers -> items"), storedLinks());
        verifyNothingRejected();
    }

    @Test
    void testApplyPatch_acceptsTheMoveOfATableLockedByAnotherUser() {
        // Given - the same table, whether its empty column list is sent or not
        UUID users = UUID.randomUUID();
        store(List.of(nodeAt(users, "users", 1, 2)), List.of());
        lockedBy(OTHER_EDITOR, users);
        NodeDataDTO moved = nodeAt(users, "users", 10, 20);
        moved.setItems(null);
        DiagramPatchRequestDTO patch = patch();
        patch.setUpdatedNodes(List.of(moved));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        NodeDataDTO stored = storedState().getNodeDataArray().getFirst();
        assertEquals(10.0, stored.getLocation().getX());
        assertEquals(20.0, stored.getLocation().getY());
        assertEquals(List.of(), stored.getItems());
        verifyNothingRejected();
    }

    static Stream<Consumer<NodeDataDTO>> structuralChanges() {
        return Stream.of(
                node -> node.setKey("customers"),
                node -> node.setFirstEntityId("changed"),
                node -> node.setSecondEntityId("changed"),
                node -> node.setItems(List.of()),
                node -> node.getItems().getFirst().setName("changed"),
                node -> node.getItems().getFirst().setType("VARCHAR"),
                node -> node.getItems().getFirst().setPk(true),
                node -> node.getItems().getFirst().setFk(true),
                node -> node.getItems().getFirst().setUnique(true),
                node -> node.getItems().getFirst().setNotNull(true),
                node -> node.getItems().getFirst().setAutoIncrement(true),
                node -> node.getItems().getFirst().setDefaultValue("changed"));
    }

    @ParameterizedTest
    @MethodSource("structuralChanges")
    void testApplyPatch_appliesOnlyTheMoveOfATableLockedByAnotherUser(Consumer<NodeDataDTO> change) {
        // Given
        UUID users = UUID.randomUUID();
        NodeDataDTO original = nodeAt(users, "users", 1, 2);
        original.setItems(List.of(column("id")));
        original.setFirstEntityId("first");
        original.setSecondEntityId("second");
        store(List.of(original), List.of());
        lockedBy(OTHER_EDITOR, users);
        NodeDataDTO changed = nodeAt(users, "users", 10, 20);
        changed.setItems(List.of(column("id")));
        changed.setFirstEntityId("first");
        changed.setSecondEntityId("second");
        change.accept(changed);
        DiagramPatchRequestDTO patch = patch();
        patch.setUpdatedNodes(List.of(changed));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        NodeDataDTO stored = storedState().getNodeDataArray().getFirst();
        assertEquals(users, stored.getId());
        assertEquals("users", stored.getKey());
        assertEquals("first", stored.getFirstEntityId());
        assertEquals("second", stored.getSecondEntityId());
        assertEquals(1, stored.getItems().size());
        ItemDTO item = stored.getItems().getFirst();
        assertEquals("id", item.getName());
        assertEquals("INTEGER", item.getType());
        assertNull(item.getPk());
        assertNull(item.getFk());
        assertNull(item.getUnique());
        assertNull(item.getNotNull());
        assertNull(item.getAutoIncrement());
        assertNull(item.getDefaultValue());
        assertEquals(10.0, stored.getLocation().getX());
        assertEquals(20.0, stored.getLocation().getY());
        verifyRejected(Set.of(users.toString()), Set.of());
    }

    @Test
    void testApplyPatch_checksARepeatedCreationAsTheUpdateItIs() {
        // Given
        UUID users = UUID.randomUUID();
        store(List.of(node(users, "users")), List.of());
        lockedBy(OTHER_EDITOR, users);
        DiagramPatchRequestDTO patch = patch();
        patch.setCreatedNodes(List.of(node(users, "customers")));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals(List.of("users"), keys(storedState()));
        verifyRejected(Set.of(users.toString()), Set.of());
    }

    @Test
    void testApplyPatch_rejectsLinkChangesWhoseFromTableIsLockedByAnotherUser() {
        // Given - "orders" holds the foreign key column of every one of these links but "from-users"
        UUID orders = UUID.randomUUID();
        store(List.of(node(orders, "orders"), node(UUID.randomUUID(), "users")),
                List.of(link("removed", "orders", "users"), link("reversed", "orders", "users"),
                        link("taken-over", "users", "orders"), link("from-users", "users", "orders")));
        lockedBy(OTHER_EDITOR, orders);
        DiagramPatchRequestDTO patch = patch();
        patch.setCreatedLinks(List.of(link("created", "orders", "users"), link("accepted", "users", "orders")));
        patch.setUpdatedLinks(List.of(link("reversed", "users", "orders"), link("taken-over", "orders", "users")));
        patch.setRemovedLinkIds(List.of("removed", "from-users", "unknown"));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals(List.of("removed: orders -> users", "reversed: orders -> users",
                "taken-over: users -> orders", "accepted: users -> orders"), storedLinks());
        verifyRejected(Set.of(), Set.of("created", "reversed", "taken-over", "removed"));
    }

    static Stream<Consumer<LinkDataDTO>> linkChanges() {
        return Stream.of(
                link -> link.setFrom("users"),
                link -> link.setTo("orders"),
                link -> link.setText("1:1"),
                link -> link.setToText(2),
                link -> link.setFromColumn("changed"));
    }

    @ParameterizedTest
    @MethodSource("linkChanges")
    void testApplyPatch_rejectsAnyChangeToALinkOfALockedTable(Consumer<LinkDataDTO> change) {
        // Given
        UUID orders = UUID.randomUUID();
        store(List.of(node(orders, "orders"), node(UUID.randomUUID(), "users")),
                List.of(link("link-1", "orders", "users")));
        lockedBy(OTHER_EDITOR, orders);
        LinkDataDTO changed = link("link-1", "orders", "users");
        change.accept(changed);
        DiagramPatchRequestDTO patch = patch();
        patch.setUpdatedLinks(List.of(changed));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        LinkDataDTO stored = storedState().getLinkDataArray().getFirst();
        assertEquals("link-1: orders -> users", describe(stored));
        assertNull(stored.getText());
        assertNull(stored.getToText());
        assertNull(stored.getFromColumn());
        verifyRejected(Set.of(), Set.of("link-1"));
    }

    @Test
    void testApplyPatch_doesNotRejectALinkSentAgainWithoutChanges() {
        // Given - the relationship was created before another user locked its table
        UUID orders = UUID.randomUUID();
        store(List.of(node(orders, "orders"), node(UUID.randomUUID(), "users")),
                List.of(link("link-1", "orders", "users")));
        lockedBy(OTHER_EDITOR, orders);
        DiagramPatchRequestDTO patch = patch();
        patch.setCreatedLinks(List.of(link("link-1", "orders", "users")));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals(List.of("link-1: orders -> users"), storedLinks());
        verifyNothingRejected();
    }

    @Test
    void testApplyPatch_keepsTheLinksOfALockedTableWhenTheOtherTableIsRenamed() {
        // Given - the rename also changes the name the link of the locked "orders" refers to
        UUID users = UUID.randomUUID();
        UUID orders = UUID.randomUUID();
        store(List.of(node(users, "users"), node(orders, "orders")), List.of(link("link-1", "orders", "users")));
        lockedBy(OTHER_EDITOR, orders);
        DiagramPatchRequestDTO patch = patch();
        patch.setUpdatedNodes(List.of(node(users, "customers")));
        patch.setUpdatedLinks(List.of(link("link-1", "orders", "customers")));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals(List.of("link-1: orders -> customers"), storedLinks());
        verifyNothingRejected();
    }

    @Test
    void testApplyPatch_rejectsTheLinkChangesThatFollowARejectedRename() {
        // Given
        UUID users = UUID.randomUUID();
        store(List.of(node(users, "users"), node(UUID.randomUUID(), "orders")),
                List.of(link("to-users", "orders", "users"), link("from-users", "users", "orders")));
        lockedBy(OTHER_EDITOR, users);
        DiagramPatchRequestDTO patch = patch();
        patch.setUpdatedNodes(List.of(node(users, "customers")));
        patch.setUpdatedLinks(List.of(link("to-users", "orders", "customers"), link("from-users", "customers", "orders")));
        patch.setCreatedLinks(List.of(link("new-from", "customers", "orders")));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals(List.of("users", "orders"), keys(storedState()));
        assertEquals(List.of("to-users: orders -> users", "from-users: users -> orders"), storedLinks());
        verifyRejected(Set.of(users.toString()), Set.of("to-users", "from-users", "new-from"));
    }

    @Test
    void testApplyPatch_acceptsLinksToALockedTableWhoseStructuralChangeWasRejected() {
        // Given - the rejected change keeps the name of the table, so links may still refer to it
        UUID users = UUID.randomUUID();
        store(List.of(node(users, "users"), node(UUID.randomUUID(), "orders")), List.of());
        lockedBy(OTHER_EDITOR, users);
        NodeDataDTO changed = node(users, "users");
        changed.setItems(List.of(column("id")));
        DiagramPatchRequestDTO patch = patch();
        patch.setUpdatedNodes(List.of(changed));
        patch.setCreatedLinks(List.of(link("link-1", "orders", "users")));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals(List.of("link-1: orders -> users"), storedLinks());
        verifyRejected(Set.of(users.toString()), Set.of());
    }

    @Test
    void testApplyPatch_toleratesATableWithoutAnIdWhileOthersAreLocked() {
        // Given
        UUID users = UUID.randomUUID();
        store(List.of(node(null, "legacy_table"), node(users, "users")), List.of());
        lockedBy(OTHER_EDITOR, users);
        DiagramPatchRequestDTO patch = patch();
        patch.setUpdatedNodes(List.of(node(null, "unaddressable")));

        // When
        webSocketService.applyPatch(patch, EDITOR);

        // Then
        assertEquals(List.of("legacy_table", "users"), keys(storedState()));
        verifyNothingRejected();
    }

}
