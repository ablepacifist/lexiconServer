package lexicon.api;

import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Runs the real Spring Security chain from {@link LexiconSecurityConfig} (with the real
 * session and service-token filters) in front of a catch-all stub controller, to pin down
 * which routes are open, which need a signed-in player and which the bridge may use.
 */
@SpringJUnitWebConfig(classes = {LexiconSecurityConfig.class, SecurityRulesTest.Stub.class, SecurityTestBeans.class})
@TestPropertySource(properties = {
        "lexicon.service-token=svc-secret-for-tests",
        "lexi.tool.token=lexi-secret-for-tests",
        "lights.game.token=game-secret-for-tests",
        "app.update.public-metadata=true",
        "app.update.public-download=true",
        "cors.allowed.origins=http://localhost:3000"
})
class SecurityRulesTest {

    @EnableWebMvc
    @RestController
    static class Stub {
        @RequestMapping("/**")
        String any() {
            return "ok";
        }
    }

    @Autowired
    private WebApplicationContext context;

    private MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class))
                .build();
    }

    private static MockHttpSession playerSession() {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("userId", 5);
        session.setAttribute("username", "tester");
        return session;
    }

    private ResultActions anonymous(HttpMethod method, String path) throws Exception {
        return mvc.perform(request(method, path));
    }

    private ResultActions asPlayer(HttpMethod method, String path) throws Exception {
        return mvc.perform(request(method, path).session(playerSession()));
    }

    private ResultActions asBridge(HttpMethod method, String path) throws Exception {
        return mvc.perform(request(method, path).header("X-Service-Token", "svc-secret-for-tests"));
    }

    private ResultActions asLexi(HttpMethod method, String path) throws Exception {
        return mvc.perform(request(method, path).header("X-Lexi-Token", "lexi-secret-for-tests"));
    }

    // ---------------------------------------------------------------- open routes

    @Test
    void signInAndTagLoadedRoutesStayOpen() throws Exception {
        for (String[] r : new String[][]{
                {"POST", "/api/auth/login"}, {"POST", "/api/auth/register"}, {"GET", "/api/auth/me"},
                {"POST", "/api/auth/logout"}, {"POST", "/api/auth/sso/validate-token"},
                {"GET", "/api/health"}, {"GET", "/api/info"},
                {"GET", "/api/app/version"}, {"GET", "/api/app/download/latest"},
                {"GET", "/api/media/stream/1"}, {"GET", "/api/stream/1"},
                {"GET", "/api/avatar/image/a/b.png"}, {"GET", "/api/chat/files/1"}, {"GET", "/api/chat/files/1/thumb"},
                {"GET", "/api/livestream/updates"},
                {"GET", "/api/playlists/import-progress/x"},
                // guests vote on shared event polls without an account
                {"GET", "/api/events/7"}, {"GET", "/api/events/7/polls/3"},
                {"PUT", "/api/events/7/polls/3/votes"}, {"POST", "/api/events/7/polls/3/options"}}) {
            anonymous(HttpMethod.valueOf(r[0]), r[1]).andExpect(status().isOk());
        }
    }

    // ------------------------------------------------------------- anonymous callers

    @Test
    void anonymousCallersAreRefusedWith401() throws Exception {
        for (String[] r : new String[][]{
                {"GET", "/api/players"}, {"GET", "/api/players/5"}, {"GET", "/api/players/username/bob"},
                {"PUT", "/api/players/5"}, {"DELETE", "/api/players/5"},
                {"GET", "/api/media/public"}, {"GET", "/api/media/user/5"}, {"POST", "/api/media/upload"},
                {"DELETE", "/api/media/3"}, {"POST", "/api/media/chunked/init"},
                {"GET", "/api/playlists/public"}, {"POST", "/api/playlists"}, {"DELETE", "/api/playlists/2"},
                {"GET", "/api/playback/user/5"}, {"POST", "/api/playback/position"},
                {"POST", "/api/download-queue/start"}, {"GET", "/api/download-queue/active/5"},
                {"GET", "/api/livestream/state"}, {"POST", "/api/livestream/queue"}, {"POST", "/api/livestream/skip"},
                {"POST", "/api/messages"}, {"DELETE", "/api/messages/4"}, {"GET", "/api/messages/channel/1"},
                {"POST", "/api/chat/upload"}, {"POST", "/api/avatar/upload"}, {"GET", "/api/avatar/bob"},
                {"POST", "/api/push/subscribe"}, {"POST", "/api/push/send"},
                {"GET", "/api/notifications"}, {"PUT", "/api/notifications/prefs"},
                {"GET", "/api/notifications/stream"},
                {"GET", "/api/events"}, {"POST", "/api/events"},
                {"GET", "/api/printer-monitor/status"}, {"GET", "/api/printer-monitor/camera"}}) {
            anonymous(HttpMethod.valueOf(r[0]), r[1]).andExpect(status().isUnauthorized());
        }
    }

    /**
     * The exploit this closes: the stream used to be open, and the identity guard only
     * compares a userId with a signed-in principal, so an anonymous caller could name any
     * player and read their notifications live.
     */
    @Test
    void nobodyCanListenToAnotherPlayersNotificationsAnonymously() throws Exception {
        anonymous(HttpMethod.GET, "/api/notifications/stream?userId=7").andExpect(status().isUnauthorized());
    }

    // --------------------------------------------------------------- signed-in player

    @Test
    void signedInPlayerCanUseEverything() throws Exception {
        for (String[] r : new String[][]{
                {"GET", "/api/players"}, {"DELETE", "/api/players/5"}, {"POST", "/api/media/upload"},
                {"POST", "/api/playlists"}, {"POST", "/api/playback/position"}, {"POST", "/api/download-queue/start"},
                {"POST", "/api/livestream/queue"},
                {"POST", "/api/avatar/upload"}, {"POST", "/api/push/subscribe"}, {"GET", "/api/notifications"},
                {"POST", "/api/events"}, {"GET", "/api/app/anything"},
                {"GET", "/api/printer-monitor/status"}, {"GET", "/api/printer-monitor/camera"}}) {
            asPlayer(HttpMethod.valueOf(r[0]), r[1]).andExpect(status().isOk());
        }
    }

    @Test
    void bridgeOnlyRoutesRefuseSignedInPlayers() throws Exception {
        for (String[] r : new String[][]{
                {"POST", "/api/messages"}, {"DELETE", "/api/messages/4"}, {"GET", "/api/messages/channel/1"},
                {"POST", "/api/chat/upload"}, {"POST", "/api/notifications"},
                {"POST", "/api/push/send"}, {"POST", "/api/push/send-bulk"}}) {
            asPlayer(HttpMethod.valueOf(r[0]), r[1]).andExpect(status().isForbidden());
        }
    }

    // ------------------------------------------------------------------- the bridge

    @Test
    void bridgeTokenOpensOnlyWhatTheBridgeNeeds() throws Exception {
        for (String[] r : new String[][]{
                {"POST", "/api/messages"}, {"GET", "/api/messages/channel/1"}, {"DELETE", "/api/messages/4"},
                {"POST", "/api/chat/upload"}, {"GET", "/api/avatar/bob"}, {"POST", "/api/avatar/upload"},
                {"GET", "/api/push/vapid-key"}, {"POST", "/api/push/send"}, {"POST", "/api/push/send-bulk"}, {"POST", "/api/notifications"},
                {"GET", "/api/notifications"},
                {"GET", "/api/livestream/state"}, {"POST", "/api/livestream/queue"}, {"POST", "/api/livestream/skip"},
                {"GET", "/api/players"}, {"GET", "/api/players/username/bob"}, {"GET", "/api/media/search"},
                {"GET", "/api/media/3"}, {"GET", "/api/media/public"}, {"GET", "/api/playlists/public"},
                {"GET", "/api/playlists/2"}}) {
            asBridge(HttpMethod.valueOf(r[0]), r[1]).andExpect(status().isOk());
        }
    }

    @Test
    void bridgeTokenCannotTouchAccountsOrLibrary() throws Exception {
        for (String[] r : new String[][]{
                {"GET", "/api/players/5"}, {"PUT", "/api/players/5"}, {"DELETE", "/api/players/5"},
                {"POST", "/api/media/upload"}, {"DELETE", "/api/media/3"}, {"PUT", "/api/media/3"},
                {"POST", "/api/playlists"}, {"DELETE", "/api/playlists/2"},
                {"POST", "/api/playback/position"}, {"POST", "/api/download-queue/start"},
                {"POST", "/api/events"}}) {
            asBridge(HttpMethod.valueOf(r[0]), r[1]).andExpect(status().isForbidden());
        }
    }

    @Test
    void permissionLookupIsBridgeOnly() throws Exception {
        asBridge(HttpMethod.GET, "/api/permissions/5").andExpect(status().isOk());
        asPlayer(HttpMethod.GET, "/api/permissions/5").andExpect(status().isForbidden());
        anonymous(HttpMethod.GET, "/api/permissions/5").andExpect(status().isUnauthorized());
    }

    @Test
    void adminRoutesNeedASignedInPlayerAndLeaveTheRoleCheckToTheService() throws Exception {
        asPlayer(HttpMethod.GET, "/api/admin/players/5/permissions").andExpect(status().isOk());
        asPlayer(HttpMethod.PUT, "/api/admin/players/5/role").andExpect(status().isOk());
        anonymous(HttpMethod.PUT, "/api/admin/players/5/role").andExpect(status().isUnauthorized());
        asBridge(HttpMethod.PUT, "/api/admin/players/5/role").andExpect(status().isForbidden());
    }

    // ------------------------------------------------------------------- game lights

    @Test
    void onlyTheGamingPcMaySendGameLightsAndItMayDoNothingElse() throws Exception {
        String path = "/api/lights/game";
        anonymous(HttpMethod.GET, path).andExpect(status().isUnauthorized());
        asPlayer(HttpMethod.GET, path).andExpect(status().isForbidden());
        asLexi(HttpMethod.GET, path).andExpect(status().isForbidden());
        for (String other : new String[] {"/api/lights", "/api/media/recent", "/api/recorder/active"}) {
            mvc.perform(request(HttpMethod.GET, other).header("X-Game-Lights-Token", "game-secret-for-tests"))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(request(HttpMethod.GET, path).header("X-Game-Lights-Token", "game-secret-for-tests"))
                .andExpect(status().isOk());
        mvc.perform(request(HttpMethod.GET, path).header("X-Game-Lights-Token", "lexi-secret-for-tests"))
                .andExpect(status().isUnauthorized());
    }

    // ------------------------------------------------------------------- Lexi

    private static final String[][] RECORDER_ROUTES = {
            {"POST", "/api/recorder/recordings"}, {"POST", "/api/recorder/recordings/3/transcript-segments"},
            {"POST", "/api/recorder/recordings/3/end"}, {"GET", "/api/recorder/recordings/next-awaiting-summary"},
            {"PUT", "/api/recorder/recordings/3/summary"}, {"PUT", "/api/recorder/recordings/3/summary-error"}};

    @Test
    void onlyLexiMayUseTheRecorderRoutes() throws Exception {
        for (String[] r : RECORDER_ROUTES) {
            HttpMethod method = HttpMethod.valueOf(r[0]);
            asLexi(method, r[1]).andExpect(status().isOk());
            anonymous(method, r[1]).andExpect(status().isUnauthorized());
            asPlayer(method, r[1]).andExpect(status().isForbidden());
            asBridge(method, r[1]).andExpect(status().isForbidden());
            mvc.perform(request(method, r[1]).header("X-Lexi-Token", "svc-secret-for-tests"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Test
    void lexiTokenOpensNothingElse() throws Exception {
        for (String[] r : new String[][]{
                {"GET", "/api/recordings"}, {"GET", "/api/recordings/3/transcript"}, {"DELETE", "/api/recordings/3"},
                {"GET", "/api/players"}, {"GET", "/api/players/5"}, {"POST", "/api/media/upload"},
                {"POST", "/api/messages"}, {"GET", "/api/notifications"}, {"POST", "/api/push/send"},
                {"GET", "/api/permissions/5"}, {"PUT", "/api/admin/players/5/role"}}) {
            asLexi(HttpMethod.valueOf(r[0]), r[1]).andExpect(status().isForbidden());
        }
    }

    @Test
    void recordingsNeedASignedInPlayer() throws Exception {
        for (String[] r : new String[][]{
                {"GET", "/api/recordings"}, {"GET", "/api/recordings/3"}, {"GET", "/api/recordings/3/transcript"},
                {"PUT", "/api/recordings/3"}, {"DELETE", "/api/recordings/3"}, {"PUT", "/api/recordings/vocabulary"}}) {
            anonymous(HttpMethod.valueOf(r[0]), r[1]).andExpect(status().isUnauthorized());
            asPlayer(HttpMethod.valueOf(r[0]), r[1]).andExpect(status().isOk()); // the service decides who may do what
        }
    }

    @Test
    void weatherNeedsASignedInPlayer() throws Exception {
        for (String[] r : new String[][]{
                {"GET", "/api/weather"}, {"GET", "/api/weather/spoken"}, {"GET", "/api/weather/settings"},
                {"PUT", "/api/weather/settings"}, {"DELETE", "/api/weather/settings"}}) {
            anonymous(HttpMethod.valueOf(r[0]), r[1]).andExpect(status().isUnauthorized());
            asBridge(HttpMethod.valueOf(r[0]), r[1]).andExpect(status().isForbidden());
            asLexi(HttpMethod.valueOf(r[0]), r[1]).andExpect(status().isForbidden());
            asPlayer(HttpMethod.valueOf(r[0]), r[1]).andExpect(status().isOk());
        }
    }

    @Test
    void wrongTokenIsJustAnonymous() throws Exception {
        mvc.perform(request(HttpMethod.POST, "/api/livestream/queue").header("X-Service-Token", "nope"))
                .andExpect(status().isUnauthorized());
        // ...and never locks out a request that also carries a valid player session
        mvc.perform(request(HttpMethod.POST, "/api/livestream/queue").header("X-Service-Token", "nope").session(playerSession()))
                .andExpect(status().isOk());
    }

    @Test
    void tokenIsIgnoredWhenNoneIsConfigured() throws Exception {
        ServiceTokenAuthFilter off = new ServiceTokenAuthFilter("");
        MockMvc bare = MockMvcBuilders.standaloneSetup(new Stub()).addFilters(off).build();
        MockHttpServletRequestBuilder req = request(HttpMethod.GET, "/x").header("X-Service-Token", "");
        bare.perform(req).andExpect(status().isOk());
        // the filter must not have authenticated anybody
        org.junit.jupiter.api.Assertions.assertNull(LexiconPrincipal.current());
    }
}
