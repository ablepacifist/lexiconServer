package lexicon.api;

import lexicon.logic.PlayerManagerService;
import lexicon.object.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Unit tests for {@link PlayerController}, which delegates everything to {@link PlayerManagerService}. */
class PlayerControllerTest {

    private PlayerController controller;
    private PlayerManagerService playerManager;

    @BeforeEach
    void setUp() {
        controller = new PlayerController();
        playerManager = mock(PlayerManagerService.class);
        ReflectionTestUtils.setField(controller, "playerManagerService", playerManager);
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private static void signInAs(int id) {
        SecurityContextHolder.getContext().setAuthentication(LexiconPrincipal.user(id, "user" + id));
    }

    // ------------------------------------------------------------------ read

    @Test
    void testGetAllPlayers_Success() {
        Player player1 = new Player(1, "user1", "pass1", 5);
        Player player2 = new Player(2, "user2", "pass2", 3);
        when(playerManager.getAllPlayers()).thenReturn(Arrays.asList(player1, player2));

        ResponseEntity<Collection<Player>> response = controller.getAllPlayers();

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals(2, response.getBody().size());
        verify(playerManager).getAllPlayers();
    }

    @Test
    void testGetAllPlayers_Exception() {
        when(playerManager.getAllPlayers()).thenThrow(new RuntimeException("Database error"));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, controller.getAllPlayers().getStatusCode());
    }

    @Test
    void testGetPlayerById_Found() {
        Player player = new Player(1, "user1", "pass1", 5);
        when(playerManager.getPlayerById(1)).thenReturn(player);

        ResponseEntity<Player> response = controller.getPlayerById(1);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertSame(player, response.getBody());
    }

    @Test
    void testGetPlayerById_NotFound() {
        when(playerManager.getPlayerById(999)).thenReturn(null);

        assertEquals(HttpStatus.NOT_FOUND, controller.getPlayerById(999).getStatusCode());
    }

    @Test
    void testGetPlayerById_Exception() {
        when(playerManager.getPlayerById(anyInt())).thenThrow(new RuntimeException("Database error"));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, controller.getPlayerById(1).getStatusCode());
    }

    @Test
    void testGetPlayerByUsername_Found() {
        Player player = new Player(1, "testuser", "pass", 5);
        when(playerManager.getPlayerByUsername("testuser")).thenReturn(player);

        ResponseEntity<Player> response = controller.getPlayerByUsername("testuser");

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertSame(player, response.getBody());
    }

    @Test
    void testGetPlayerByUsername_NotFound() {
        when(playerManager.getPlayerByUsername("nobody")).thenReturn(null);

        assertEquals(HttpStatus.NOT_FOUND, controller.getPlayerByUsername("nobody").getStatusCode());
    }

    @Test
    void testGetPlayerByUsername_Exception() {
        when(playerManager.getPlayerByUsername(anyString())).thenThrow(new RuntimeException("Database error"));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, controller.getPlayerByUsername("x").getStatusCode());
    }

    // ---------------------------------------------------------------- delete

    @Test
    void testDeletePlayer_PlayerExists() {
        signInAs(1);
        when(playerManager.deletePlayer(1)).thenReturn(true);

        ResponseEntity<Map<String, Object>> response = controller.deletePlayer(1);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(1, response.getBody().get("playerId"));
        verify(playerManager).deletePlayer(1);
    }

    @Test
    void testDeletePlayer_PlayerNotFound() {
        signInAs(999);
        when(playerManager.deletePlayer(999)).thenReturn(false);

        assertEquals(HttpStatus.NOT_FOUND, controller.deletePlayer(999).getStatusCode());
    }

    @Test
    void testDeletePlayer_Exception() {
        signInAs(1);
        when(playerManager.deletePlayer(anyInt())).thenThrow(new RuntimeException("Database error"));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, controller.deletePlayer(1).getStatusCode());
    }

    @Test
    void testDeletePlayer_OnlyTheOwnerMayDelete() {
        signInAs(2);

        assertEquals(HttpStatus.FORBIDDEN, controller.deletePlayer(1).getStatusCode());
        verify(playerManager, never()).deletePlayer(anyInt());
    }
}
