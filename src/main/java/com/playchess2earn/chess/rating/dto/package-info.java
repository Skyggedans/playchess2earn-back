// The rating module's read-side DTOs, exposed for the same reason `game`,
// `user` and `lobby` expose theirs: the profile's statistics panel is assembled
// in `game` (it reads games and lobby postings, and rating may not read those
// without closing a cycle) out of figures only `rating` can answer for.
@org.springframework.modulith.NamedInterface("dto")
package com.playchess2earn.chess.rating.dto;
