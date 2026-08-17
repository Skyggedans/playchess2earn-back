/**
 * Collusion findings as an admin sees them.
 *
 * <p>Declared a named interface because module sub-packages are internal by
 * default and the admin controller's return types have to be reachable. Nothing
 * else in {@code collusion} is exposed — the detectors, the thresholds and the
 * raw link graph stay inside the module.
 *
 * <p><strong>These types are ADMIN-only and must never be handed to a Tribunal
 * panel.</strong> They carry crypto addresses, IP addresses and browser strings;
 * Tribunal moderators are ordinary players, and a panel shown another player's
 * payout address is a privacy incident rather than due process.
 */
@org.springframework.modulith.NamedInterface("dto")
package com.playchess2earn.chess.collusion.dto;
