package com.zeroplayer.tidalsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginHelpTest {
    @Test
    fun mapsKnownOAuthErrorsToActionableMessages() {
        assertTrue(LoginHelp.friendlyError("invalid_client").contains("Client ID"))
        assertTrue(LoginHelp.friendlyError("redirect_uri_mismatch").contains("zeroplayer://tidal-auth"))
        assertTrue(LoginHelp.friendlyError("invalid_request", "Invalid redirect_uri").contains("Redirect URI"))
        assertTrue(LoginHelp.friendlyError("invalid_scope").contains("playlists.write"))
        assertTrue(LoginHelp.friendlyError("access_denied").contains("cancelado"))
        assertTrue(LoginHelp.friendlyError("invalid_grant").contains("expirou"))
    }

    @Test
    fun unknownErrorKeepsDetailAndHttpCode() {
        val msg = LoginHelp.friendlyError("server_error", "boom", 503)
        assertTrue(msg.contains("HTTP 503"))
        assertTrue(msg.contains("boom"))
        assertEquals("Login do TIDAL cancelado.", LoginHelp.friendlyError(null))
    }

    @Test
    fun parsesOAuthErrorBody() {
        val (err, desc) = LoginHelp.parseErrorBody("""{"error":"invalid_client","error_description":"Client not found"}""")
        assertEquals("invalid_client", err)
        assertEquals("Client not found", desc)
        assertEquals(null to null, LoginHelp.parseErrorBody("<html>oops</html>"))
        assertEquals(null to null, LoginHelp.parseErrorBody(""))
    }

    @Test
    fun normalizesPastedClientId() {
        assertEquals("AbC123xyz", LoginHelp.normalizeClientId("  AbC123xyz \n"))
        assertEquals("AbC123xyz", LoginHelp.normalizeClientId("\"AbC123xyz\""))
        assertEquals("AbC123xyz", LoginHelp.normalizeClientId("https://login.tidal.com/authorize?client_id=AbC123xyz&scope=x"))
        assertEquals("AbC123xyz", LoginHelp.normalizeClientId("Client ID: AbC123xyz"))
        assertEquals("AbC123xyz", LoginHelp.normalizeClientId("AbC 123 xyz"))
    }
}
