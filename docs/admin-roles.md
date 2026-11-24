# Admin roles (EG-827)

Admins grant and revoke the two staff roles, `ADMIN` and `MODERATOR`, through
an audited API instead of editing `user_roles` by hand. Every other role is
code's alone: `USER` at sign-up (`UserService`), `SERVICE` from
`ServiceAccountProvisioner`, and `MODERATOR` also through the Tribunal's own
bonded route (`TribunalModeratorService.becomeModerator` / `retire`).

All routes are ADMIN only, by the wildcard `/admin/users/**` rule in
`WebSecurityConfig` (a guest gets 401, a signed-in non-admin 403).

| Method and path | Answer |
| --- | --- |
| `GET /admin/users?nickname=mag` | Up to 20 accounts whose nickname starts with the text, any case, nickname order: `[{userId, nickname, roles[]}]` |
| `GET /admin/users/{userId}/roles` | `{userId, nickname, roles[]}` |
| `PUT /admin/users/{userId}/roles/{role}` | Grants; answers the roles now held |
| `DELETE /admin/users/{userId}/roles/{role}` | Revokes; answers the roles now held |
| `GET /admin/users/role-changes?limit=50` | The audit trail, newest first: `[{id, actorUserId, actorNickname, targetUserId, targetNickname, role, action, createdAt}]`, `limit` clamped to 1..200, `createdAt` in epoch ms |

## Rules

| Case | Answer |
| --- | --- |
| `role` is not `ADMIN` or `MODERATOR` (case-sensitive) | 400 `ROLE_NOT_GRANTABLE` |
| No such account | 404 |
| Granting a role already held, revoking one not held | 200, nothing written, no audit row |
| An admin revoking their own `ADMIN` | 409 `ROLE_SELF_REVOKE` (dropping one's own `MODERATOR` is fine) |
| A revoke that would leave no open (enabled) account holding `ADMIN` | 409 `ROLE_LAST_ADMIN` |
| `ADMIN` or `MODERATOR` for an account holding `SERVICE` | 409 `ROLE_SERVICE_ACCOUNT` |

Every change that takes effect writes one `user_role_changes` row (V169):
actor, target, role, `GRANT` or `REVOKE`, `created_at`.

All changes are serialised by one transaction-scoped advisory lock
(`hashtext('user-roles')`), and the roles are re-read under it, so two admins
revoking each other at once cannot both pass the last-admin check. The role
rows are written by native SQL on `user_roles` alone, never by saving a
rebuilt `User`, which would merge every other column of a stale instance back
over the row.

## When a change takes effect

At once, on the target's next HTTP request. The JWT filter loads the user row
on every request (`JwtProvider.getAuthentication`) and builds the authorities
from the roles stored there; the `role` claim minted into the access token is
never read for a decision. So a granted role works and a revoked one is
refused on the very next call, with no sign-out, no session revoke and no
token to wait out. A refresh mints from the stored roles too.

A STOMP socket keeps the authorities of its CONNECT, but its rules only ever
ask for `USER`, which these routes never touch.

The client shows admin menus from `/user/@me`, so the target's own UI catches
up the next time it reads that (a reload or a new sign-in); until then a
revoked admin may still see a menu row, and the page behind it answers 403.

A MODERATOR granted here skips the Tribunal's eligibility and bond — it is the
staff route. Revoking it leaves any bond held; the moderator retires to
settle it.
