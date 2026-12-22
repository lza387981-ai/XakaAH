# XakaAuth

Paper 1.21.11 / Java 21 password registration and login plugin.

## Commands
- `/reg <password> <password>` — first-time registration.
- `/login <password>` (alias `/l`) — authenticate.
- `/regspawn` — set the authentication spawn (permission `xakaauth.admin`, default OP).

Unauthenticated players are frozen at the configured authentication spawn, hidden and affected by Darkness. They have 60 seconds and two incorrect login attempts. On success, effects are removed and they return to their last saved location.

Passwords are stored as salted PBKDF2-HMAC-SHA256 hashes in `plugins/XakaAuth/users.yml`, never as plaintext. Last locations are stored in `locations.yml`.

Install the JAR into `plugins/` and restart Paper. Set the auth spawn with `/regspawn`.
