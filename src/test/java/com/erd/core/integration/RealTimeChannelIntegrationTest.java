package com.erd.core.integration;

import com.erd.core.dto.response.DiagramDataResponseDTO;
import com.erd.core.enumeration.RoleEnum;
import com.erd.core.enumeration.RoleProjectEnum;
import com.erd.core.model.Project;
import com.erd.core.model.Team;
import com.erd.core.model.User;
import com.erd.core.model.mongo.Diagram;
import com.erd.core.repository.ProjectRepository;
import com.erd.core.repository.TeamRepository;
import com.erd.core.repository.UserRepository;
import com.erd.core.repository.mongo.DiagramRepository;
import com.erd.core.service.CollaborationService;
import com.erd.core.service.JwtService;
import com.erd.core.service.StaleLockScheduler;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import org.springframework.web.socket.sockjs.client.SockJsClient;
import org.springframework.web.socket.sockjs.client.WebSocketTransport;

import java.lang.reflect.Type;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Drives the real-time channel end to end: a real STOMP client connects over SockJS to the embedded
 * server, the JWT travels in the handshake cookie, and the project roles come from the JPA
 * repositories (H2) through the real {@code ProjectSecurityService}.
 * <p>
 * The unit tests replace the permission service and the broker, which is why they missed two
 * defects this class covers: the permission check failing outside an HTTP request (lazy
 * {@code Project.teams} without a session) and every update being broadcast to
 * {@code /topic/diagram/null}. Only the MongoDB repository is replaced, because CI has no MongoDB.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RealTimeChannelIntegrationTest {

    private static final long SILENCE_MS = 1500;

    @LocalServerPort
    private int port;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ProjectRepository projectRepository;

    @Autowired
    private TeamRepository teamRepository;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private CollaborationService collaborationService;

    @Autowired
    private StaleLockScheduler staleLockScheduler;

    @MockitoBean
    private DiagramRepository diagramRepository;

    private final List<StompSession> sessions = new ArrayList<>();
    private WebSocketStompClient stompClient;
    private Project project;
    private User owner;
    private User editor;
    private User viewer;
    private User outsider;

    @BeforeEach
    void setUp() {
        String run = UUID.randomUUID().toString();
        owner = userRepository.save(new User("Ada", "Owner", "owner-" + run + "@erd.com", "x", RoleEnum.USER));
        editor = userRepository.save(new User("Grace", "Editor", "editor-" + run + "@erd.com", "x", RoleEnum.USER));
        viewer = userRepository.save(new User("Alan", "Viewer", "viewer-" + run + "@erd.com", "x", RoleEnum.USER));
        outsider = userRepository.save(new User("Eve", "Outsider", "outsider-" + run + "@erd.com", "x", RoleEnum.USER));

        project = projectRepository.save(new Project("Sales ERD", "integration"));
        teamRepository.save(new Team(owner, project, RoleProjectEnum.OWNER));
        teamRepository.save(new Team(editor, project, RoleProjectEnum.EDITOR));
        teamRepository.save(new Team(viewer, project, RoleProjectEnum.VIEWER));

        when(diagramRepository.findByProjectId(anyString())).thenReturn(Optional.empty());
        when(diagramRepository.save(any(Diagram.class))).thenAnswer(invocation -> invocation.getArgument(0));

        stompClient = new WebSocketStompClient(
                new SockJsClient(List.of(new WebSocketTransport(new StandardWebSocketClient()))));
        stompClient.setMessageConverter(new MappingJackson2MessageConverter());
    }

    @AfterEach
    void tearDown() {
        sessions.forEach(session -> {
            if (session.isConnected()) {
                session.disconnect();
            }
        });
        stompClient.stop();
    }

    private StompSession connect(User user) throws Exception {
        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        if (user != null) {
            String cookie = jwtService.generateTokenCookie(user).toString().split(";")[0];
            headers.add("Cookie", cookie);
        }
        StompSession session = stompClient
                .connectAsync("http://localhost:" + port + "/api/ws", headers, new StompSessionHandlerAdapter() { })
                .get(5, TimeUnit.SECONDS);
        sessions.add(session);
        return session;
    }

    private BlockingQueue<DiagramDataResponseDTO> subscribeToDiagram(StompSession session) throws Exception {
        BlockingQueue<DiagramDataResponseDTO> received = new LinkedBlockingQueue<>();
        session.subscribe("/topic/diagram/" + project.getId(), new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return DiagramDataResponseDTO.class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                received.add((DiagramDataResponseDTO) payload);
            }
        });
        // A SUBSCRIBE is fire-and-forget; give the server time to register it before publishing.
        Thread.sleep(300);
        return received;
    }

    private BlockingQueue<Map<?, ?>> subscribeToCollaboration(StompSession session) throws Exception {
        BlockingQueue<Map<?, ?>> received = new LinkedBlockingQueue<>();
        session.subscribe("/topic/collaboration/" + project.getId(), new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return Map.class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                received.add((Map<?, ?>) payload);
            }
        });
        Thread.sleep(300);
        return received;
    }

    // Keeps the stored document, as MongoDB would.
    private AtomicReference<Diagram> keepTheStoredDiagram() {
        AtomicReference<Diagram> stored = new AtomicReference<>();
        when(diagramRepository.findByProjectId(project.getId().toString()))
                .thenAnswer(invocation -> Optional.ofNullable(stored.get()));
        when(diagramRepository.save(any(Diagram.class))).thenAnswer(invocation -> {
            stored.set(invocation.getArgument(0));
            return invocation.getArgument(0);
        });
        return stored;
    }

    private Map<String, Object> patch(String operation, Object elements) {
        return Map.of("projectId", project.getId().toString(), operation, elements);
    }

    private static Map<String, Object> table(UUID id, String name, int x) {
        return Map.of("id", id.toString(), "key", name, "items", List.of(), "location", Map.of("x", x, "y", 20));
    }

    private static List<String> keys(DiagramDataResponseDTO state) {
        assertNotNull(state, "The patch should be broadcast");
        return state.getNodeDataArray().stream().map(node -> node.getKey()).toList();
    }

    // The coordinates go as text, as clients that predate numeric locations sent them.
    private Map<String, Object> diagramWithTable(String tableName) {
        return Map.of(
                "projectId", project.getId().toString(),
                "nodeDataArray", List.of(Map.of(
                        "id", UUID.randomUUID().toString(),
                        "key", tableName,
                        "items", List.of(),
                        "location", Map.of("x", "10.5", "y", "20"))),
                "linkDataArray", List.of());
    }

    @Test
    void testAnEditorsUpdateReachesTheOtherMembersOfTheProject() throws Exception {
        // Given
        BlockingQueue<DiagramDataResponseDTO> ownerInbox = subscribeToDiagram(connect(owner));
        StompSession editorSession = connect(editor);

        // When
        editorSession.send("/app/send", diagramWithTable("customers"));

        // Then
        DiagramDataResponseDTO update = ownerInbox.poll(5, TimeUnit.SECONDS);
        assertNotNull(update, "The owner should receive the editor's update");
        assertEquals(project.getId().toString(), update.getProjectId());
        assertEquals("customers", update.getNodeDataArray().getFirst().getKey());
        assertEquals(10.5, update.getNodeDataArray().getFirst().getLocation().getX());
        assertEquals(20.0, update.getNodeDataArray().getFirst().getLocation().getY());
    }

    @Test
    void testAViewersUpdateIsNeitherSavedNorBroadcast() throws Exception {
        // Given
        BlockingQueue<DiagramDataResponseDTO> ownerInbox = subscribeToDiagram(connect(owner));
        StompSession viewerSession = connect(viewer);

        // When
        viewerSession.send("/app/send", diagramWithTable("written_by_viewer"));

        // Then
        assertNull(ownerInbox.poll(SILENCE_MS, TimeUnit.MILLISECONDS));
        verify(diagramRepository, never()).save(any(Diagram.class));
    }

    @Test
    void testConcurrentPatchesToDifferentTablesAreBothKept() throws Exception {
        // Given
        keepTheStoredDiagram();
        BlockingQueue<DiagramDataResponseDTO> ownerInbox = subscribeToDiagram(connect(owner));
        StompSession firstEditor = connect(editor);
        StompSession secondEditor = connect(owner);

        // When - both send at once, each knowing only its own table
        firstEditor.send("/app/patch", patchWithTable("customers"));
        secondEditor.send("/app/patch", patchWithTable("invoices"));

        // Then - the last broadcast carries both tables
        DiagramDataResponseDTO last = null;
        for (int i = 0; i < 2; i++) {
            DiagramDataResponseDTO update = ownerInbox.poll(5, TimeUnit.SECONDS);
            assertNotNull(update, "Each patch should be broadcast");
            last = update;
        }
        assertEquals(List.of("customers", "invoices"),
                last.getNodeDataArray().stream().map(node -> node.getKey()).sorted().toList());
    }

    private Map<String, Object> patchWithTable(String tableName) {
        return Map.of(
                "projectId", project.getId().toString(),
                "upsertNodes", List.of(Map.of(
                        "id", UUID.randomUUID().toString(),
                        "key", tableName,
                        "items", List.of(),
                        "location", Map.of("x", 10, "y", 20))));
    }

    @Test
    void testAnImportReachesTheCollaboratorsAndDiscardsTheirStaleChanges() throws Exception {
        // Given - the owner has the diagram open while the editor imports a script over HTTP
        AtomicReference<Diagram> stored = keepTheStoredDiagram();
        StompSession ownerSession = connect(owner);
        BlockingQueue<DiagramDataResponseDTO> ownerInbox = subscribeToDiagram(ownerSession);

        // When
        HttpResponse<String> response = importAs(editor, "CREATE TABLE customers (id INT PRIMARY KEY);");

        // Then - the import reaches the owner without a reload
        assertEquals(200, response.statusCode());
        DiagramDataResponseDTO imported = ownerInbox.poll(5, TimeUnit.SECONDS);
        assertNotNull(imported, "The owner should receive the imported diagram");
        assertEquals(List.of("customers"), imported.getNodeDataArray().stream().map(node -> node.getKey()).toList());
        assertEquals(1L, imported.getRevision());

        // When - a patch the owner computed before the import arrives afterwards
        Map<String, Object> stalePatch = new java.util.HashMap<>(patchWithTable("table_from_before_the_import"));
        stalePatch.put("baseRevision", 0);
        ownerSession.send("/app/patch", stalePatch);

        // Then - it is not merged into the imported diagram, and the owner is sent the current state
        DiagramDataResponseDTO answer = ownerInbox.poll(5, TimeUnit.SECONDS);
        assertNotNull(answer);
        assertEquals(List.of("customers"), answer.getNodeDataArray().stream().map(node -> node.getKey()).toList());
        assertEquals(1L, stored.get().getRevision());
    }

    private HttpResponse<String> importAs(User user, String script) throws Exception {
        String cookie = jwtService.generateTokenCookie(user).toString().split(";")[0];
        String body = new ObjectMapper().writeValueAsString(
                Map.of("projectId", project.getId().toString(), "ddlContent", script));
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/ddl/import"))
                .header("Content-Type", "application/json")
                .header("Cookie", cookie)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    @Test
    void testASessionWithoutATokenIsRefused() {
        // When & Then
        assertThrows(ExecutionException.class, () -> connect(null));
    }

    @Test
    void testAUserOutsideTheProjectDoesNotReceiveItsUpdates() throws Exception {
        // Given
        BlockingQueue<DiagramDataResponseDTO> outsiderInbox = subscribeToDiagram(connect(outsider));
        StompSession editorSession = connect(editor);

        // When
        editorSession.send("/app/send", diagramWithTable("secret_table"));

        // Then
        assertNull(outsiderInbox.poll(SILENCE_MS, TimeUnit.MILLISECONDS));
    }

    @Test
    void testAStaleUpdateDoesNotBringBackADeletedTable() throws Exception {
        // Given - the owner and the editor both have "users" in their diagrams
        keepTheStoredDiagram();
        UUID users = UUID.randomUUID();
        StompSession ownerSession = connect(owner);
        StompSession editorSession = connect(editor);
        BlockingQueue<DiagramDataResponseDTO> ownerInbox = subscribeToDiagram(ownerSession);
        ownerSession.send("/app/patch", patch("createdNodes", List.of(table(users, "users", 10))));
        assertEquals(List.of("users"), keys(ownerInbox.poll(5, TimeUnit.SECONDS)));

        // When - the owner deletes it and the editor's move, made before that, arrives afterwards
        ownerSession.send("/app/patch", patch("removedNodeIds", List.of(users.toString())));
        assertEquals(List.of(), keys(ownerInbox.poll(5, TimeUnit.SECONDS)));
        editorSession.send("/app/patch", patch("updatedNodes", List.of(table(users, "users", 300))));

        // Then
        assertEquals(List.of(), keys(ownerInbox.poll(5, TimeUnit.SECONDS)));
    }

    @Test
    void testAnExpiredLockIsAnnouncedToTheProject() throws Exception {
        // Given - the editor's client stopped renewing its lock
        BlockingQueue<Map<?, ?>> ownerInbox = subscribeToCollaboration(connect(owner));
        String table = UUID.randomUUID().toString();
        collaborationService.lockEntity(table, project.getId().toString(), editor.getEmail(), "Grace Editor")
                .setLockedAt(LocalDateTime.now().minusMinutes(6));

        // When
        staleLockScheduler.releaseStaleLocks();

        // Then
        Map<?, ?> message = ownerInbox.poll(5, TimeUnit.SECONDS);
        assertNotNull(message, "The owner should be told that the lock expired");
        assertEquals("ENTITY_UNLOCKED", message.get("type"));
        assertEquals(Map.of("entityId", table, "userEmail", editor.getEmail(), "reason", "EXPIRED"),
                message.get("payload"));
    }

    @Test
    void testAChangeToATableLockedBySomeoneElseIsRejectedAndItsSenderIsTold() throws Exception {
        // Given - the editor is editing "users"
        keepTheStoredDiagram();
        UUID users = UUID.randomUUID();
        StompSession ownerSession = connect(owner);
        BlockingQueue<DiagramDataResponseDTO> diagramInbox = subscribeToDiagram(ownerSession);
        BlockingQueue<Map<?, ?>> collaborationInbox = subscribeToCollaboration(ownerSession);
        ownerSession.send("/app/patch", patch("createdNodes", List.of(table(users, "users", 10))));
        assertEquals(List.of("users"), keys(diagramInbox.poll(5, TimeUnit.SECONDS)));
        collaborationService.lockEntity(users.toString(), project.getId().toString(), editor.getEmail(), "Grace Editor");

        // When
        ownerSession.send("/app/patch", patch("updatedNodes", List.of(table(users, "customers", 300))));

        // Then - the table was moved, but not renamed
        DiagramDataResponseDTO update = diagramInbox.poll(5, TimeUnit.SECONDS);
        assertEquals(List.of("users"), keys(update));
        assertEquals(300.0, update.getNodeDataArray().getFirst().getLocation().getX());
        Map<?, ?> message = collaborationInbox.poll(5, TimeUnit.SECONDS);
        assertNotNull(message, "The sender should be told about the rejection");
        assertEquals("PATCH_REJECTED", message.get("type"));
        assertEquals(Map.of("userEmail", owner.getEmail(), "nodeIds", List.of(users.toString()),
                "linkIds", List.of(), "reason", "LOCKED"), message.get("payload"));
    }

}
