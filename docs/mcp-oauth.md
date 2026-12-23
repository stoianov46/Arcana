# Signing in to MCP servers (OAuth)

For an MCP server that works with your account (Google's hosted Gmail server, for example). A server with a fixed API key does not need this: put the key in `headers`. Checked with Gmail on 2026-12-23.

## Set up Gmail

**Google Cloud Console** (once, in one project):

1. Enable the **Gmail API** and the **Gmail MCP API** (APIs & Services → Library).
2. Google Auth Platform: fill in the consent screen; under *Data access* add the scope `https://www.googleapis.com/auth/gmail.readonly`; when the audience is *External*, add your address under *Test users*.
3. *Clients* → create a **Desktop app** client and tick **Use this client for an AI-powered agent**. Copy the client id and secret.

An *External* app left in *Testing* asks for a new sign-in about every 7 days. A work account may need the Workspace admin's approval.

**Arcana:**

1. *Settings → Tools → Web pages* on.
2. *Settings → Tools → MCP servers*, `e`, add:

```json
{"mcpServers": {
  "gmail": {
    "url": "https://gmailmcp.googleapis.com/mcp/v1self",
    "oauth": {
      "clientId": "….apps.googleusercontent.com",
      "clientSecret": "…",
      "scopes": "https://www.googleapis.com/auth/gmail.readonly"
    },
    "off": ["create_draft", "update_draft", "list_drafts", "get_draft", "create_label", "update_label", "create_filter", "list_filters",
            "update_message_labels", "label_thread", "unlabel_thread", "label_message", "unlabel_message", "trash_message", "trash_thread",
            "untrash_message", "untrash_thread", "mark_thread_spam", "mark_message_spam", "unmark_thread_spam", "unmark_message_spam"]
  }
}}
```

3. Save, `c`, then `y` in the dialog and approve in the browser.

`off` is optional. All 25 tools cost about 15k tokens on every request (estimate, 2026-12-23); the four left here (search, thread, message, labels) about 3.7k. With a read-only scope the writing tools cannot work anyway. Instead of editing the list, type `/mcp` in Chat, open `gmail` and press `w` (hides every writing tool). `/mcp off gmail` removes all of it for a while.

## The `oauth` block

| Field | |
|---|---|
| `clientId` | required |
| `clientSecret` | when the service issued one |
| `scopes` | space-separated; needed unless the server's challenge names them |
| `authorizationUrl`, `tokenUrl` | default to Google's; set both for another service |
| `resource` | RFC 8707, only when the service asks for it (Gmail does not) |

Only for streamable HTTP servers (`url`, not `"type": "sse"`).

## How it behaves

- **Asking:** with no usable token a warning dialog appears on any screen: open the browser, copy the link, or not now. Nothing opens unasked. `c` on the MCP page or `/mcp connect` asks again.
- **The sign-in:** authorization code with PKCE (S256), redirected to a free port on `127.0.0.1`, so the browser must be on the computer Arcana runs on. It waits 5 minutes.
- **Tokens:** `mcp-oauth.json` in the data folder (`~/.local/share/arcana`), owner-only, one entry per server, used only for the `url` and `clientId` they were issued for. Expired ones are refreshed silently; a refused request is posted once more, never in a loop. **Sign out or change account:** `s` on the server in *Settings → Tools → MCP servers* or `/mcp`, then `c` (Google shows its account chooser). Signing out forgets the token here; to revoke the access itself, use your Google account's security page.
- **Without a screen:** `arcana --mcp` uses and refreshes stored tokens but never asks. Evals do not use OAuth.

## When it fails

| You see | Cause |
|---|---|
| `invalid_client`, "client was not found" | wrong or placeholder `clientId` / `clientSecret` |
| `redirect_uri_mismatch` | the client is a *Web application*; create a *Desktop app* one |
| `access_denied` | the address is not a test user, or the admin blocks the app |
| "on another computer: turn on … Web pages" | the Web pages switch is off |
| tools listed, every call refused | an API is not enabled, the *AI-powered agent* box is not ticked, or the scope does not cover the tool |

## In the code

`core/…/mcp/`: `McpOAuth` (token endpoint, store), `McpSignIn` (sign-ins waiting for the user, PKCE, redirect), `HttpTransport` in `McpClient.kt` (bearer token, refresh, retry). The dialog is in `app/…/navigation/Shell.kt`. Tests: `McpOAuthTest`, `McpHttpTest`.
